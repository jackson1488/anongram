use axum::{
    extract::{Path, Query, State},
    Json,
};
use rusqlite::{params, Connection, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};

use crate::crypto_auth::{
    decode_master_vk, normalize_hex_id, random_hex, resolve_signature_fields,
    verify_device_ed25519_action, verify_hybrid_auth_signature, SignatureDto,
};
use crate::db::{now_unix, Db};
use crate::error::AppError;
use crate::state::AppState;

mod audit;
mod roster;
pub use roster::{confirm_roster, roster_history};
pub(crate) use roster::apply_passport_to_rosters;
use audit::{permission_changes as changed_group_permissions, record as record_group_event};

const ADAPTIVE_PAIRWISE_LIMIT: i64 = 20;

fn administrator_has_right(conn: &Connection, group: &str, actor: &str, right: &str) -> Result<bool, AppError> {
    let rights: Option<String> = conn.query_row(
        "SELECT admin_rights_json FROM group_members WHERE group_id = ?1 AND public_id = ?2 AND role = 'ADMIN'",
        params![group, actor],
        |row| row.get(0),
    ).optional()?;
    Ok(rights.and_then(|raw| serde_json::from_str::<Value>(&raw).ok())
        .and_then(|value| value.get(right).and_then(Value::as_bool))
        .unwrap_or(false))
}

fn group_member_banned(conn: &Connection, group: &str, target: &str) -> Result<bool, AppError> {
    Ok(conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM group_bans WHERE group_id = ?1 AND public_id = ?2)",
        params![group, target], |row| row.get(0),
    )?)
}

fn ensure_not_banned(conn: &Connection, group: &str, target: &str) -> Result<(), AppError> {
    if group_member_banned(conn, group, target)? {
        return Err(AppError::Forbidden("group_member_banned".into()));
    }
    Ok(())
}

fn validate_delegated_admin_rights(actor: &Value, previous: &Value, next: &Value) -> Result<(), AppError> {
    let next = next.as_object().ok_or_else(|| AppError::BadRequest("invalid_admin_rights".into()))?;
    if next.values().any(|value| !value.is_boolean()) {
        return Err(AppError::BadRequest("invalid_admin_rights".into()));
    }
    let enabled = |rights: &Value, name: &str| rights.get(name).and_then(Value::as_bool) == Some(true);
    if next.iter().any(|(key, value)| {
        value.as_bool() == Some(true) && !enabled(actor, key) && !enabled(previous, key)
    }) || previous.as_object().is_some_and(|before| before.iter().any(|(key, value)| {
        value.as_bool() == Some(true) && !enabled(actor, key) &&
            next.get(key).and_then(Value::as_bool) != Some(true)
    })) {
        return Err(AppError::Forbidden("cannot_delegate_group_right".into()));
    }
    Ok(())
}

fn check_member_removal_target(is_owner: bool, target_role: Option<&str>) -> Result<(), AppError> {
    match target_role {
        None => Err(AppError::NotFound("group_member_not_found".into())),
        Some("OWNER") => Err(AppError::Forbidden("cannot_remove_owner".into())),
        Some("MEMBER") => Ok(()),
        Some("ADMIN") if is_owner => Ok(()),
        _ => Err(AppError::Forbidden("insufficient_group_rights".into())),
    }
}

fn group_member_right(
    conn: &Connection, group: &str, actor: &str, role: &str, right: &str,
) -> Result<bool, AppError> {
    if role == "OWNER" {
        return Ok(true);
    }
    if role == "ADMIN" {
        let granted = administrator_has_right(conn, group, actor, right)?;
        if granted || right == "addMembers" {
            return Ok(granted);
        }
    }
    let (defaults, restrictions): (String, String) = conn.query_row(
        "SELECT g.permissions_json, gm.restricted_rights_json
         FROM groups g JOIN group_members gm ON gm.group_id = g.group_id
         WHERE g.group_id = ?1 AND gm.public_id = ?2",
        params![group, actor], |row| Ok((row.get(0)?, row.get(1)?)),
    )?;
    fn flag(raw: &str, right: &str) -> Option<bool> {
        serde_json::from_str::<Value>(raw).ok()?.get(right)?.as_bool()
    }
    Ok(flag(&restrictions, right).or_else(|| flag(&defaults, right)).unwrap_or(true))
}

fn direct_group_invite_allowed(
    conn: &Connection,
    actor: &str,
    target: &str,
    recipient_confirmed: bool,
) -> Result<bool, AppError> {
    let account: Option<(String, String)> = conn.query_row(
        "SELECT status, invite_policy FROM accounts WHERE public_id = ?1",
        params![target], |row| Ok((row.get(0)?, row.get(1)?)),
    ).optional()?;
    let Some((status, policy)) = account else { return Ok(false) };
    if status != "active" || !(policy.eq_ignore_ascii_case("EVERYBODY")
        || (recipient_confirmed && policy.eq_ignore_ascii_case("CONTACTS"))) {
        return Ok(false);
    }
    let blocked: Option<i64> = conn.query_row(
        "SELECT blocked FROM peer_acl WHERE owner_id = ?1 AND target_id = ?2",
        params![target, actor], |row| row.get(0),
    ).optional()?;
    Ok(blocked.unwrap_or(0) == 0)
}



async fn confirm_contact_invite(state: &AppState, actor: &str, target: &str) -> Result<bool, AppError> {
    let master_device = state.db.with_conn(|conn| {
        Ok(conn.query_row(
            "SELECT d.device_id FROM devices d JOIN accounts a ON a.public_id = d.public_id
             WHERE a.public_id = ?1 AND a.status = 'active' AND a.invite_policy = 'CONTACTS'
               AND d.role = 'master' AND d.revoked = 0
               AND NOT EXISTS (SELECT 1 FROM peer_acl WHERE owner_id = ?1 AND target_id = ?2 AND blocked = 1)
             ORDER BY d.added_at DESC LIMIT 1",
            params![target, actor],
            |row| row.get::<_, String>(0),
        ).optional()?)
    })?;
    match master_device {
        Some(device) => Ok(state.ws_hub.confirm_contact_invite((target.to_owned(), device), actor).await),
        None => Ok(false),
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GroupAuthFields {
    pub public_id: String,
    #[serde(default)]
    pub device_id: String,
    pub nonce: String,
    #[serde(default)]
    pub signature: Option<SignatureDto>,
    #[serde(default)]
    pub ed25519_hex: Option<String>,
    #[serde(default)]
    pub mldsa_base64: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CreateGroupRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    #[serde(default)]
    pub group_id: String,
    pub title: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub group_type: String,
    #[serde(default)]
    pub public_username: String,
    #[serde(default)]
    pub history_visibility: String,
    #[serde(default)]
    pub member_ids: Vec<String>,
    #[serde(default)]
    pub permissions_json: String,
    #[serde(default)]
    pub appearance_json: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateGroupRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default)]
    pub avatar_spec: Option<String>,
    #[serde(default)]
    pub appearance_json: Option<String>,
    #[serde(default)]
    pub hidden_chat_events: Option<Vec<String>>,
    #[serde(default)]
    pub hide_members: Option<bool>,
    #[serde(default)]
    pub group_type: Option<String>,
    #[serde(default)]
    pub public_username: Option<String>,
    #[serde(default)]
    pub history_visibility: Option<String>,
    #[serde(default)]
    pub permissions_json: Option<String>,
    #[serde(default)]
    pub slow_mode_seconds: Option<i64>,
    #[serde(default)]
    pub auto_delete_seconds: Option<i64>,
    #[serde(default)]
    pub reactions_mode: Option<String>,
    #[serde(default)]
    pub join_approval_required: Option<bool>,
    #[serde(default)]
    pub apply_to_existing_links: Option<bool>,
    #[serde(default)]
    pub recent_actions_public: Option<bool>,
    #[serde(default)]
    pub protect_content: Option<bool>,
    #[serde(default)]
    pub encryption_mode: Option<String>,
    #[serde(default)]
    pub delivery_devices: Option<String>,
    #[serde(default)]
    pub roster_transition: Option<identity::group_roster::Transition>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GroupSnapshotRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ListGroupsRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ManageGroupMemberRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    pub action: String,
    #[serde(default)]
    pub target_public_id: String,
    #[serde(default)]
    pub role: String,
    #[serde(default)]
    pub custom_title: Option<String>,
    #[serde(default)]
    pub tag_color: Option<i64>,
    #[serde(default)]
    pub is_anonymous: Option<bool>,
    #[serde(default)]
    pub admin_rights_json: Option<String>,
    #[serde(default)]
    pub restricted_rights_json: Option<String>,
    #[serde(default)]
    pub roster_transition: Option<identity::group_roster::Transition>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferOwnershipRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    pub new_owner_id: String,
    #[serde(default)]
    pub roster_transition: Option<identity::group_roster::Transition>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CreateInviteRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    #[serde(default)]
    pub label: String,
    #[serde(default)]
    pub is_primary: bool,
    #[serde(default)]
    pub requires_approval: bool,
    #[serde(default)]
    pub max_uses: i64,
    #[serde(default)]
    pub expires_at: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct JoinInviteRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub code: String,
    #[serde(default)]
    pub invite_claim: Option<identity::group_roster::InviteClaim>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RevokeInviteRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    pub code: String,
}

fn verify_group_actor(
    state: &AppState,
    auth: &GroupAuthFields,
    action: &str,
    extra: &str,
) -> Result<String, AppError> {
    let public_id = normalize_hex_id(&auth.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("missing_public_id".to_string()));
    }
    let (ed_hex, ml_b64) =
        resolve_signature_fields(&auth.signature, &auth.ed25519_hex, &auth.mldsa_base64)?;

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let now = now_unix();
    state
        .db
        .consume_challenge(auth.nonce.trim(), &public_id, action, now)?;

    if !ml_b64.is_empty() {
        let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
        verify_hybrid_auth_signature(
            &master_vk,
            action,
            &public_id,
            auth.nonce.trim(),
            extra,
            ed_hex,
            ml_b64,
        )?;
        return Ok(public_id);
    }

    let device_id = normalize_hex_id(&auth.device_id);
    if device_id.is_empty() {
        return Err(AppError::Unauthorized("missing_device_id".to_string()));
    }
    let dev: Option<(String, i64)> = state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT device_pk_hex, revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
            params![public_id, device_id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )
        .optional()
        .map_err(Into::into)
    })?;
    let (dev_pk, revoked) =
        dev.ok_or_else(|| AppError::NotFound("device_not_found".to_string()))?;
    if revoked != 0 {
        return Err(AppError::Forbidden("device_revoked".to_string()));
    }
    verify_device_ed25519_action(&dev_pk, action, &public_id, auth.nonce.trim(), extra, ed_hex)?;
    Ok(public_id)
}

#[derive(Deserialize)]
pub struct DeviceFcmRequest {
    #[serde(flatten)]
    auth: GroupAuthFields,
    token: Option<String>,
}

pub async fn set_device_fcm(
    State(state): State<AppState>,
    Json(req): Json<DeviceFcmRequest>,
) -> Result<Json<Value>, AppError> {
    let device = normalize_hex_id(&req.auth.device_id);
    let token = req.token.as_deref().unwrap_or("");
    if device.is_empty() || req.token.as_ref().is_some_and(|_| token.is_empty() || token.len() > 4096 ||
        !token.bytes().all(|b| b.is_ascii_alphanumeric() || matches!(b, b':' | b'_' | b'-')))
    {
        return Err(AppError::BadRequest("invalid_fcm_registration".into()));
    }
    let account = verify_group_actor(&state, &req.auth, "device_fcm_update", &format!("{device}:{token}"))?;
    state.db.with_conn(|conn| {
        let tx = conn.unchecked_transaction()?;
        let eligible: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM devices d JOIN accounts a USING(public_id)
             WHERE d.public_id = ?1 AND d.device_id = ?2 AND d.revoked = 0
               AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?3)
               AND a.status = 'active')",
            params![account, device, now_unix()], |row| row.get(0),
        )?;
        if !eligible {
            return Err(AppError::Forbidden("device_inactive".into()));
        }
        if token.is_empty() {
            tx.execute("DELETE FROM device_fcm_tokens WHERE public_id = ?1 AND device_id = ?2",
                params![account, device])?;
        } else {
            tx.execute("DELETE FROM device_fcm_tokens WHERE token = ?1 AND (public_id <> ?2 OR device_id <> ?3)",
                params![token, account, device])?;
            tx.execute(
                "INSERT INTO device_fcm_tokens(public_id, device_id, token) VALUES (?1, ?2, ?3)
                 ON CONFLICT(public_id, device_id) DO UPDATE SET token = excluded.token",
                params![account, device, token],
            )?;
        }
        tx.commit()?;
        Ok(())
    })?;
    Ok(Json(json!({"ok": true})))
}

fn fetch_group_snapshot_conn(conn: &Connection, group_id: &str) -> Result<Option<Value>, AppError> {
    let row: Option<(
        String,
        String,
        String,
        String,
        String,
        String,
        String,
        String,
        i64,
        i64,
        String,
        String,
        i64,
        String,
        i64,
        i64,
        i64,
        i64,
        i64,
    )> = conn
        .query_row(
            "SELECT title, description, avatar_spec, appearance_json, group_type,
                    public_username, history_visibility, permissions_json,
                    slow_mode_seconds, auto_delete_seconds, reactions_mode,
                    encryption_mode, epoch, owner_id, created_at, updated_at, join_approval_required,
                    COALESCE(recent_actions_public, 0), COALESCE(protect_content, 0)
             FROM groups WHERE group_id = ?1",
            params![group_id],
            |r| {
                Ok((
                    r.get(0)?,
                    r.get(1)?,
                    r.get(2)?,
                    r.get(3)?,
                    r.get(4)?,
                    r.get(5)?,
                    r.get(6)?,
                    r.get(7)?,
                    r.get(8)?,
                    r.get(9)?,
                    r.get(10)?,
                    r.get(11)?,
                    r.get(12)?,
                    r.get(13)?,
                    r.get(14)?,
                    r.get(15)?,
                    r.get(16)?,
                    r.get(17)?,
                    r.get(18)?,
                ))
            },
        )
        .optional()?;

    let Some((
        title,
        description,
        avatar_spec,
        appearance_json,
        group_type,
        public_username,
        history_visibility,
        permissions_json,
        slow_mode_seconds,
        auto_delete_seconds,
        reactions_mode,
        encryption_mode,
        epoch,
        owner_id,
        created_at,
        updated_at,
        join_approval_required,
        recent_actions_public,
        protect_content,
    )) = row
    else {
        return Ok(None);
    };

    let mut m_stmt = conn.prepare(
        "SELECT gm.public_id, COALESCE(NULLIF(a.display_name, ''), gm.display_name),
                gm.role, gm.custom_title, gm.is_anonymous,
                gm.admin_rights_json, gm.restricted_rights_json, gm.joined_at,
                CASE WHEN COALESCE(a.hide_avatar, 0) = 0 THEN COALESCE(a.avatar_spec, '') ELSE '' END, gm.tag_color, gm.appointed_by
         FROM group_members gm
         LEFT JOIN accounts a ON a.public_id = gm.public_id
         WHERE gm.group_id = ?1
         ORDER BY CASE gm.role WHEN 'OWNER' THEN 0 WHEN 'ADMIN' THEN 1 ELSE 2 END, gm.joined_at ASC",
    )?;
    let members: Vec<Value> = m_stmt
        .query_map(params![group_id], |r| {
            Ok(json!({
                "publicId": r.get::<_, String>(0)?,
                "displayName": r.get::<_, String>(1)?,
                "role": r.get::<_, String>(2)?,
                "customTitle": r.get::<_, String>(3)?,
                "isAnonymous": r.get::<_, i64>(4)? != 0,
                "adminRightsJson": r.get::<_, String>(5)?,
                "restrictedRightsJson": r.get::<_, String>(6)?,
                "joinedAt": r.get::<_, i64>(7)?,
                "avatarSpec": r.get::<_, String>(8)?,
                "tagColor": r.get::<_, i64>(9)?,
                "appointedBy": r.get::<_, String>(10)?,
            }))
        })?
        .collect::<Result<Vec<_>, _>>()?;

    let mut i_stmt = conn.prepare(
        "SELECT code, label, created_by, is_primary, requires_approval, max_uses, uses, expires_at, revoked, created_at
         FROM group_invites WHERE group_id = ?1 AND revoked = 0 ORDER BY is_primary DESC, created_at DESC",
    )?;
    let invite_rows: Vec<(String, String, String, bool, bool, i64, i64, i64, bool, i64)> = i_stmt
        .query_map(params![group_id], |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, String>(2)?,
                r.get::<_, i64>(3)? != 0,
                r.get::<_, i64>(4)? != 0,
                r.get::<_, i64>(5)?,
                r.get::<_, i64>(6)?,
                r.get::<_, i64>(7)?,
                r.get::<_, i64>(8)? != 0,
                r.get::<_, i64>(9)?,
            ))
        })?
        .collect::<Result<Vec<_>, _>>()?;
    let mut invites: Vec<Value> = Vec::with_capacity(invite_rows.len());
    let roster_requires_approval = roster::requires_approved_join(conn, group_id)?;
    for (code, label, created_by, is_primary, requires_approval, max_uses, uses, expires_at, revoked, created_at) in invite_rows {
        let mut u_stmt = conn.prepare(
            "SELECT u.public_id, COALESCE(NULLIF(a.display_name, ''), ''),
                    CASE WHEN COALESCE(a.hide_avatar, 0) = 0 THEN COALESCE(a.avatar_spec, '') ELSE '' END,
                    u.joined_at
             FROM group_invite_uses u
             LEFT JOIN accounts a ON a.public_id = u.public_id
             WHERE u.code = ?1
             ORDER BY u.joined_at DESC
             LIMIT 100",
        )?;
        let joined_users: Vec<Value> = u_stmt
            .query_map(params![code], |ur| {
                Ok(json!({
                    "publicId": ur.get::<_, String>(0)?,
                    "displayName": ur.get::<_, String>(1)?,
                    "avatarSpec": ur.get::<_, String>(2)?,
                    "joinedAt": ur.get::<_, i64>(3)?,
                }))
            })?
            .collect::<Result<Vec<_>, _>>()?;
        let effective_uses = uses.max(joined_users.len() as i64);
        invites.push(json!({
            "code": code,
            "label": label,
            "createdBy": created_by,
            "isPrimary": is_primary,
            "requiresApproval": requires_approval || roster_requires_approval,
            "maxUses": max_uses,
            "uses": effective_uses,
            "expiresAt": expires_at,
            "revoked": revoked,
            "createdAt": created_at,
            "joinedUsers": joined_users,
        }));
    }

    let mut jr_stmt = conn.prepare(
        "SELECT jr.public_id, COALESCE(NULLIF(a.display_name, ''), jr.display_name),
                COALESCE(a.avatar_spec, ''), jr.created_at
         FROM group_join_requests jr
         LEFT JOIN accounts a ON a.public_id = jr.public_id
         WHERE jr.group_id = ?1
         ORDER BY jr.created_at DESC",
    )?;
    let join_requests: Vec<Value> = jr_stmt
        .query_map(params![group_id], |r| {
            Ok(json!({
                "publicId": r.get::<_, String>(0)?,
                "displayName": r.get::<_, String>(1)?,
                "avatarSpec": r.get::<_, String>(2)?,
                "createdAt": r.get::<_, i64>(3)?,
            }))
        })?
        .collect::<Result<Vec<_>, _>>()?;

    let delivery_devices: String = conn.query_row(
        "SELECT delivery_devices FROM groups WHERE group_id = ?1", params![group_id], |row| row.get(0)
    )?;
    let roster_checkpoint = roster::current_checkpoint(conn, group_id, epoch)?;
    let recent_actions_revision: i64 = conn.query_row(
        "SELECT COALESCE(MAX(id), 0) FROM group_events WHERE group_id = ?1",
        params![group_id],
        |row| row.get(0),
    )?;

    let member_join_events: Vec<Value> = {
        let mut stmt = conn.prepare(
            "SELECT e.id, e.summary, COALESCE(NULLIF(a.display_name, ''), e.summary), e.created_at
             FROM group_events e LEFT JOIN accounts a ON a.public_id = e.summary
             WHERE e.group_id = ?1 AND e.event_type = 'MEMBER_JOINED_VIA_LINK'
             ORDER BY e.id DESC LIMIT 32",
        )?;
        let events = stmt.query_map(params![group_id], |row| Ok(json!({
            "id": row.get::<_, i64>(0)?,
            "memberId": row.get::<_, String>(1)?,
            "displayName": row.get::<_, String>(2)?,
            "createdAt": row.get::<_, i64>(3)?,
        })))?.collect::<Result<Vec<_>, _>>()?;
        events
    };
    let hide_members: bool = conn.query_row(
        "SELECT hide_members != 0 FROM groups WHERE group_id = ?1",
        params![group_id], |row| row.get(0),
    )?;
    let hidden_chat_events: String = conn.query_row(
        "SELECT hidden_chat_events_json FROM groups WHERE group_id = ?1",
        params![group_id], |row| row.get(0)
    )?;
    let member_activity = {
        let mut stmt = conn.prepare(
            "SELECT e.id, e.event_type, e.actor_id, e.actor_name, e.summary,
                    COALESCE(NULLIF(a.display_name, ''), ''), e.created_at
             FROM group_events e LEFT JOIN accounts a ON a.public_id = e.summary
             WHERE e.group_id = ?1 AND e.event_type IN ('MEMBER_JOINED_VIA_LINK', 'MEMBER_ADDED', 'MEMBER_JOINED_PUBLIC')
             ORDER BY e.id DESC LIMIT 64",
        )?;
        let events = stmt.query_map(params![group_id], |row| Ok(json!({
            "id": row.get::<_, i64>(0)?,
            "type": row.get::<_, String>(1)?,
            "actorId": row.get::<_, String>(2)?,
            "actorName": row.get::<_, String>(3)?,
            "memberId": row.get::<_, String>(4)?,
            "memberName": row.get::<_, String>(5)?,
            "createdAt": row.get::<_, i64>(6)?,
        })))?.collect::<Result<Vec<_>, _>>()?;
        events
    };
    let chat_activity = {
        let mut stmt = conn.prepare(
            "SELECT e.id, e.event_type, e.actor_id, e.actor_name, e.summary,
                    COALESCE(NULLIF(a.display_name, ''), ''), e.created_at
             FROM group_events e LEFT JOIN accounts a ON a.public_id = e.summary
             WHERE e.group_id = ?1 AND (
               e.event_type IN ('ADMIN_APPOINTED', 'ADMIN_REVOKED', 'ADMIN_RIGHTS', 'MEMBER_RIGHTS',
                   'MEMBER_TAG', 'MEMBER_BANNED', 'MEMBER_UNBANNED', 'INVITE_LINKS')
               OR (e.event_type = 'GROUP_INFO'
                   AND e.summary NOT IN ('avatar_removed', 'avatar_updated', 'group_created', 'title_updated'))
             )
             ORDER BY e.id DESC LIMIT 64",
        )?;
        let events = stmt.query_map(params![group_id], |row| Ok(json!({
            "id": row.get::<_, i64>(0)?,
            "type": row.get::<_, String>(1)?,
            "actorId": row.get::<_, String>(2)?,
            "actorName": row.get::<_, String>(3)?,
            "memberId": row.get::<_, String>(4)?,
            "memberName": row.get::<_, String>(5)?,
            "createdAt": row.get::<_, i64>(6)?,
        })))?.collect::<Result<Vec<_>, _>>()?;
        events
    };
    let moderated_message_ids = {
        let mut stmt = conn.prepare(
            "SELECT summary FROM group_events
             WHERE group_id = ?1 AND event_type = 'MSG_MODERATED'
             ORDER BY id DESC LIMIT 500",
        )?;
        let rows = stmt.query_map(params![group_id], |row| row.get::<_, String>(0))?
            .collect::<Result<Vec<_>, _>>()?;
        rows
    };
    Ok(Some(json!({
        "groupId": group_id,
        "title": title,
        "description": description,
        "avatarSpec": avatar_spec,
        "appearanceJson": appearance_json,
        "groupType": group_type,
        "publicUsername": public_username,
        "historyVisibility": history_visibility,
        "permissionsJson": permissions_json,
        "slowModeSeconds": slow_mode_seconds,
        "autoDeleteSeconds": auto_delete_seconds,
        "reactionsMode": reactions_mode,
        "encryptionMode": encryption_mode,
        "deliveryDevices": delivery_devices,
        "epoch": epoch,
        "rosterCheckpoint": roster_checkpoint,
        "ownerId": owner_id,
        "joinApprovalRequired": join_approval_required != 0 || roster_requires_approval,
        "recentActionsPublic": recent_actions_public != 0,
        "recentActionsRevision": recent_actions_revision,
        "memberJoinEvents": member_join_events,
        "memberActivity": member_activity,
        "chatActivity": chat_activity,
        "hiddenChatEvents": serde_json::from_str::<Value>(&hidden_chat_events).unwrap_or_else(|_| json!([])),
        "moderatedMessageIds": moderated_message_ids,
        "protectContent": protect_content != 0,
        "pendingJoinRequests": join_requests,
        "memberCount": members.len(),
        "hideMembers": hide_members,
        "members": members,
        "invites": invites,
        "createdAt": created_at,
        "updatedAt": updated_at,
    })))
}

fn check_explicit_group_capacity(conn: &Connection, group_id: &str, target: &str) -> Result<(), AppError> {
    let full: bool = conn.query_row(
        "SELECT delivery_devices != 'LEGACY' AND encryption_mode = 'PAIRWISE'
            AND ((SELECT COUNT(*) FROM group_members WHERE group_id = ?1)
                + (SELECT COUNT(*) FROM group_bans WHERE group_id = ?1 AND public_id != ?2)) >= ?3
            AND NOT EXISTS (SELECT 1 FROM group_members WHERE group_id = ?1 AND public_id = ?2)
         FROM groups WHERE group_id = ?1",
        params![group_id, target, ADAPTIVE_PAIRWISE_LIMIT], |row| row.get(0)
    )?;
    if full { return Err(AppError::Conflict("group_pairwise_limit".into())); }
    Ok(())
}

fn maybe_upgrade_encryption_mode(conn: &Connection, group_id: &str, now: i64) -> Result<(), AppError> {
    let count: i64 = conn.query_row(
        "SELECT COUNT(*) FROM group_members WHERE group_id = ?1",
        params![group_id],
        |r| r.get(0),
    )?;
    if count > ADAPTIVE_PAIRWISE_LIMIT {
        conn.execute(
            "UPDATE groups
             SET encryption_mode = 'SENDER_KEYS',
                 updated_at = ?2
             WHERE group_id = ?1 AND delivery_devices = 'LEGACY'",
            params![group_id, now],
        )?;
    }
    Ok(())
}

fn group_snapshot_for_viewer(snapshot: &Value, viewer_id: &str) -> Value {
    let mut view = snapshot.clone();
    let viewer = snapshot["members"].as_array().and_then(|members| {
        members.iter().find(|member| member["publicId"].as_str() == Some(viewer_id))
    });
    let role = viewer.and_then(|member| member["role"].as_str());
    if role.is_none() {
        return Value::Null;
    }
    if role == Some("OWNER") {
        return view;
    }
    let can_manage_invites = role == Some("ADMIN") && viewer
        .and_then(|member| member["adminRightsJson"].as_str())
        .and_then(|raw| serde_json::from_str::<Value>(raw).ok())
        .and_then(|rights| rights["addMembers"].as_bool())
        .unwrap_or(false);
    if can_manage_invites {
        if let Some(invites) = view["invites"].as_array_mut() {
            invites.retain(|invite| invite["isPrimary"].as_bool() == Some(true)
                || invite["createdBy"].as_str() == Some(viewer_id));
        }
    } else {
        view["invites"] = json!([]);
        view["pendingJoinRequests"] = json!([]);
    }
    if role == Some("MEMBER") && snapshot["hideMembers"].as_bool() == Some(true) {
        if let Some(members) = view["members"].as_array_mut() {
            for member in members {
                let public_moderator = matches!(member["role"].as_str(), Some("ADMIN" | "OWNER"))
                    && member["isAnonymous"].as_bool() != Some(true);
                if public_moderator { continue; }
                let id = member["publicId"].clone();
                if id.as_str() == Some(viewer_id) {
                    member["hiddenFromRoster"] = json!(true);
                } else {
                    // Existing pairwise group delivery uses recipient account IDs.
                    // The presentation roster must not include hidden accounts or their profile data.
                    *member = json!({"publicId": id, "role": "MEMBER", "hiddenFromRoster": true});
                }
            }
        }
        view["memberJoinEvents"] = json!([]);
        view["memberActivity"] = json!([]);
        view["chatActivity"] = json!([]);
    }
    view
}

const GROUP_GREETING_LIMIT: usize = 100;

fn load_group_greetings(conn: &Connection, group: &str, revision: i64) -> Result<Vec<Value>, AppError> {
    let row: Option<(String, String, String)> = conn.query_row(
        "SELECT body, photo_spec, entries_json FROM group_greetings WHERE group_id = ?1 AND id = ?2",
        params![group, revision], |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
    ).optional()?;
    match row {
        Some((body, photo, entries)) if entries.is_empty() => {
            Ok(vec![json!({"id": revision, "text": body, "photoSpec": photo})])
        }
        Some((_, _, entries)) => serde_json::from_str(&entries)
            .map_err(|_| AppError::Internal("invalid_group_greetings_storage".into())),
        None => Ok(Vec::new()),
    }
}

fn group_snapshot_with_greeting(conn: &Connection, snapshot: &Value, viewer: &str) -> Result<Value, AppError> {
    let group_id = snapshot["groupId"].as_str().unwrap_or_default();
    let banned_avatar: Option<Option<String>> = conn.query_row(
        "SELECT avatar_spec FROM group_bans WHERE group_id = ?1 AND public_id = ?2",
        params![group_id, viewer], |row| row.get(0),
    ).optional()?;
    if let Some(avatar) = banned_avatar {
        let avatar = avatar.map(Value::String).unwrap_or_else(|| snapshot["avatarSpec"].clone());
        return Ok(json!({
            "groupId": group_id,
            "title": snapshot["title"],
            "avatarSpec": avatar,
            "appearanceJson": snapshot["appearanceJson"],
            "epoch": snapshot["epoch"],
            "recentActionsRevision": snapshot["recentActionsRevision"],
            "protectContent": snapshot["protectContent"],
            "permissionsJson": snapshot["permissionsJson"],
            "viewerBanned": true
        }));
    }
    let mut view = group_snapshot_for_viewer(snapshot, viewer);
    if view.is_null() {
        return Ok(view);
    }
    let membership: Option<(bool, i64, i64, i64)> = conn.query_row(
        "SELECT gm.role = 'OWNER', g.greeting_id, gm.join_greeting_id, gm.joined_at
         FROM groups g JOIN group_members gm ON gm.group_id = g.group_id
         WHERE g.group_id = ?1 AND gm.public_id = ?2",
        params![group_id, viewer],
        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
    ).optional()?;
    let Some((owner, current_greeting, received_greeting, joined_at)) = membership else {
        return Ok(Value::Null);
    };
    if owner || administrator_has_right(conn, group_id, viewer, "manageGroupBans")? {
        let mut stmt = conn.prepare(
            "SELECT b.public_id, COALESCE(a.display_name, ''),
                    CASE WHEN COALESCE(a.hide_avatar, 0) = 0 THEN COALESCE(a.avatar_spec, '') ELSE '' END,
                    b.banned_at
             FROM group_bans b LEFT JOIN accounts a ON a.public_id = b.public_id
             WHERE b.group_id = ?1 ORDER BY b.banned_at DESC, b.public_id",
        )?;
        let banned = stmt.query_map(params![group_id], |row| Ok(json!({
            "publicId": row.get::<_, String>(0)?,
            "displayName": row.get::<_, String>(1)?,
            "avatarSpec": row.get::<_, String>(2)?,
            "bannedAt": row.get::<_, i64>(3)?
        })))?.collect::<Result<Vec<_>, _>>()?;
        view["bannedMembers"] = json!(banned);
    }
    let can_edit = owner || administrator_has_right(conn, group_id, viewer, "editGreeting")?;
    view["greetingEnabled"] = json!(current_greeting > 0);
    view["canEditGreeting"] = json!(can_edit);
    if can_edit && current_greeting > 0 {
        let entries = load_group_greetings(conn, group_id, current_greeting)?;
        if let Some(first) = entries.first() {
            view["greeting"] = first.clone();
        }
        view["greetings"] = json!(entries);
    }
    if received_greeting > 0 {
        let mut entries = load_group_greetings(conn, group_id, received_greeting)?;
        for content in &mut entries {
            content["joinedAt"] = json!(joined_at);
        }
        if let Some(first) = entries.first() {
            view["receivedGreeting"] = first.clone();
        }
        view["receivedGreetings"] = json!(entries);
    }
    Ok(view)
}

fn group_snapshot_response(state: &AppState, snapshot: &Value, viewer: &str) -> Result<Value, AppError> {
    state.db.with_conn(|conn| group_snapshot_with_greeting(conn, snapshot, viewer))
}

fn assign_join_greeting(conn: &Connection, group_id: &str, member: &str) -> Result<(), AppError> {
    conn.execute(
        "UPDATE group_members SET join_greeting_id = (SELECT greeting_id FROM groups WHERE group_id = ?1)
         WHERE group_id = ?1 AND public_id = ?2",
        params![group_id, member],
    )?;
    Ok(())
}

fn broadcast_group_update(state: &AppState, group_id: &str, snapshot: &Value) {
    let Some(members) = snapshot["members"].as_array() else { return };
    for member_id in members.iter().filter_map(|member| member["publicId"].as_str()) {
        let Ok(view) = group_snapshot_response(state, snapshot, member_id) else { continue };
        if view.is_null() { continue; }
        let frame = json!({
            "type": "group_updated",
            "groupId": group_id,
            "group": view
        }).to_string();
        state.ws_hub.send_to_account_devices(member_id, &frame);
    }
}

pub(crate) fn broadcast_roster_changes(state: &AppState, groups: &[String]) {
    for group in groups {
        if let Ok(Some(snapshot)) = state.db.with_conn(|conn| fetch_group_snapshot_conn(conn, group)) {
            broadcast_group_update(state, group, &snapshot);
        }
    }
}

/// `POST /api/v1/groups/create`
pub async fn create_group(
    State(state): State<AppState>,
    Json(req): Json<CreateGroupRequest>,
) -> Result<Json<Value>, AppError> {
    let title = req.title.trim();
    if title.is_empty() || title.chars().count() > 128 {
        return Err(AppError::BadRequest("invalid_group_title".to_string()));
    }
    let group_id = {
        let raw = normalize_hex_id(&req.group_id);
        if raw.is_empty() {
            random_hex(16)
        } else {
            raw
        }
    };
    let actor_id = verify_group_actor(&state, &req.auth, "group_create", title)?;
    let now = now_unix();

    let group_type = if req.group_type.eq_ignore_ascii_case("PUBLIC") {
        "PUBLIC"
    } else {
        "PRIVATE"
    };
    let history_vis = if req.history_visibility.eq_ignore_ascii_case("VISIBLE") {
        "VISIBLE"
    } else {
        "HIDDEN"
    };
    let perms_json = if req.permissions_json.trim().is_empty() {
        "{}".to_string()
    } else {
        req.permissions_json.trim().to_string()
    };
    let appearance_json = if req.appearance_json.trim().is_empty() {
        "{}".to_string()
    } else {
        req.appearance_json.trim().to_string()
    };

    let snapshot = state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO groups(
                group_id, title, description, appearance_json, group_type,
                public_username, history_visibility, permissions_json,
                encryption_mode, epoch, owner_id, created_at, updated_at
             ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, 'PAIRWISE', 1, ?9, ?10, ?10)",
            params![
                group_id,
                title,
                req.description.trim(),
                appearance_json,
                group_type,
                req.public_username.trim().to_ascii_lowercase(),
                history_vis,
                perms_json,
                actor_id,
                now
            ],
        )?;

        conn.execute(
            "INSERT OR IGNORE INTO group_members(group_id, public_id, role, joined_at)
             VALUES(?1, ?2, 'OWNER', ?3)",
            params![group_id, actor_id, now],
        )?;

        for raw_m in &req.member_ids {
            let trimmed_m = raw_m.trim();
            let stripped_m = trimmed_m.strip_prefix("dm_").or_else(|| trimmed_m.strip_prefix("DM_")).unwrap_or(trimmed_m);
            let member_id = normalize_hex_id(stripped_m);
            if member_id.is_empty() || member_id == actor_id {
                continue;
            }
            if direct_group_invite_allowed(conn, &actor_id, &member_id, false)? {
                conn.execute(
                    "INSERT OR IGNORE INTO group_members(group_id, public_id, role, joined_at)
                     VALUES(?1, ?2, 'MEMBER', ?3)",
                    params![group_id, member_id, now],
                )?;
            }
        }

        // All initial members belong to a single unpublished epoch.
        conn.execute("UPDATE groups SET epoch = 1 WHERE group_id = ?1", params![group_id])?;
        maybe_upgrade_encryption_mode(conn, &group_id, now)?;
        let primary_code = random_hex(12);
        conn.execute(
            "INSERT OR IGNORE INTO group_invites(
                code, group_id, created_by, label, is_primary, requires_approval, max_uses, uses, expires_at, revoked, created_at
             ) VALUES(?1, ?2, ?3, 'primary', 1, 0, 0, 0, 0, 0, ?4)",
            params![primary_code, group_id, actor_id, now],
        )?;
        let _ = record_group_event(conn, &group_id, &actor_id, "GROUP_SETTINGS", "GROUP_INFO", "group_created", now);
        fetch_group_snapshot_conn(conn, &group_id)?
            .ok_or_else(|| AppError::internal("group_create_missing"))
    })?;

    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({ "status": "created", "group": group_snapshot_response(&state, &snapshot, &actor_id)? })))
}

/// `POST /api/v1/groups/update`
pub async fn update_group(
    State(state): State<AppState>,
    Json(req): Json<UpdateGroupRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    if group_id.is_empty() {
        return Err(AppError::BadRequest("invalid_group_id".to_string()));
    }
    let actor_id = verify_group_actor(&state, &req.auth, "group_update", &group_id)?;
    let now = now_unix();

    let snapshot = state.db.with_conn(|connection| {
        let conn = connection.transaction()?;
        let role: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        let Some(role) = role else {
            return Err(AppError::Forbidden("not_group_member".to_string()));
        };
        if role != "OWNER" {
            let owner_settings = req.group_type.is_some() || req.public_username.is_some()
                || req.history_visibility.is_some() || req.permissions_json.is_some()
                || req.slow_mode_seconds.is_some() || req.auto_delete_seconds.is_some()
                || req.reactions_mode.is_some() || req.join_approval_required.is_some()
                || req.apply_to_existing_links.is_some() || req.recent_actions_public.is_some()
                || req.protect_content.is_some() || req.appearance_json.is_some()
                || req.hidden_chat_events.is_some() || req.hide_members.is_some();
            if owner_settings || !group_member_right(&conn, &group_id, &actor_id, &role, "changeGroupInfo")? {
                return Err(AppError::Forbidden("insufficient_group_rights".to_string()));
            }
        }

        let audit_fields = [
            "title", "description", "avatarSpec", "groupType", "publicUsername", "historyVisibility",
            "permissionsJson", "slowModeSeconds", "autoDeleteSeconds", "reactionsMode", "joinApprovalRequired"
        ];
        let read_audit = || conn.query_row(
            "SELECT title,description,avatar_spec,group_type,public_username,history_visibility,
                    permissions_json,CAST(slow_mode_seconds AS TEXT),CAST(auto_delete_seconds AS TEXT),
                    reactions_mode,CAST(join_approval_required AS TEXT)
             FROM groups WHERE group_id = ?1",
            params![group_id],
            |row| (0..audit_fields.len()).map(|i| row.get::<_, String>(i)).collect::<Result<Vec<_>, _>>(),
        );
        let audit_before = read_audit()?;
        let policy_before = if req.protect_content.is_some() || req.permissions_json.is_some()
            || req.recent_actions_public.is_some()
        {
            Some(conn.query_row(
                "SELECT protect_content, permissions_json, recent_actions_public FROM groups WHERE group_id = ?1",
                params![group_id],
                |row| Ok((row.get::<_, i64>(0)? != 0, row.get::<_, String>(1)?, row.get::<_, i64>(2)? != 0)),
            )?)
        } else {
            None
        };

        if req.encryption_mode.is_some() || req.delivery_devices.is_some() {
            if role != "OWNER" {
                return Err(AppError::Forbidden("group_owner_required".into()));
            }
            let (Some(mode), Some(devices)) = (&req.encryption_mode, &req.delivery_devices) else {
                return Err(AppError::BadRequest("invalid_group_encryption_policy".into()));
            };
            if !matches!(mode.as_str(), "PAIRWISE" | "SENDER_KEYS") || !matches!(devices.as_str(), "MASTER_ONLY" | "ALL") {
                return Err(AppError::BadRequest("invalid_group_encryption_policy".into()));
            }
            let members: i64 = conn.query_row(
                "SELECT COUNT(*) FROM group_members WHERE group_id = ?1", params![group_id], |row| row.get(0),
            )?;
            if mode == "PAIRWISE" && members > ADAPTIVE_PAIRWISE_LIMIT {
                return Err(AppError::Conflict("group_pairwise_limit".into()));
            }
            let updated = conn.execute(
                "UPDATE groups SET encryption_mode = ?2, delivery_devices = ?3, epoch = epoch + 1, updated_at = ?4
                 WHERE group_id = ?1 AND (encryption_mode != ?2 OR delivery_devices != ?3)",
                params![group_id, mode, devices, now],
            )?;
            if updated > 0 {
                if devices == "MASTER_ONLY" {
                    conn.execute(
                        "DELETE FROM offline_envelopes WHERE group_id = ?1 AND NOT EXISTS (
                            SELECT 1 FROM devices d WHERE d.public_id = offline_envelopes.recipient_id
                            AND d.device_id = offline_envelopes.target_device_id AND d.role = 'master' AND d.revoked = 0
                        )",
                        params![group_id],
                    )?;
                }
                record_group_event(&conn, &group_id, &actor_id, "GROUP_SETTINGS", "GROUP_ENCRYPTION", &format!("{mode}:{devices}"), now)?;
            }
        }

        if let Some(ref title) = req.title {
            let trimmed = title.trim();
            if !trimmed.is_empty() {
                conn.execute(
                    "UPDATE groups SET title = ?2, updated_at = ?3 WHERE group_id = ?1",
                    params![group_id, trimmed, now],
                )?;
            }
        }
        if let Some(ref desc) = req.description {
            conn.execute(
                "UPDATE groups SET description = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, desc.trim(), now],
            )?;
        }
        if let Some(ref avatar) = req.avatar_spec {
            conn.execute(
                "UPDATE groups SET avatar_spec = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, avatar.trim(), now],
            )?;
        }
        if let Some(hidden) = req.hide_members {
            if conn.execute(
                "UPDATE groups SET hide_members = ?2, updated_at = ?3 WHERE group_id = ?1 AND hide_members != ?2",
                params![group_id, hidden, now],
            )? > 0 {
                record_group_event(&conn, &group_id, &actor_id, "GROUP_SETTINGS", "GROUP_INFO",
                    if hidden { "members_hidden" } else { "members_visible" }, now)?;
            }
        }
        if let Some(ref requested) = req.hidden_chat_events {
            let allowed = ["JOINS", "ADDITIONS", "PROFILE", "OTHER"];
            if requested.len() > allowed.len() || requested.iter().any(|key| !allowed.contains(&key.as_str())) {
                return Err(AppError::BadRequest("invalid_chat_event_visibility".into()));
            }
            let mut values = requested.clone();
            values.sort_unstable();
            values.dedup();
            let previous: String = conn.query_row(
                "SELECT hidden_chat_events_json FROM groups WHERE group_id = ?1",
                params![group_id], |row| row.get(0),
            )?;
            let previous: Vec<String> = serde_json::from_str(&previous).unwrap_or_default();
            let changes: Vec<_> = allowed.iter().filter_map(|category| {
                let was_hidden = previous.iter().any(|value| value.as_str() == *category);
                let hidden = values.iter().any(|value| value.as_str() == *category);
                (was_hidden != hidden).then(|| json!({"field": format!("chatEvents.{category}"), "enabled": !hidden}))
            }).collect();
            let value = json!(values).to_string();
            if conn.execute(
                "UPDATE groups SET hidden_chat_events_json = ?2, updated_at = ?3
                 WHERE group_id = ?1 AND hidden_chat_events_json != ?2",
                params![group_id, value, now],
            )? > 0 {
                if !changes.is_empty() {
                    audit::record_with_changes(&conn, &group_id, &actor_id, "GROUP_SETTINGS",
                        "GROUP_INFO", "chat_events_updated", now, &changes)?;
                }
            }
        }
        if let Some(ref appearance) = req.appearance_json {
            let previous: String = conn.query_row(
                "SELECT appearance_json FROM groups WHERE group_id = ?1",
                params![group_id],
                |row| row.get(0),
            )?;
            let previous = serde_json::from_str::<serde_json::Value>(&previous).unwrap_or_default();
            let next = serde_json::from_str::<serde_json::Value>(appearance)
                .map_err(|_| AppError::BadRequest("invalid_group_appearance".to_string()))?;
            if !next.is_object() {
                return Err(AppError::BadRequest("invalid_group_appearance".to_string()));
            }
            if previous != next {
                conn.execute(
                    "UPDATE groups SET appearance_json = ?2, updated_at = ?3 WHERE group_id = ?1",
                    params![group_id, appearance.trim(), now],
                )?;
                let wallpaper = ["wallpaperId", "wallpaperPhotoSpec", "wallpaperBlur", "wallpaperDim", "wallpaperMotion"];
                let mut changes = audit::field_changes(&previous, &next, &wallpaper);
                let summary = if changes.is_empty() { "appearance_updated" } else { "wallpaper_updated" };
                changes.extend(audit::field_changes(&previous, &next, &["chatTheme", "profileColorIndex"]));
                audit::record_with_changes(&conn, &group_id, &actor_id, "GROUP_SETTINGS",
                    "GROUP_INFO", summary, now, &changes)?;
            }
        }
        if let Some(ref gtype) = req.group_type {
            let normalized = if gtype.eq_ignore_ascii_case("PUBLIC") {
                "PUBLIC"
            } else {
                "PRIVATE"
            };
            conn.execute(
                "UPDATE groups SET group_type = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, normalized, now],
            )?;
        }
        if let Some(ref uname) = req.public_username {
            conn.execute(
                "UPDATE groups SET public_username = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, uname.trim().to_ascii_lowercase(), now],
            )?;
        }
        if let Some(ref hist) = req.history_visibility {
            let normalized = if hist.eq_ignore_ascii_case("VISIBLE") {
                "VISIBLE"
            } else {
                "HIDDEN"
            };
            conn.execute(
                "UPDATE groups SET history_visibility = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, normalized, now],
            )?;
        }
        if let Some(ref perms) = req.permissions_json {
            conn.execute(
                "UPDATE groups SET permissions_json = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, perms.trim(), now],
            )?;
        }
        if let Some(slow) = req.slow_mode_seconds {
            conn.execute(
                "UPDATE groups SET slow_mode_seconds = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, slow.max(0), now],
            )?;
        }
        if let Some(auto_del) = req.auto_delete_seconds {
            conn.execute(
                "UPDATE groups SET auto_delete_seconds = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, auto_del.max(0), now],
            )?;
        }
        if let Some(ref react) = req.reactions_mode {
            conn.execute(
                "UPDATE groups SET reactions_mode = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, react.trim(), now],
            )?;
        }
        if let Some(jar) = req.join_approval_required {
            conn.execute(
                "UPDATE groups SET join_approval_required = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, if jar { 1 } else { 0 }, now],
            )?;
            if req.apply_to_existing_links == Some(true) {
                conn.execute(
                    "UPDATE group_invites SET requires_approval = ?2 WHERE group_id = ?1 AND revoked = 0",
                    params![group_id, if jar { 1 } else { 0 }],
                )?;
            }
        }
        if let Some(rap) = req.recent_actions_public {
            conn.execute(
                "UPDATE groups SET recent_actions_public = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, if rap { 1 } else { 0 }, now],
            )?;
        }
        if let Some(pc) = req.protect_content {
            conn.execute(
                "UPDATE groups SET protect_content = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, if pc { 1 } else { 0 }, now],
            )?;
        }

        if let Some((protected, permissions, recent_public)) = policy_before {
            let flags = |raw: &str, protected: bool| {
                let value = serde_json::from_str::<Value>(raw).unwrap_or_default();
                (
                    protected || value["blockScreenshots"].as_bool().unwrap_or(false),
                    protected || value["restrictCopyForward"].as_bool().unwrap_or(false),
                )
            };
            let before = flags(&permissions, protected);
            let after = flags(
                req.permissions_json.as_deref().unwrap_or(&permissions),
                req.protect_content.unwrap_or(protected),
            );
            for (changed, new_value, enabled, disabled) in [
                (before.0 != after.0, after.0, "screenshots_blocked", "screenshots_allowed"),
                (before.1 != after.1, after.1, "copy_forward_blocked", "copy_forward_allowed"),
                (req.recent_actions_public.is_some_and(|value| value != recent_public),
                    req.recent_actions_public.unwrap_or(recent_public), "recent_actions_opened", "recent_actions_closed"),
            ] {
                if changed {
                    record_group_event(&conn, &group_id, &actor_id, "GROUP_SETTINGS", "GROUP_INFO",
                        if new_value { enabled } else { disabled }, now)?;
                }
            }
        }

        let audit_after = read_audit()?;
        if audit_before[2] != audit_after[2] {
            let action = if audit_after[2].is_empty() { "avatar_removed" } else { "avatar_updated" };
            record_group_event(&conn, &group_id, &actor_id, "GROUP_SETTINGS", "GROUP_INFO", action, now)?;
        }
        let mut changes: Vec<_> = audit_fields.iter().enumerate()
            .filter(|(index, _)| *index != 2 && audit_before[*index] != audit_after[*index])
            .map(|(_, field)| json!({"field": field})).collect();
        if audit_before[6] != audit_after[6] {
            changes.extend(audit::permission_changes(
                &serde_json::from_str(&audit_before[6]).unwrap_or_default(),
                &serde_json::from_str(&audit_after[6]).unwrap_or_default(),
            ));
        }
        if !changes.is_empty() {
            let summary = if changes.len() == 1 && changes[0]["field"] == "title" {
                "title_updated"
            } else {
                "settings_updated"
            };
            audit::record_with_changes(&conn, &group_id, &actor_id, "GROUP_SETTINGS",
                "GROUP_INFO", summary, now, &changes)?;
        }

        roster::finish_transition(&conn, &group_id, &actor_id, &req.auth.device_id, req.roster_transition.as_ref(), now)?;
        let snapshot = fetch_group_snapshot_conn(&conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))?;
        conn.commit()?;
        Ok(snapshot)
    })?;

    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({ "status": "updated", "group": group_snapshot_response(&state, &snapshot, &actor_id)? })))
}

fn physical_delete_group_conn(conn: &Connection, group_id: &str) -> Result<(), AppError> {
    conn.execute(
        "DELETE FROM group_invite_uses WHERE code IN (SELECT code FROM group_invites WHERE group_id = ?1)",
        params![group_id],
    )?;
    conn.execute("DELETE FROM group_invites WHERE group_id = ?1", params![group_id])?;
    conn.execute("DELETE FROM group_join_requests WHERE group_id = ?1", params![group_id])?;
    conn.execute("DELETE FROM group_events WHERE group_id = ?1", params![group_id])?;
    conn.execute("DELETE FROM group_greetings WHERE group_id = ?1", params![group_id])?;
    conn.execute("DELETE FROM group_bans WHERE group_id = ?1", params![group_id])?;
    conn.execute("DELETE FROM group_send_receipts WHERE group_id = ?1", params![group_id])?;
    conn.execute("DELETE FROM pending_group_read_receipts WHERE group_id = ?1", params![group_id])?;
    conn.execute("DELETE FROM group_members WHERE group_id = ?1", params![group_id])?;
    conn.execute("DELETE FROM groups WHERE group_id = ?1", params![group_id])?;
    Ok(())
}

/// `POST /api/v1/groups/delete`
/// Physically dissolves & deletes a group if called by its `OWNER`, or removes a non-owner member
/// (dissolving automatically if no members remain).
pub async fn delete_group(
    State(state): State<AppState>,
    Json(req): Json<GroupSnapshotRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    if group_id.is_empty() {
        return Err(AppError::BadRequest("invalid_group_id".to_string()));
    }
    let actor_id = verify_group_actor(&state, &req.auth, "group_delete", &group_id)?;
    let now = now_unix();

    enum DeleteOutcome {
        Dissolved(Vec<String>),
        Left(Value),
    }

    let outcome = state.db.with_conn(|conn| {
        let role: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        let Some(role) = role else {
            // Already deleted / not a member -> idempotent success so client stops retrying
            return Ok(DeleteOutcome::Dissolved(vec![actor_id.clone()]));
        };

        if role == "OWNER" {
            let mut stmt = conn.prepare("SELECT public_id FROM group_members WHERE group_id = ?1
                UNION SELECT public_id FROM group_bans WHERE group_id = ?1")?;
            let member_ids: Vec<String> = stmt
                .query_map(params![group_id], |r| r.get(0))?
                .collect::<Result<Vec<_>, _>>()?;
            drop(stmt);
            physical_delete_group_conn(conn, &group_id)?;
            Ok(DeleteOutcome::Dissolved(member_ids))
        } else {
            if roster::requires_approved_join(conn, &group_id)? {
                return Err(AppError::Conflict("group_roster_transition_required".into()));
            }
            conn.execute(
                "DELETE FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id],
            )?;
            let remaining: i64 = conn.query_row(
                "SELECT COUNT(*) FROM group_members WHERE group_id = ?1",
                params![group_id],
                |r| r.get(0),
            )?;
            if remaining <= 0 {
                physical_delete_group_conn(conn, &group_id)?;
                Ok(DeleteOutcome::Dissolved(vec![actor_id.clone()]))
            } else {
                let _ = record_group_event(conn, &group_id, &actor_id, "MEMBERS_ADMINS", "MEMBER_LEFT", &actor_id, now);
                conn.execute(
                    "UPDATE groups SET updated_at = ?2 WHERE group_id = ?1",
                    params![group_id, now],
                )?;
                maybe_upgrade_encryption_mode(conn, &group_id, now)?;
                let snap = fetch_group_snapshot_conn(conn, &group_id)?
                    .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))?;
                Ok(DeleteOutcome::Left(snap))
            }
        }
    })?;

    match outcome {
        DeleteOutcome::Dissolved(member_ids) => {
            let notice = json!({
                "type": "group_deleted",
                "groupId": group_id
            })
            .to_string();
            for mid in member_ids {
                state.ws_hub.send_to_account_devices(&mid, &notice);
            }
            Ok(Json(json!({ "status": "deleted", "groupId": group_id })))
        }
        DeleteOutcome::Left(snapshot) => {
            broadcast_group_update(&state, &group_id, &snapshot);
            let notice = json!({
                "type": "group_removed",
                "groupId": group_id,
                "publicId": actor_id
            })
            .to_string();
            state.ws_hub.send_to_account_devices(&actor_id, &notice);
            Ok(Json(json!({ "status": "left", "groupId": group_id })))
        }
    }
}

/// `POST /api/v1/groups/snapshot`
pub async fn get_group_snapshot(
    State(state): State<AppState>,
    Json(req): Json<GroupSnapshotRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    if group_id.is_empty() {
        return Err(AppError::BadRequest("invalid_group_id".to_string()));
    }
    let actor_id = verify_group_actor(&state, &req.auth, "group_snapshot", &group_id)?;
    let snapshot = state.db.with_conn(|conn| {
        let is_member: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        if is_member.is_none() && !group_member_banned(conn, &group_id, &actor_id)? {
            return Err(AppError::Forbidden("not_group_member".to_string()));
        }
        fetch_group_snapshot_conn(conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))
    })?;
    Ok(Json(json!({ "group": group_snapshot_response(&state, &snapshot, &actor_id)? })))
}

/// `POST /api/v1/groups/my`
pub async fn list_my_groups(
    State(state): State<AppState>,
    Json(req): Json<ListGroupsRequest>,
) -> Result<Json<Value>, AppError> {
    let actor_id = verify_group_actor(&state, &req.auth, "group_list", "")?;
    let groups = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT g.group_id FROM groups g JOIN (
                SELECT group_id FROM group_members WHERE public_id = ?1
                UNION SELECT group_id FROM group_bans WHERE public_id = ?1
             ) visible ON visible.group_id = g.group_id
             ORDER BY g.updated_at DESC",
        )?;
        let ids: Vec<String> = stmt
            .query_map(params![actor_id], |r| r.get(0))?
            .collect::<Result<Vec<_>, _>>()?;
        let mut out = Vec::with_capacity(ids.len());
        for gid in ids {
            if let Some(snap) = fetch_group_snapshot_conn(conn, &gid)? {
                out.push(group_snapshot_with_greeting(conn, &snap, &actor_id)?);
            }
        }
        Ok(out)
    })?;
    Ok(Json(json!({ "groups": groups })))
}

/// `POST /api/v1/groups/member`
pub async fn manage_group_member(
    State(state): State<AppState>,
    Json(req): Json<ManageGroupMemberRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    if group_id.is_empty() {
        return Err(AppError::BadRequest("invalid_group_id".to_string()));
    }
    let extra = format!("{}:{}", group_id, req.action.trim());
    let actor_id = verify_group_actor(&state, &req.auth, "group_member", &extra)?;
    let raw_target = req.target_public_id.trim();
    let stripped_target = raw_target.strip_prefix("dm_").or_else(|| raw_target.strip_prefix("DM_")).unwrap_or(raw_target);
    let target_id = normalize_hex_id(stripped_target);
    let action = req.action.trim().to_ascii_lowercase();
    let recipient_confirmed = if action == "add" && !target_id.is_empty() && target_id != actor_id {
        let authorized = state.db.with_conn(|conn| {
            let role = conn.query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id],
                |row| row.get::<_, String>(0),
            ).optional()?;
            match role {
                Some(role) => group_member_right(conn, &group_id, &actor_id, &role, "addMembers"),
                None => Ok(false),
            }
        })?;
        authorized && confirm_contact_invite(&state, &actor_id, &target_id).await?
    } else {
        false
    };
    let now = now_unix();

    let (snapshot, removed_member) = state.db.with_conn(|db| {
        let tx = db.transaction()?;
        let conn = &*tx;
        let actor_role: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        let Some(actor_role) = actor_role else {
            return Err(AppError::Forbidden("not_group_member".to_string()));
        };

        let mut removed = None::<String>;
        let mut added = false;
        let mut unbanned = false;
        let mut changed_role = false;
        let mut changed_rights = Vec::new();
        let mut changed_tag = false;

        match action.as_str() {
            "leave" => {
                if actor_role == "OWNER" {
                    return Err(AppError::BadRequest("owner_must_transfer_before_leave".to_string()));
                }
                conn.execute(
                    "DELETE FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                    params![group_id, actor_id],
                )?;
                removed = Some(actor_id.clone());
            }
            "add" => {
                if !group_member_right(conn, &group_id, &actor_id, &actor_role, "addMembers")? {
                    return Err(AppError::Forbidden("insufficient_group_rights".to_string()));
                }
                if target_id.is_empty() {
                    return Err(AppError::BadRequest("missing_target_public_id".to_string()));
                }
                if !direct_group_invite_allowed(conn, &actor_id, &target_id, recipient_confirmed)? {
                    return Err(AppError::Forbidden("group_invite_restricted".to_string()));
                }
                ensure_not_banned(conn, &group_id, &target_id)?;
                check_explicit_group_capacity(conn, &group_id, &target_id)?;
                added = conn.execute(
                    "INSERT OR IGNORE INTO group_members(group_id, public_id, role, joined_at)
                     VALUES(?1, ?2, 'MEMBER', ?3)",
                    params![group_id, target_id, now],
                )? != 0;
            }
            "remove" | "ban" => {
                let is_owner = actor_role == "OWNER";
                let grant = if action == "ban" { "manageGroupBans" } else { "removeMembers" };
                if !is_owner && !administrator_has_right(conn, &group_id, &actor_id, grant)? {
                    return Err(AppError::Forbidden("insufficient_group_rights".into()));
                }
                let target_role: Option<String> = conn
                    .query_row(
                        "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                        params![group_id, target_id],
                        |r| r.get(0),
                    )
                    .optional()?;
                if action == "ban" && target_role.is_none() && group_member_banned(conn, &group_id, &target_id)? {
                    let snap = fetch_group_snapshot_conn(conn, &group_id)?
                        .ok_or_else(|| AppError::NotFound("group_not_found".into()))?;
                    return Ok((snap, None));
                }
                if actor_id == target_id {
                    return Err(AppError::Forbidden("cannot_moderate_self".into()));
                }
                check_member_removal_target(is_owner, target_role.as_deref())?;
                if action == "ban" {
                    conn.execute(
                        "INSERT INTO group_bans(group_id, public_id, banned_at, restricted_rights_json, avatar_spec)
                         SELECT gm.group_id, gm.public_id, ?3, gm.restricted_rights_json, g.avatar_spec
                         FROM group_members gm JOIN groups g ON g.group_id = gm.group_id
                         WHERE gm.group_id = ?1 AND gm.public_id = ?2",
                        params![group_id, target_id, now],
                    )?;
                    conn.execute("DELETE FROM group_join_requests WHERE group_id = ?1 AND public_id = ?2",
                        params![group_id, target_id])?;
                }
                conn.execute(
                    "DELETE FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                    params![group_id, target_id],
                )?;
                conn.execute(
                    "DELETE FROM offline_envelopes WHERE group_id = ?1 AND recipient_id = ?2",
                    params![group_id, target_id],
                )?;
                conn.execute(
                    "DELETE FROM pending_group_read_receipts WHERE group_id = ?1 AND (from_id = ?2 OR target_id = ?2)",
                    params![group_id, target_id],
                )?;
                removed = Some(target_id.clone());
            }
            "unban" => {
                if actor_role != "OWNER" && !administrator_has_right(conn, &group_id, &actor_id, "manageGroupBans")? {
                    return Err(AppError::Forbidden("insufficient_group_rights".into()));
                }
                if group_member_banned(conn, &group_id, &target_id)? {
                    check_explicit_group_capacity(conn, &group_id, &target_id)?;
                    conn.execute(
                        "INSERT INTO group_members(group_id, public_id, role, joined_at, restricted_rights_json)
                         SELECT group_id, public_id, 'MEMBER', ?3, restricted_rights_json
                         FROM group_bans WHERE group_id = ?1 AND public_id = ?2",
                        params![group_id, target_id, now],
                    )?;
                    conn.execute(
                        "DELETE FROM group_bans WHERE group_id = ?1 AND public_id = ?2",
                        params![group_id, target_id],
                    )?;
                    unbanned = true;
                }
            }
            "promote" | "demote" | "restrict" | "update" => {
                let is_owner = actor_role == "OWNER";
                let own_tag = action == "update" && actor_id == target_id
                    && matches!(actor_role.as_str(), "OWNER" | "ADMIN")
                    && req.admin_rights_json.is_none() && req.restricted_rights_json.is_none()
                    && req.is_anonymous.is_none() && req.role.is_empty();
                let delegated = !is_owner && !own_tag
                    && administrator_has_right(conn, &group_id, &actor_id, "appointGroupAdmins")?;
                let restriction_only = !is_owner && action == "restrict" && actor_id != target_id
                    && req.admin_rights_json.is_none() && req.restricted_rights_json.is_some()
                    && req.custom_title.is_none() && req.tag_color.is_none() && req.is_anonymous.is_none()
                    && req.role.is_empty()
                    && administrator_has_right(conn, &group_id, &actor_id, "manageGroupBans")?;
                if !is_owner && !own_tag && !delegated && !restriction_only {
                    return Err(AppError::Forbidden("insufficient_group_rights".into()));
                }
                let (target_role, appointed_by, previous_rights, previous_restrictions): (String, String, String, String) = conn
                    .query_row(
                        "SELECT role, appointed_by, admin_rights_json, restricted_rights_json FROM group_members
                         WHERE group_id = ?1 AND public_id = ?2",
                        params![group_id, target_id],
                        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                    ).optional()?.ok_or_else(|| AppError::NotFound("group_member_not_found".into()))?;
                if restriction_only && target_role != "MEMBER" {
                    return Err(AppError::Forbidden("insufficient_group_rights".into()));
                }
                if !own_tag && target_role == "OWNER" {
                    return Err(AppError::Forbidden("cannot_modify_owner_role".into()));
                }
                let next_role = match action.as_str() {
                    "promote" => "ADMIN",
                    "demote" => "MEMBER",
                    _ => target_role.as_str(),
                };
                if (!req.role.is_empty() && !req.role.eq_ignore_ascii_case(next_role))
                    || req.is_anonymous.is_some()
                {
                    return Err(AppError::BadRequest("invalid_member_update".into()));
                }
                let rights = req.admin_rights_json.as_deref().map(|raw| {
                    serde_json::from_str::<Value>(raw).ok().filter(Value::is_object)
                        .ok_or_else(|| AppError::BadRequest("invalid_admin_rights".into()))
                }).transpose()?;
                if rights.is_some() && next_role != "ADMIN" {
                    return Err(AppError::BadRequest("invalid_admin_rights".into()));
                }
                if delegated && !restriction_only {
                    let permitted_target = match (action.as_str(), target_role.as_str()) {
                        ("promote", "MEMBER") => true,
                        ("promote" | "update" | "demote", "ADMIN") => appointed_by == actor_id,
                        _ => false,
                    };
                    if !permitted_target || target_id == actor_id || req.restricted_rights_json.is_some() {
                        return Err(AppError::Forbidden("insufficient_group_rights".into()));
                    }
                    let raw: String = conn.query_row(
                        "SELECT admin_rights_json FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                        params![group_id, actor_id], |row| row.get(0),
                    )?;
                    let grants = serde_json::from_str(&raw).unwrap_or_else(|_| json!({}));
                    let previous = if target_role == "ADMIN" {
                        serde_json::from_str(&previous_rights).unwrap_or_else(|_| json!({}))
                    } else {
                        json!({})
                    };
                    if next_role == "MEMBER" {
                        validate_delegated_admin_rights(&grants, &previous, &json!({}))?;
                    } else if let Some(ref next) = rights {
                        validate_delegated_admin_rights(&grants, &previous, next)?;
                    }
                }
                changed_role = target_role != next_role;
                if changed_role {
                    if next_role == "ADMIN" {
                        conn.execute(
                            "UPDATE group_members SET role = 'ADMIN', appointed_by = ?3, admin_rights_json = '{}'
                             WHERE group_id = ?1 AND public_id = ?2",
                            params![group_id, target_id, actor_id],
                        )?;
                    } else {
                        conn.execute(
                            "UPDATE group_members SET role = 'MEMBER', appointed_by = '', admin_rights_json = '{}', is_anonymous = 0
                             WHERE group_id = ?1 AND public_id = ?2",
                            params![group_id, target_id],
                        )?;
                    }
                }
                if let Some(ref title) = req.custom_title {
                    changed_tag |= conn.execute(
                        "UPDATE group_members SET custom_title = ?3 WHERE group_id = ?1 AND public_id = ?2 AND custom_title != ?3",
                        params![group_id, target_id, title.trim().chars().filter(|ch| !ch.is_control()).take(24).collect::<String>()],
                    )? > 0;
                }
                if let Some(color) = req.tag_color {
                    changed_tag |= conn.execute(
                        "UPDATE group_members SET tag_color = ?3 WHERE group_id = ?1 AND public_id = ?2 AND tag_color != ?3",
                        params![group_id, target_id, color.clamp(-1, 5)],
                    )? > 0;
                }
                if let Some(rights) = rights {
                    changed_rights.extend(changed_group_permissions(
                        &serde_json::from_str(&previous_rights).unwrap_or_default(), &rights,
                    ));
                    conn.execute(
                        "UPDATE group_members SET admin_rights_json = ?3 WHERE group_id = ?1 AND public_id = ?2",
                        params![group_id, target_id, rights.to_string()],
                    )?;
                }
                if let Some(ref restricted) = req.restricted_rights_json {
                    let next: Value = serde_json::from_str(restricted)
                        .map_err(|_| AppError::BadRequest("invalid_member_restrictions".into()))?;
                    if !next.is_object() {
                        return Err(AppError::BadRequest("invalid_member_restrictions".into()));
                    }
                    changed_rights.extend(changed_group_permissions(
                        &serde_json::from_str(&previous_restrictions).unwrap_or_default(), &next,
                    ));
                    conn.execute(
                        "UPDATE group_members SET restricted_rights_json = ?3 WHERE group_id = ?1 AND public_id = ?2",
                        params![group_id, target_id, next.to_string()],
                    )?;
                }
            }

            _ => return Err(AppError::BadRequest("unsupported_member_action".to_string())),
        }

        match action.as_str() {
            "add" if added => {
                assign_join_greeting(conn, &group_id, &target_id)?;
                record_group_event(conn, &group_id, &actor_id, "MEMBERS_ADMINS", "MEMBER_ADDED", &target_id, now)?;
            }
            "leave" => {
                let _ = record_group_event(conn, &group_id, &actor_id, "MEMBERS_ADMINS", "MEMBER_LEFT", &actor_id, now);
            }
            "remove" => {
                record_group_event(conn, &group_id, &actor_id, "MEMBERS_ADMINS", "MEMBER_REMOVED", &target_id, now)?;
            }
            "ban" => {
                record_group_event(conn, &group_id, &actor_id, "MEMBERS_ADMINS", "MEMBER_BANNED", &target_id, now)?;
            }
            "unban" if unbanned => {
                record_group_event(conn, &group_id, &actor_id, "MEMBERS_ADMINS", "MEMBER_UNBANNED", &target_id, now)?;
            }
            "promote" | "demote" | "restrict" | "update" => {
                let event = match (action.as_str(), changed_role, changed_rights.is_empty(), changed_tag) {
                    ("promote", true, _, _) => Some("ADMIN_APPOINTED"),
                    ("demote", true, _, _) => Some("ADMIN_REVOKED"),
                    (_, _, false, _) if req.admin_rights_json.is_some() => Some("ADMIN_RIGHTS"),
                    (_, _, false, _) => Some("MEMBER_RIGHTS"),
                    (_, _, _, true) => Some("MEMBER_TAG"),
                    _ => None,
                };
                if let Some(event) = event {
                    audit::record_with_changes(conn, &group_id, &actor_id, "MEMBERS_ADMINS",
                        event, &target_id, now, &changed_rights)?;
                }
            }
            _ => {}
        }

        if removed.is_some() || unbanned {
            conn.execute(
                "UPDATE groups SET updated_at = ?2 WHERE group_id = ?1",
                params![group_id, now],
            )?;
        }
        maybe_upgrade_encryption_mode(conn, &group_id, now)?;
        roster::finish_transition(conn, &group_id, &actor_id, &req.auth.device_id, req.roster_transition.as_ref(), now)?;
        let snap = fetch_group_snapshot_conn(conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))?;
        tx.commit()?;
        Ok((snap, removed))
    })?;

    broadcast_group_update(&state, &group_id, &snapshot);
    if let Some(removed_id) = removed_member {
        let notice = if action == "ban" {
            json!({
                "type": "group_updated", "groupId": group_id,
                "group": group_snapshot_response(&state, &snapshot, &removed_id)?
            })
        } else {
            json!({"type": "group_removed", "groupId": group_id, "publicId": removed_id})
        }.to_string();
        state.ws_hub.send_to_account_devices(&removed_id, &notice);
    }
    Ok(Json(json!({ "status": "ok", "group": group_snapshot_response(&state, &snapshot, &actor_id)? })))
}

/// `POST /api/v1/groups/transfer-ownership`
pub async fn transfer_ownership(
    State(state): State<AppState>,
    Json(req): Json<TransferOwnershipRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    let new_owner_id = normalize_hex_id(&req.new_owner_id);
    if group_id.is_empty() || new_owner_id.is_empty() {
        return Err(AppError::BadRequest("invalid_transfer_request".to_string()));
    }
    let extra = format!("{}:{}", group_id, new_owner_id);
    let actor_id = verify_group_actor(&state, &req.auth, "group_transfer_ownership", &extra)?;
    if actor_id == new_owner_id {
        return Err(AppError::BadRequest("already_owner".to_string()));
    }
    let now = now_unix();

    let snapshot = state.db.with_conn(|connection| {
        let tx = connection.transaction()?;
        let conn = &tx;
        let owner_id: Option<String> = conn
            .query_row(
                "SELECT owner_id FROM groups WHERE group_id = ?1",
                params![group_id],
                |r| r.get(0),
            )
            .optional()?;
        let Some(owner_id) = owner_id else {
            return Err(AppError::NotFound("group_not_found".to_string()));
        };
        if owner_id != actor_id {
            return Err(AppError::Forbidden("only_owner_can_transfer".to_string()));
        }

        let target_exists: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, new_owner_id],
                |r| r.get(0),
            )
            .optional()?;
        if target_exists.is_none() {
            return Err(AppError::NotFound("target_not_group_member".to_string()));
        }

        conn.execute(
            "UPDATE group_members SET role = 'ADMIN', admin_rights_json = '{}' WHERE group_id = ?1 AND public_id = ?2",
            params![group_id, actor_id],
        )?;
        conn.execute(
            "UPDATE group_members SET role = 'OWNER', admin_rights_json = '{}' WHERE group_id = ?1 AND public_id = ?2",
            params![group_id, new_owner_id],
        )?;
        conn.execute(
            "UPDATE groups SET owner_id = ?2, updated_at = ?3 WHERE group_id = ?1",
            params![group_id, new_owner_id, now],
        )?;

        record_group_event(conn, &group_id, &actor_id, "MEMBERS_ADMINS", "OWNERSHIP_TRANSFERRED", &new_owner_id, now)?;
        roster::finish_transition(conn, &group_id, &actor_id, &req.auth.device_id, req.roster_transition.as_ref(), now)?;
        let snapshot = fetch_group_snapshot_conn(conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))?;
        tx.commit()?;
        Ok(snapshot)
    })?;

    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({ "status": "transferred", "group": group_snapshot_response(&state, &snapshot, &actor_id)? })))
}

/// `POST /api/v1/groups/invite/create`
pub async fn create_invite(
    State(state): State<AppState>,
    Json(req): Json<CreateInviteRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    if group_id.is_empty() {
        return Err(AppError::BadRequest("invalid_group_id".to_string()));
    }
    let actor_id = verify_group_actor(&state, &req.auth, "group_invite_create", &group_id)?;
    let now = now_unix();
    let code = random_hex(12);

    let snapshot = state.db.with_conn(|conn| {
        let role: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        if role.as_deref() != Some("OWNER")
            && !administrator_has_right(conn, &group_id, &actor_id, "addMembers")?
        {
            return Err(AppError::Forbidden("insufficient_group_rights".to_string()));
        }
        let is_primary = req.is_primary;
        if is_primary {
            if role.as_deref() != Some("OWNER") {
                return Err(AppError::Forbidden("insufficient_group_rights".into()));
            }
            conn.execute(
                "UPDATE group_invites SET revoked = 1 WHERE group_id = ?1 AND (is_primary = 1 OR label = 'primary')",
                params![group_id],
            )?;
        }
        let normalized_expires = if is_primary || req.expires_at <= 0 {
            0
        } else if req.expires_at <= 31_536_000 {
            now.saturating_add(req.expires_at)
        } else if req.expires_at > 10_000_000_000 {
            req.expires_at / 1000
        } else {
            req.expires_at
        };
        ensure_not_banned(&conn, &group_id, &actor_id)?;
        let group_req_app: i64 = conn
            .query_row(
                "SELECT join_approval_required FROM groups WHERE group_id = ?1",
                params![group_id],
                |r| r.get(0),
            )
            .unwrap_or(0);
        let normalized_max_uses = if is_primary { 0 } else { req.max_uses.max(0) };
        let normalized_req_app = if is_primary {
            group_req_app != 0
        } else {
            req.requires_approval || (group_req_app != 0)
        };
        conn.execute(
            "INSERT INTO group_invites(
                code, group_id, created_by, label, is_primary, requires_approval, max_uses, uses, expires_at, revoked, created_at
             ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, 0, ?8, 0, ?9)",
            params![
                code,
                group_id,
                actor_id,
                if is_primary { "primary" } else { req.label.trim() },
                if is_primary { 1 } else { 0 },
                if normalized_req_app { 1 } else { 0 },
                normalized_max_uses,
                normalized_expires,
                now
            ],
        )?;
        record_group_event(conn, &group_id, &actor_id, "GROUP_SETTINGS", "INVITE_LINKS", "invite_created", now)?;
        fetch_group_snapshot_conn(conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))
    })?;

    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({
        "status": "created",
        "code": code,
        "inviteUrl": format!("https://api.anongram.kairat.engineer/+{}", code),
        "group": group_snapshot_response(&state, &snapshot, &actor_id)?
    })))
}

/// `GET /api/v1/groups/invite/:code`
pub async fn preview_invite(
    State(state): State<AppState>,
    Path(raw_code): Path<String>,
) -> Result<Json<Value>, AppError> {
    let code = raw_code.trim().trim_start_matches('+').to_string();
    if code.is_empty() {
        return Err(AppError::BadRequest("invalid_invite_code".to_string()));
    }
    let now = now_unix();
    let preview = state.db.with_conn(|conn| {
        let username_lookup = code.trim_start_matches('@').to_ascii_lowercase();
        let row: Option<(String, i64, i64, i64, i64, i64)> = if !code.starts_with('@') {
            conn.query_row(
                "SELECT group_id, requires_approval, max_uses, uses, expires_at, revoked
                 FROM group_invites WHERE code = ?1",
                params![code],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?)),
            )
            .optional()?
        } else {
            None
        };
        if let Some((group_id, requires_approval, max_uses, uses, expires_at, revoked)) = row {
            if revoked != 0 {
                return Err(AppError::Gone("invite_revoked".to_string()));
            }
            let norm_exp = if expires_at > 10_000_000_000 { expires_at / 1000 } else { expires_at };
            if norm_exp > 0 && now > norm_exp {
                return Err(AppError::Gone("invite_expired".to_string()));
            }
            if max_uses > 0 && uses >= max_uses {
                return Err(AppError::Gone("invite_limit_reached".to_string()));
            }
            let (title, description, avatar_spec, group_type, _join_approval_required, member_count): (String, String, String, String, i64, i64) = conn.query_row(
                "SELECT g.title, g.description, g.avatar_spec, g.group_type, g.join_approval_required,
                        (SELECT COUNT(*) FROM group_members gm WHERE gm.group_id = g.group_id)
                 FROM groups g WHERE g.group_id = ?1",
                params![group_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?)),
            )?;
            return Ok(json!({
                "code": code,
                "groupId": group_id,
                "title": title,
                "description": description,
                "avatarSpec": avatar_spec,
                "groupType": group_type,
                "memberCount": member_count,
                "rosterDigest": roster::active_digest(conn, &group_id)?,
                "requiresApprovalWithProof": requires_approval != 0,
                "requiresApproval": requires_approval != 0 || roster::requires_approved_join(conn, &group_id)?
            }));
        }

        let public_row: Option<(String, String, String, String, String, i64, i64)> = conn
            .query_row(
                "SELECT g.group_id, g.title, g.description, g.avatar_spec, g.group_type, g.join_approval_required,
                        (SELECT COUNT(*) FROM group_members gm WHERE gm.group_id = g.group_id)
                 FROM groups g WHERE LOWER(g.public_username) = ?1 AND g.group_type = 'PUBLIC' LIMIT 1",
                params![username_lookup],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?, r.get(6)?)),
            )
            .optional()?;
        let Some((group_id, title, description, avatar_spec, group_type, join_approval_required, member_count)) = public_row else {
            return Err(AppError::NotFound("invite_not_found".to_string()));
        };
        Ok(json!({
            "code": code,
            "groupId": group_id,
            "title": title,
            "description": description,
            "avatarSpec": avatar_spec,
            "groupType": group_type,
            "memberCount": member_count,
            "requiresApproval": join_approval_required != 0 || roster::requires_approved_join(conn, &group_id)?
        }))
    })?;
    Ok(Json(preview))
}

/// `POST /api/v1/groups/invite/join`
pub async fn join_by_invite(
    State(state): State<AppState>,
    Json(req): Json<JoinInviteRequest>,
) -> Result<Json<Value>, AppError> {
    let code = req.code.trim().trim_start_matches('+').to_string();
    if code.is_empty() {
        return Err(AppError::BadRequest("invalid_invite_code".to_string()));
    }
    let actor_id = verify_group_actor(&state, &req.auth, "group_invite_join", &code)?;
    let now = now_unix();

    let (group_id, pending, snapshot) = state.db.with_conn(|connection| {
        let conn = connection.transaction()?;
        let username_lookup = code.trim_start_matches('@').to_ascii_lowercase();
        let row: Option<(String, i64, i64, i64, i64, i64)> = if !code.starts_with('@') {
            conn.query_row(
                "SELECT group_id, requires_approval, max_uses, uses, expires_at, revoked
                 FROM group_invites WHERE code = ?1",
                params![code],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?)),
            )
            .optional()?
        } else {
            None
        };
        let (group_id, inv_req_app, matched_invite_code): (String, i64, String) = if let Some((gid, req_app, max_uses, uses, expires_at, revoked)) = row {
            if revoked != 0 {
                return Err(AppError::Gone("invite_revoked".to_string()));
            }
            let norm_exp = if expires_at > 10_000_000_000 { expires_at / 1000 } else { expires_at };
            if norm_exp > 0 && now > norm_exp {
                return Err(AppError::Gone("invite_expired".to_string()));
            }
            if max_uses > 0 && uses >= max_uses {
                return Err(AppError::Gone("invite_limit_reached".to_string()));
            }
            (gid, req_app, code.clone())
        } else {
            let public_gid: Option<String> = conn
                .query_row(
                    "SELECT group_id FROM groups WHERE LOWER(public_username) = ?1 AND group_type = 'PUBLIC' LIMIT 1",
                    params![username_lookup],
                    |r| r.get(0),
                )
                .optional()?;
            let Some(gid) = public_gid else {
                return Err(AppError::NotFound("invite_not_found".to_string()));
            };
            (gid, 0, String::new())
        };

        ensure_not_banned(&conn, &group_id, &actor_id)?;

        let already_member: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2 LIMIT 1",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        if already_member.is_some() {
            let snap = fetch_group_snapshot_conn(&conn, &group_id)?
                .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))?;
            return Ok((group_id, false, snap));
        }

        let group_req_app: i64 = conn
            .query_row(
                "SELECT join_approval_required FROM groups WHERE group_id = ?1",
                params![group_id],
                |r| r.get(0),
            )
            .unwrap_or(0);

        let has_proof = req.invite_claim.is_some() && !matched_invite_code.is_empty();
        let needs_approval = (!has_proof && roster::requires_approved_join(&conn, &group_id)?) || if !matched_invite_code.is_empty() {
            inv_req_app != 0
        } else {
            group_req_app != 0
        };
        if needs_approval {
            let disp: String = conn
                .query_row(
                    "SELECT display_name FROM accounts WHERE public_id = ?1 LIMIT 1",
                    params![actor_id],
                    |r| r.get(0),
                )
                .unwrap_or_default();
            let already_requested: bool = conn.query_row(
                "SELECT EXISTS(SELECT 1 FROM group_join_requests WHERE group_id = ?1 AND public_id = ?2)",
                params![group_id, actor_id], |row| row.get(0),
            )?;
            conn.execute(
                "INSERT INTO group_join_requests(group_id, public_id, display_name, invite_code, created_at)
                 VALUES(?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(group_id, public_id) DO UPDATE SET
                   display_name = excluded.display_name, invite_code = excluded.invite_code",
                params![group_id, actor_id, disp, matched_invite_code, now],
            )?;
            if !already_requested {
                record_group_event(&conn, &group_id, &actor_id, "MEMBERS_ADMINS", "JOIN_REQUEST_CREATED", &actor_id, now)?;
            }
            let snap = fetch_group_snapshot_conn(&conn, &group_id)?
                .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))?;
            conn.commit()?;
            return Ok((group_id, true, snap));
        }

        check_explicit_group_capacity(&conn, &group_id, &actor_id)?;
        let inserted = conn.execute(
            "INSERT OR IGNORE INTO group_members(group_id, public_id, role, joined_at)
             VALUES(?1, ?2, 'MEMBER', ?3)",
            params![group_id, actor_id, now],
        )?;
        if inserted > 0 && has_proof {
            let claim = req.invite_claim.ok_or_else(|| AppError::Forbidden("invalid_group_invite_proof".into()))?;
            roster::finish_invite_join(&conn, &group_id, &actor_id, &matched_invite_code, claim, now)?;
        }
        if inserted > 0 && !matched_invite_code.is_empty() {
            conn.execute(
                "INSERT OR IGNORE INTO group_invite_uses(code, public_id, joined_at) VALUES(?1, ?2, ?3)",
                params![matched_invite_code, actor_id, now],
            )?;
            conn.execute(
                "UPDATE group_invites SET uses = uses + 1 WHERE code = ?1",
                params![matched_invite_code],
            )?;
        }
        if inserted > 0 {
            conn.execute("DELETE FROM group_join_requests WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id])?;
            assign_join_greeting(&conn, &group_id, &actor_id)?;
            let event = if matched_invite_code.is_empty() { "MEMBER_JOINED_PUBLIC" } else { "MEMBER_JOINED_VIA_LINK" };
            record_group_event(&conn, &group_id, &actor_id, "MEMBERS_ADMINS", event, &actor_id, now)?;
        }
        maybe_upgrade_encryption_mode(&conn, &group_id, now)?;
        let snap = fetch_group_snapshot_conn(&conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))?;
        conn.commit()?;
        Ok((group_id, false, snap))
    })?;

    broadcast_group_update(&state, &group_id, &snapshot);
    if pending {
        Ok(Json(json!({ "status": "pending_approval", "groupId": group_id })))
    } else {
        Ok(Json(json!({ "status": "joined", "group": group_snapshot_response(&state, &snapshot, &actor_id)? })))
    }
}

/// `POST /api/v1/groups/invite/revoke`
pub async fn revoke_invite(
    State(state): State<AppState>,
    Json(req): Json<RevokeInviteRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    let code = req.code.trim().trim_start_matches('+').to_string();
    if group_id.is_empty() || code.is_empty() {
        return Err(AppError::BadRequest("invalid_revoke_request".to_string()));
    }
    let extra = format!("{}:{}", group_id, code);
    let actor_id = verify_group_actor(&state, &req.auth, "group_invite_revoke", &extra)?;

    let snapshot = state.db.with_conn(|conn| {
        let role: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        if role.as_deref() != Some("OWNER")
            && !administrator_has_right(conn, &group_id, &actor_id, "addMembers")?
        {
            return Err(AppError::Forbidden("insufficient_group_rights".to_string()));
        }
        let revoked = conn.execute(
            "UPDATE group_invites SET revoked = 1
             WHERE group_id = ?1 AND code = ?2 AND revoked = 0
               AND (?3 OR (created_by = ?4 AND is_primary = 0))",
            params![group_id, code, role.as_deref() == Some("OWNER"), actor_id],
        )?;
        if revoked == 0 {
            return Err(AppError::NotFound("invite_not_found".into()));
        }
        let _ = record_group_event(conn, &group_id, &actor_id, "GROUP_SETTINGS", "INVITE_LINKS", "invite_revoked", now_unix());
        fetch_group_snapshot_conn(conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))
    })?;

    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({ "status": "revoked", "group": group_snapshot_response(&state, &snapshot, &actor_id)? })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CheckGroupUsernameQuery {
    pub username: String,
    #[serde(default)]
    pub group_id: String,
}

/// `GET /api/v1/groups/check-username?username=...&groupId=...`
pub async fn check_group_username(
    State(state): State<AppState>,
    Query(q): Query<CheckGroupUsernameQuery>,
) -> Result<Json<Value>, AppError> {
    let norm = q.username.trim().trim_start_matches('@').to_ascii_lowercase();
    let gid = normalize_hex_id(&q.group_id);
    let valid = norm.len() >= 5
        && norm.len() <= 32
        && norm.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_');
    if !valid {
        return Ok(Json(json!({
            "available": false,
            "reason": "invalid_format",
            "normalized": norm
        })));
    }
    let taken: bool = state.db.with_conn(|conn| {
        let existing_group: Option<String> = conn
            .query_row(
                "SELECT group_id FROM groups WHERE LOWER(public_username) = ?1 AND group_id != ?2 LIMIT 1",
                params![norm, gid],
                |r| r.get(0),
            )
            .optional()?;
        if existing_group.is_some() {
            return Ok(true);
        }
        let existing_handle: Option<String> = conn
            .query_row(
                "SELECT public_id FROM handles WHERE handle_norm = ?1 LIMIT 1",
                params![norm],
                |r| r.get(0),
            )
            .optional()?;
        Ok(existing_handle.is_some())
    })?;
    Ok(Json(json!({
        "available": !taken,
        "normalized": norm
    })))
}

#[derive(Deserialize)]
pub struct SearchGroupsQuery {
    pub q: String,
}

/// `GET /api/v1/groups/search?q=...`
pub async fn search_public_groups(
    State(state): State<AppState>,
    Query(query): Query<SearchGroupsQuery>,
) -> Result<Json<Value>, AppError> {
    let needle = query.q.trim().trim_start_matches('@').to_ascii_lowercase();
    if needle.is_empty() {
        return Ok(Json(json!({ "groups": [] })));
    }
    let like = format!("%{needle}%");
    let items = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT g.group_id, g.title, g.description, g.avatar_spec, g.public_username,
                    (SELECT COUNT(*) FROM group_members gm WHERE gm.group_id = g.group_id)
             FROM groups g
             WHERE g.group_type = 'PUBLIC'
               AND (LOWER(g.title) LIKE ?1 OR LOWER(g.public_username) LIKE ?1)
             ORDER BY g.updated_at DESC
             LIMIT 25",
        )?;
        let rows = stmt
            .query_map(params![like], |r| {
                Ok(json!({
                    "groupId": r.get::<_, String>(0)?,
                    "title": r.get::<_, String>(1)?,
                    "description": r.get::<_, String>(2)?,
                    "avatarSpec": r.get::<_, String>(3)?,
                    "publicUsername": r.get::<_, String>(4)?,
                    "memberCount": r.get::<_, i64>(5)?,
                }))
            })?
            .collect::<Result<Vec<_>, _>>()?;
        Ok(rows)
    })?;
    Ok(Json(json!({ "groups": items })))
}

/// `POST /api/v1/groups/recent-actions`
pub async fn get_recent_actions(
    State(state): State<AppState>,
    Json(req): Json<GroupSnapshotRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = req.group_id.trim().to_string();
    let actor_id = verify_group_actor(
        &state,
        &req.auth,
        "groups_recent_actions",
        &group_id,
    )?;
    let events = state.db.with_conn(|conn| {
        let info: Option<(String, i64)> = conn
            .query_row(
                "SELECT gm.role, COALESCE(g.recent_actions_public, 0)
                 FROM group_members gm
                 JOIN groups g ON g.group_id = gm.group_id
                 WHERE gm.group_id = ?1 AND gm.public_id = ?2 LIMIT 1",
                params![group_id, actor_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let Some((r, is_public)) = info else {
            return Err(AppError::Forbidden("not_group_member".to_string()));
        };
        if r != "OWNER" && r != "ADMIN" && is_public == 0 {
            return Err(AppError::Forbidden("insufficient_group_rights".to_string()));
        }
        let can_view_requests = r == "OWNER" || administrator_has_right(conn, &group_id, &actor_id, "addMembers")?;
        let mut stmt = conn.prepare(
            "SELECT e.id, e.actor_id, e.actor_name, e.category, e.event_type, e.summary, e.created_at,
                    COALESCE(NULLIF(a.display_name, ''), ''), e.changes_json
             FROM group_events e LEFT JOIN accounts a ON a.public_id = e.summary
             WHERE e.group_id = ?1 AND (?2 OR e.event_type NOT IN
               ('JOIN_REQUEST_CREATED', 'JOIN_REQUEST_APPROVED', 'JOIN_REQUEST_REJECTED'))
             ORDER BY e.created_at DESC, e.id DESC
             LIMIT 500",
        )?;
        let rows = stmt
            .query_map(params![group_id, can_view_requests], |r| {
                Ok(json!({
                    "id": r.get::<_, i64>(0)?,
                    "actorId": r.get::<_, String>(1)?,
                    "actorName": r.get::<_, String>(2)?,
                    "category": r.get::<_, String>(3)?,
                    "eventType": r.get::<_, String>(4)?,
                    "summary": r.get::<_, String>(5)?,
                    "createdAt": r.get::<_, i64>(6)?,
                    "targetName": r.get::<_, String>(7)?,
                    "changes": serde_json::from_str::<Value>(&r.get::<_, String>(8)?).unwrap_or_else(|_| json!([])),
                }))
            })?
            .collect::<Result<Vec<_>, _>>()?;
        Ok(rows)
    })?;
    Ok(Json(json!({ "events": events })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LogGroupEventRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    pub category: String,
    pub event_type: String,
    #[serde(default)]
    pub summary: String,
}

/// `POST /api/v1/groups/event`
pub async fn log_group_event(
    State(state): State<AppState>,
    Json(req): Json<LogGroupEventRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    if group_id.is_empty() {
        return Err(AppError::BadRequest("invalid_group_id".to_string()));
    }
    let actor_id = verify_group_actor(&state, &req.auth, "groups_event", &group_id)?;
    let event_type = req.event_type.trim();
    let summary = req.summary.trim();
    if req.category.trim() != "MESSAGES" || !matches!(event_type, "MSG_PINNED" | "MSG_DELETED") {
        return Err(AppError::BadRequest("unsupported_group_message_event".into()));
    }
    if summary.is_empty() || summary.len() > 128 || summary.chars().any(char::is_control) {
        return Err(AppError::BadRequest("invalid_group_event_summary".into()));
    }
    let now = now_unix();
    let snapshot = state.db.with_conn(|conn| {
        let is_member: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2 LIMIT 1",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        let role = is_member.ok_or_else(|| AppError::Forbidden("not_group_member".into()))?;
        let can_log = match event_type {
            "MSG_PINNED" => group_member_right(conn, &group_id, &actor_id, &role, "pinMessages")?,
            _ => role == "OWNER",
        };
        if !can_log {
            return Err(AppError::Forbidden("insufficient_group_rights".into()));
        }
        record_group_event(
            conn,
            &group_id,
            &actor_id,
            "MESSAGES",
            event_type,
            summary,
            now,
        )?;
        fetch_group_snapshot_conn(conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".into()))
    })?;
    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({ "status": "logged" })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GroupGreetingRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    #[serde(default)]
    pub text: String,
    #[serde(default)]
    pub photo_spec: String,
    #[serde(default)]
    pub greeting_id: Option<i64>,
    #[serde(default)]
    pub client_id: Option<String>,
}

pub async fn update_group_greeting(
    State(state): State<AppState>,
    Json(req): Json<GroupGreetingRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    let body = req.text.trim();
    let photo = req.photo_spec.trim();
    if group_id.is_empty() || body.chars().count() > 1500 || photo.len() > 120_000 {
        return Err(AppError::BadRequest("invalid_group_greeting".into()));
    }
    if !photo.is_empty() {
        use base64::Engine as _;
        let decoded = photo.strip_prefix("img|").and_then(|raw| {
            base64::engine::general_purpose::STANDARD.decode(raw).ok()
        });
        if !decoded.is_some_and(|bytes| bytes.starts_with(&[0xff, 0xd8, 0xff])) {
            return Err(AppError::BadRequest("invalid_group_greeting_photo".into()));
        }
    }
    if req.greeting_id.is_some_and(|id| id < 0)
        || req.client_id.as_deref().is_some_and(|id| id.len() != 32 || !id.bytes().all(|byte| byte.is_ascii_hexdigit()))
        || (req.greeting_id == Some(0) && (req.client_id.is_none() || (body.is_empty() && photo.is_empty())))
    {
        return Err(AppError::BadRequest("invalid_group_greeting".into()));
    }
    let actor = verify_group_actor(&state, &req.auth, "groups_greeting", &group_id)?;
    let snapshot = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;
        let current: Option<(String, i64)> = tx.query_row(
            "SELECT gm.role, g.greeting_id
             FROM groups g JOIN group_members gm ON gm.group_id = g.group_id
             WHERE g.group_id = ?1 AND gm.public_id = ?2",
            params![group_id, actor],
            |row| Ok((row.get(0)?, row.get(1)?)),
        ).optional()?;
        let Some((role, revision)) = current else {
            return Err(AppError::Forbidden("not_group_member".into()));
        };
        if role != "OWNER" && !administrator_has_right(&tx, &group_id, &actor, "editGreeting")? {
            return Err(AppError::Forbidden("insufficient_group_rights".into()));
        }
        let mut entries = load_group_greetings(&tx, &group_id, revision)?;
        let target_id = req.greeting_id.unwrap_or_else(|| {
            entries.first().and_then(|item| item["id"].as_i64()).unwrap_or(0)
        });
        let removing = body.is_empty() && photo.is_empty();
        let duplicate = target_id == 0 && req.client_id.as_deref().is_some_and(|id|
            entries.iter().any(|entry| entry["clientId"].as_str() == Some(id))
        );
        let target = entries.iter().position(|item| item["id"].as_i64() == Some(target_id));
        let changed = if let Some(index) = target {
            if removing {
                entries.remove(index);
                true
            } else if entries[index]["text"] != body || entries[index]["photoSpec"] != photo {
                entries[index]["text"] = json!(body);
                entries[index]["photoSpec"] = json!(photo);
                true
            } else {
                false
            }
        } else if removing || duplicate {
            false
        } else if target_id != 0 {
            return Err(AppError::NotFound("group_greeting_not_found".into()));
        } else {
            if entries.len() >= GROUP_GREETING_LIMIT {
                return Err(AppError::BadRequest("group_greeting_limit".into()));
            }
            entries.push(json!({"id": 0, "text": body, "photoSpec": photo, "clientId": req.client_id}));
            true
        };
        if changed {
            let now = now_unix();
            let id = if entries.is_empty() {
                0
            } else {
                tx.execute("INSERT INTO group_greetings(group_id, body, created_at) VALUES(?1,'',?2)",
                    params![group_id, now])?;
                let id = tx.last_insert_rowid();
                if let Some(entry) = entries.last_mut().filter(|entry| entry["id"].as_i64() == Some(0)) {
                    entry["id"] = json!(id);
                }
                tx.execute("UPDATE group_greetings SET entries_json = ?2 WHERE id = ?1",
                    params![id, json!(entries).to_string()])?;
                id
            };
            tx.execute("UPDATE groups SET greeting_id = ?2, updated_at = ?3 WHERE group_id = ?1",
                params![group_id, id, now])?;
            tx.execute(
                "DELETE FROM group_greetings WHERE group_id = ?1 AND id != ?2
                 AND NOT EXISTS (SELECT 1 FROM group_members gm WHERE gm.group_id = ?1 AND gm.join_greeting_id = group_greetings.id)",
                params![group_id, id],
            )?;
            record_group_event(&tx, &group_id, &actor, "GROUP_SETTINGS", "GROUP_INFO",
                if removing { "greeting_removed" } else { "greeting_updated" }, now)?;
        }
        let snapshot = fetch_group_snapshot_conn(&tx, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".into()))?;
        tx.commit()?;
        Ok(snapshot)
    })?;
    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({"group": group_snapshot_response(&state, &snapshot, &actor)?})))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ModerateGroupMessagesRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    pub message_ids: Vec<String>,
}

pub async fn moderate_group_messages(
    State(state): State<AppState>,
    Json(req): Json<ModerateGroupMessagesRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    if group_id.is_empty() || req.message_ids.is_empty() || req.message_ids.len() > 100
        || req.message_ids.iter().any(|id| id.is_empty() || id.len() > 128
            || !id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_'))
    {
        return Err(AppError::BadRequest("invalid_group_messages".into()));
    }
    let extra = format!("{group_id}:{}", req.message_ids.join(","));
    let actor = verify_group_actor(&state, &req.auth, "groups_moderate", &extra)?;
    let snapshot = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;
        let role: Option<String> = tx.query_row(
            "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2",
            params![group_id, actor],
            |row| row.get(0),
        ).optional()?;
        if role.as_deref() != Some("OWNER")
            && !administrator_has_right(&tx, &group_id, &actor, "moderateMessages")?
        {
            return Err(AppError::Forbidden("insufficient_group_rights".into()));
        }
        let device_id = normalize_hex_id(&req.auth.device_id);
        let can_delete: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM devices d JOIN groups g ON g.group_id = ?3
             WHERE d.public_id = ?1 AND d.device_id = ?2 AND d.revoked = 0
               AND (d.session_expires_at = 0 OR d.session_expires_at > ?4 OR d.role = 'master')
               AND (d.role = 'master' OR (d.can_delete_everyone = 1 AND g.delivery_devices != 'MASTER_ONLY')))",
            params![actor, device_id, group_id, now_unix()],
            |row| row.get(0),
        )?;
        if !can_delete {
            return Err(AppError::Forbidden("group_device_not_allowed".into()));
        }
        let now = now_unix();
        for id in &req.message_ids {
            let exists: bool = tx.query_row(
                "SELECT EXISTS(SELECT 1 FROM group_events WHERE group_id = ?1
                    AND event_type = 'MSG_MODERATED' AND summary = ?2)",
                params![group_id, id],
                |row| row.get(0),
            )?;
            if !exists {
                record_group_event(&tx, &group_id, &actor, "MESSAGES", "MSG_MODERATED", id, now)?;
            }
        }
        let snapshot = fetch_group_snapshot_conn(&tx, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".into()))?;
        tx.commit()?;
        Ok(snapshot)
    })?;
    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({ "group": group_snapshot_response(&state, &snapshot, &actor)? })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DecideJoinRequest {
    #[serde(flatten)]
    pub auth: GroupAuthFields,
    pub group_id: String,
    pub target_public_id: String,
    pub approve: bool,
    #[serde(default)]
    pub roster_transition: Option<identity::group_roster::Transition>,
}

fn validate_invite_usage(conn: &Connection, group_id: &str, code: &str, now: i64) -> Result<(), AppError> {
    let invite = conn.query_row(
        "SELECT revoked, expires_at, max_uses, uses FROM group_invites WHERE group_id = ?1 AND code = ?2",
        params![group_id, code],
        |row| Ok((row.get::<_, bool>(0)?, row.get::<_, i64>(1)?, row.get::<_, i64>(2)?, row.get::<_, i64>(3)?)),
    ).optional()?;
    let Some((revoked, expires_at, max_uses, uses)) = invite else {
        return Err(AppError::NotFound("invite_not_found".into()));
    };
    if revoked {
        return Err(AppError::Gone("invite_revoked".into()));
    }
    let expires_at = if expires_at > 10_000_000_000 { expires_at / 1000 } else { expires_at };
    if expires_at > 0 && now > expires_at {
        return Err(AppError::Gone("invite_expired".into()));
    }
    if max_uses > 0 && uses >= max_uses {
        return Err(AppError::Gone("invite_limit_reached".into()));
    }
    Ok(())
}

/// `POST /api/v1/groups/join-requests/decide`
pub async fn decide_join_request(
    State(state): State<AppState>,
    Json(req): Json<DecideJoinRequest>,
) -> Result<Json<Value>, AppError> {
    let group_id = normalize_hex_id(&req.group_id);
    let target_id = normalize_hex_id(req.target_public_id.trim().trim_start_matches("dm_"));
    if group_id.is_empty() || target_id.is_empty() {
        return Err(AppError::BadRequest("invalid_join_request".to_string()));
    }
    let extra = format!("{}:{}", group_id, target_id);
    let actor_id = verify_group_actor(&state, &req.auth, "groups_join_decide", &extra)?;
    let now = now_unix();

    let snapshot = state.db.with_conn(|connection| {
        let conn = connection.transaction()?;
        let role: Option<String> = conn
            .query_row(
                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2 LIMIT 1",
                params![group_id, actor_id],
                |r| r.get(0),
            )
            .optional()?;
        if role.as_deref() != Some("OWNER")
            && !administrator_has_right(&conn, &group_id, &actor_id, "addMembers")?
        {
            return Err(AppError::Forbidden("insufficient_group_rights".to_string()));
        }
        let req_invite_code: Option<String> = conn
            .query_row(
                "SELECT COALESCE(invite_code, '') FROM group_join_requests WHERE group_id = ?1 AND public_id = ?2 LIMIT 1",
                params![group_id, target_id],
                |r| r.get(0),
            )
            .optional()?;
        let Some(req_invite_code) = req_invite_code else {
            return Err(AppError::NotFound("join_request_not_found".into()));
        };
        if req.approve {
            ensure_not_banned(&conn, &group_id, &target_id)?;
        }
        if req.approve && !req_invite_code.is_empty() {
            validate_invite_usage(&conn, &group_id, &req_invite_code, now)?;
        }
        conn.execute(
            "DELETE FROM group_join_requests WHERE group_id = ?1 AND public_id = ?2",
            params![group_id, target_id],
        )?;
        if req.approve {
            check_explicit_group_capacity(&conn, &group_id, &target_id)?;
            let inserted = conn.execute(
                "INSERT OR IGNORE INTO group_members(group_id, public_id, role, joined_at)
                 VALUES(?1, ?2, 'MEMBER', ?3)",
                params![group_id, target_id, now],
            )?;
            if inserted > 0 && !req_invite_code.is_empty() {
                conn.execute(
                    "INSERT OR IGNORE INTO group_invite_uses(code, public_id, joined_at) VALUES(?1, ?2, ?3)",
                    params![req_invite_code, target_id, now],
                )?;
                conn.execute(
                    "UPDATE group_invites SET uses = uses + 1 WHERE code = ?1",
                    params![req_invite_code],
                )?;
            }
            if inserted > 0 {
                assign_join_greeting(&conn, &group_id, &target_id)?;
                let event = if req_invite_code.is_empty() { "MEMBER_JOINED_PUBLIC" } else { "MEMBER_JOINED_VIA_LINK" };
                record_group_event(&conn, &group_id, &target_id, "MEMBERS_ADMINS", event, &target_id, now)?;
                record_group_event(&conn, &group_id, &actor_id, "MEMBERS_ADMINS", "JOIN_REQUEST_APPROVED", &target_id, now)?;
                maybe_upgrade_encryption_mode(&conn, &group_id, now)?;
            }
        } else {
            record_group_event(&conn, &group_id, &actor_id, "MEMBERS_ADMINS", "JOIN_REQUEST_REJECTED", &target_id, now)?;
        }
        roster::finish_transition(&conn, &group_id, &actor_id, &req.auth.device_id, req.roster_transition.as_ref(), now)?;
        let snapshot = fetch_group_snapshot_conn(&conn, &group_id)?
            .ok_or_else(|| AppError::NotFound("group_not_found".to_string()))?;
        conn.commit()?;
        Ok(snapshot)
    })?;

    broadcast_group_update(&state, &group_id, &snapshot);
    Ok(Json(json!({ "status": "ok", "group": group_snapshot_response(&state, &snapshot, &actor_id)? })))
}

#[cfg(test)]
mod invite_policy_tests {
    use super::*;

    #[test]
    fn administrator_rights_follow_the_current_grants() {
        let db = Connection::open_in_memory().unwrap();
        db.execute_batch("CREATE TABLE group_members(group_id TEXT, public_id TEXT, role TEXT, admin_rights_json TEXT);
            INSERT INTO group_members VALUES('group', 'actor', 'ADMIN', '{}');").unwrap();
        assert!(!administrator_has_right(&db, "group", "actor", "addMembers").unwrap());
        db.execute("UPDATE group_members SET admin_rights_json = ?1",
            [r#"{"addMembers":true}"#]).unwrap();
        assert!(administrator_has_right(&db, "group", "actor", "addMembers").unwrap());
        assert!(!administrator_has_right(&db, "group", "actor", "changeGroupInfo").unwrap());
        db.execute("UPDATE group_members SET role = 'MEMBER'", []).unwrap();
        assert!(!administrator_has_right(&db, "group", "actor", "addMembers").unwrap());
    }

    #[test]
    fn delegation_preserves_rights_the_actor_cannot_change() {
        let grants = json!({"editGreeting": true});
        let previous = json!({"moderateMessages": true});
        assert!(validate_delegated_admin_rights(&grants, &json!({}), &previous).is_err());
        assert!(validate_delegated_admin_rights(&grants, &previous, &json!({})).is_err());
        assert!(validate_delegated_admin_rights(
            &grants, &previous, &json!({"moderateMessages": true, "editGreeting": true})
        ).is_ok());
    }

    #[test]
    fn delegated_removal_is_limited_to_ordinary_members() {
        assert!(check_member_removal_target(false, Some("MEMBER")).is_ok());
        assert!(check_member_removal_target(false, Some("ADMIN")).is_err());
        assert!(check_member_removal_target(false, Some("OWNER")).is_err());
        assert!(check_member_removal_target(false, None).is_err());
        assert!(check_member_removal_target(true, Some("ADMIN")).is_ok());
        assert!(check_member_removal_target(true, Some("OWNER")).is_err());
    }

    #[test]
    fn private_group_snapshot_requires_current_invite_permissions() {
        let snapshot = json!({
            "members": [
                {"publicId": "owner", "role": "OWNER"},
                {"publicId": "manager", "role": "ADMIN", "adminRightsJson": r#"{"addMembers":true}"#},
                {"publicId": "admin", "role": "ADMIN", "adminRightsJson": "{}"},
                {"publicId": "member", "role": "MEMBER", "adminRightsJson": r#"{"addMembers":true}"#}
            ],
            "invites": [
                {"code": "primary", "isPrimary": true, "createdBy": "owner"},
                {"code": "owned", "isPrimary": false, "createdBy": "owner"},
                {"code": "delegated", "isPrimary": false, "createdBy": "manager"}
            ],
            "pendingJoinRequests": [{"publicId": "candidate"}]
        });
        assert!(group_snapshot_for_viewer(&snapshot, "former_member").is_null());
        assert_eq!(group_snapshot_for_viewer(&snapshot, "owner")["invites"], snapshot["invites"]);
        let manager = group_snapshot_for_viewer(&snapshot, "manager");
        assert_eq!(manager["invites"], json!([snapshot["invites"][0], snapshot["invites"][2]]));
        assert_eq!(manager["pendingJoinRequests"], snapshot["pendingJoinRequests"]);
        for viewer in ["admin", "member"] {
            let view = group_snapshot_for_viewer(&snapshot, viewer);
            assert_eq!(view["invites"], json!([]));
            assert_eq!(view["pendingJoinRequests"], json!([]));
        }
    }

    #[test]
    fn direct_invites_respect_nobody_and_blocked() {
        let db = Connection::open_in_memory().unwrap();
        db.execute_batch("CREATE TABLE accounts(public_id TEXT, status TEXT, invite_policy TEXT);\
            CREATE TABLE peer_acl(owner_id TEXT, target_id TEXT, blocked INTEGER);\
            INSERT INTO accounts VALUES('target', 'active', 'EVERYBODY');").unwrap();
        assert!(direct_group_invite_allowed(&db, "actor", "target", false).unwrap());
        db.execute("UPDATE accounts SET invite_policy = 'NOBODY'", []).unwrap();
        assert!(!direct_group_invite_allowed(&db, "actor", "target", false).unwrap());
        db.execute("UPDATE accounts SET invite_policy = 'CONTACTS'", []).unwrap();
        assert!(!direct_group_invite_allowed(&db, "actor", "target", false).unwrap());
        assert!(direct_group_invite_allowed(&db, "actor", "target", true).unwrap());
        db.execute("UPDATE accounts SET invite_policy = 'EVERYBODY'", []).unwrap();
        db.execute("INSERT INTO peer_acl VALUES('target', 'actor', 1)", []).unwrap();
        assert!(!direct_group_invite_allowed(&db, "actor", "target", false).unwrap());
        assert!(!direct_group_invite_allowed(&db, "actor", "missing", true).unwrap());
    }
}
