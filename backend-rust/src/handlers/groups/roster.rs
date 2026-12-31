use axum::{extract::State, Json};
use base64::{engine::general_purpose::STANDARD, Engine};
use crypto::sign::HybridSignature;
use identity::group_roster::{
    self, Device, InviteClaim, InviteTransition, Member, PassportTransition, Roster, Transition,
    APPOINT, BAN, INVITE, REMOVE,
};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

use super::{
    administrator_has_right, broadcast_group_update, fetch_group_snapshot_conn, group_member_right,
    group_snapshot_response, verify_group_actor, GroupAuthFields,
};
use crate::{
    crypto_auth::{decode_master_vk, normalize_hex_id},
    db::now_unix,
    error::AppError,
    state::AppState,
};

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Proof {
    epoch: i32,
    ed: String,
    ml: String,
    sig_ed: String,
    sig_ml: String,
    ct: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConfirmRosterRequest {
    #[serde(flatten)]
    auth: GroupAuthFields,
    group_id: String,
    proof: Proof,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RosterHistoryRequest {
    #[serde(flatten)]
    auth: GroupAuthFields,
    group_id: String,
    after_epoch: i64,
}

pub async fn roster_history(
    State(state): State<AppState>,
    Json(req): Json<RosterHistoryRequest>,
) -> Result<Json<Value>, AppError> {
    let group = normalize_hex_id(&req.group_id);
    if !(0..i64::from(i32::MAX)).contains(&req.after_epoch) {
        return Err(AppError::BadRequest("invalid_roster_epoch".into()));
    }
    let actor = verify_group_actor(
        &state,
        &req.auth,
        "group_roster_history",
        &format!("{group}:{}", req.after_epoch),
    )?;
    let (records, has_more) = state.db.with_conn(|conn| {
        let member: bool = conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM group_members WHERE group_id = ?1 AND public_id = ?2)",
            params![group, actor], |row| row.get(0),
        )?;
        if !member { return Err(AppError::Forbidden("not_group_member".into())); }
        let mut stmt = conn.prepare(
            "SELECT proof_json FROM group_roster_checkpoints WHERE group_id = ?1 AND epoch > ?2 ORDER BY epoch LIMIT 9",
        )?;
        let rows = stmt.query_map(params![group, req.after_epoch], |row| row.get::<_, String>(0))?;
        let mut records = Vec::new();
        let mut bytes = 0usize;
        for row in rows {
            let raw = row?;
            if records.len() == 8 || (!records.is_empty() && bytes + raw.len() > 400 * 1024) {
                return Ok((records, true));
            }
            bytes += raw.len();
            records.push(serde_json::from_str::<Value>(&raw)
                .map_err(|_| AppError::Internal("invalid_stored_roster_checkpoint".into()))?);
        }
        Ok((records, false))
    })?;
    Ok(Json(json!({ "records": records, "hasMore": has_more })))
}

fn live_members(
    conn: &Connection,
    group: &str,
    policy: &str,
    now: i64,
) -> Result<Vec<Member>, AppError> {
    let mut members = conn.prepare(
        "SELECT m.public_id, m.role, COALESCE(a.passport_version, 0) FROM group_members m
         LEFT JOIN accounts a ON a.public_id = m.public_id WHERE m.group_id = ?1 ORDER BY m.public_id",
    )?;
    let mut devices = conn.prepare(
        "SELECT device_id, lower(device_pk_hex), role = 'master' FROM devices
         WHERE public_id = ?1 AND revoked = 0 AND (session_expires_at = 0 OR session_expires_at > ?2)
         AND (?3 = 'ALL' OR role = 'master') ORDER BY device_id",
    )?;
    let rows = members.query_map([group], |r| {
        Ok((
            r.get::<_, String>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, u64>(2)?,
        ))
    })?;
    let mut result = Vec::new();
    for row in rows {
        let (public_id, role, passport_version) = row?;
        let mut grants = 0;
        if role != "OWNER" && group_member_right(conn, group, &public_id, &role, "addMembers")? {
            grants |= INVITE;
        }
        if role == "ADMIN" {
            for (grant, right) in [
                (REMOVE, "removeMembers"),
                (BAN, "manageGroupBans"),
                (APPOINT, "appointGroupAdmins"),
            ] {
                if administrator_has_right(conn, group, &public_id, right)? {
                    grants |= grant;
                }
            }
        }
        let keys = devices
            .query_map(params![public_id, now, policy], |r| {
                Ok(Device {
                    device_id: r.get(0)?,
                    key: r.get(1)?,
                    master: r.get(2)?,
                })
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        result.push(Member {
            public_id,
            role,
            grants,
            passport_version,
            devices: keys,
        });
    }
    Ok(result)
}

fn same_live_members(verified: &[Member], live: &[Member]) -> bool {
    verified.len() == live.len()
        && verified.iter().zip(live).all(|(approved, current)| {
            approved.public_id == current.public_id
                && approved.role == current.role
                && approved.grants == current.grants
                && approved.devices == current.devices
                && approved.passport_version <= current.passport_version
        })
}

pub(super) fn current_checkpoint(
    conn: &Connection,
    group: &str,
    epoch: i64,
) -> Result<Option<Value>, AppError> {
    let value: Option<String> = conn
        .query_row(
            "SELECT proof_json FROM group_roster_checkpoints WHERE group_id = ?1 AND epoch = ?2",
            params![group, epoch],
            |r| r.get(0),
        )
        .optional()?;
    value
        .map(|proof| {
            serde_json::from_str(&proof)
                .map_err(|_| AppError::Internal("invalid_stored_roster_checkpoint".into()))
        })
        .transpose()
}

pub(super) fn requires_approved_join(conn: &Connection, group: &str) -> Result<bool, AppError> {
    Ok(conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM group_roster_checkpoints WHERE group_id = ?1)",
        [group],
        |row| row.get(0),
    )?)
}

pub(super) fn active_digest(conn: &Connection, group: &str) -> Result<Option<String>, AppError> {
    Ok(conn.query_row(
        "SELECT c.digest FROM group_roster_checkpoints c JOIN groups g
         ON g.group_id = c.group_id AND g.epoch = c.epoch WHERE c.group_id = ?1",
        [group], |row| row.get(0),
    ).optional()?)
}

pub(super) fn finish_invite_join(
    conn: &Connection,
    group: &str,
    actor: &str,
    code: &str,
    claim: InviteClaim,
    now: i64,
) -> Result<(), AppError> {
    if claim.grant.code != code {
        return Err(AppError::Forbidden("invalid_group_invite_proof".into()));
    }
    let anchor_matches: bool = conn.query_row(
        "SELECT EXISTS(SELECT 1 FROM group_roster_checkpoints
         WHERE group_id = ?1 AND epoch = ?2 AND digest = ?3 AND owner_id = ?4)",
        params![group, claim.grant.anchor_epoch, claim.grant.anchor_digest, claim.grant.owner_id],
        |row| row.get(0),
    )?;
    if !anchor_matches {
        return Err(AppError::Forbidden("invalid_group_invite_proof".into()));
    }
    let (previous, digest, policy): (String, String, String) = conn.query_row(
        "SELECT c.body_json, c.digest, g.delivery_devices FROM group_roster_checkpoints c
         JOIN groups g ON g.group_id = c.group_id
         WHERE c.group_id = ?1 ORDER BY c.epoch DESC LIMIT 1",
        [group], |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
    ).optional()?.ok_or_else(|| AppError::Conflict("group_roster_not_confirmed".into()))?;
    if digest != claim.previous_digest {
        return Err(AppError::Conflict("group_invite_roster_changed".into()));
    }
    let passport: String = conn.query_row(
        "SELECT passport_blob_b64 FROM accounts WHERE public_id = ?1",
        [actor], |row| row.get(0),
    )?;
    let members = live_members(conn, group, &policy, now)?;
    let grants = members.iter().find(|member| member.public_id == actor)
        .map(|member| member.grants).ok_or_else(|| AppError::Forbidden("not_group_member".into()))?;
    let proof = InviteTransition { claim, passport, grants };
    let (next, bytes) = group_roster::verify_invite_transition(previous.as_bytes(), &proof)
        .map_err(|_| AppError::Forbidden("invalid_group_invite_proof".into()))?;
    if !same_live_members(&next.members, &members) {
        return Err(AppError::Conflict("group_roster_changed".into()));
    }
    conn.execute("UPDATE groups SET epoch = ?2 WHERE group_id = ?1", params![group, next.epoch])?;
    store_checkpoint(conn, &next, &json!({
        "inviteTransition": proof,
        "body": STANDARD.encode(&bytes)
    }), &bytes)
}

fn store_checkpoint(
    conn: &Connection,
    roster: &Roster,
    proof: &Value,
    body: &[u8],
) -> Result<(), AppError> {
    let digest = hex::encode(Sha256::digest(body));
    let body_json = std::str::from_utf8(body)
        .map_err(|_| AppError::BadRequest("invalid_roster_checkpoint".into()))?;
    conn.execute(
        "INSERT INTO group_roster_checkpoints(group_id, epoch, owner_id, digest, proof_json, body_json) VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
        params![roster.group_id, roster.epoch, roster.owner_id, digest, proof.to_string(), body_json],
    )?;
    for member in &roster.members {
        for device in &member.devices {
            conn.execute(
                "INSERT INTO group_roster_devices(group_id, epoch, public_id, device_id, device_key) VALUES (?1, ?2, ?3, ?4, ?5)",
                params![roster.group_id, roster.epoch, member.public_id, device.device_id, device.key],
            )?;
        }
    }
    Ok(())
}

pub(super) fn finish_transition(
    conn: &Connection,
    group: &str,
    actor: &str,
    device_id: &str,
    proof: Option<&Transition>,
    now: i64,
) -> Result<(), AppError> {
    let head: Option<String> = conn.query_row(
        "SELECT body_json FROM group_roster_checkpoints WHERE group_id = ?1 ORDER BY epoch DESC LIMIT 1",
        [group], |row| row.get(0),
    ).optional()?;
    let Some(previous) = head else {
        return Ok(());
    };
    let old: Roster = serde_json::from_str(&previous)
        .map_err(|_| AppError::Conflict("group_roster_not_confirmed".into()))?;
    let (epoch, owner, mode, policy): (i32, String, String, String) = conn.query_row(
        "SELECT epoch, owner_id, encryption_mode, delivery_devices FROM groups WHERE group_id = ?1",
        [group],
        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
    )?;
    let members = live_members(conn, group, &policy, now)?;
    if epoch == old.epoch
        && owner == old.owner_id
        && mode == old.encryption_mode
        && policy == old.delivery_devices
        && same_live_members(&old.members, &members)
    {
        return Ok(());
    }
    let proof =
        proof.ok_or_else(|| AppError::Conflict("group_roster_transition_required".into()))?;
    if proof.actor_id != actor || proof.device_id != device_id {
        return Err(AppError::Forbidden("wrong_group_roster_signer".into()));
    }
    let (next, bytes) = group_roster::verify_transition(previous.as_bytes(), proof)
        .map_err(|_| AppError::Conflict("invalid_group_roster_transition".into()))?;
    if next.owner_id != owner
        || next.encryption_mode != mode
        || next.delivery_devices != policy
        || !same_live_members(&next.members, &members)
    {
        return Err(AppError::Conflict("group_roster_changed".into()));
    }
    conn.execute(
        "UPDATE groups SET epoch = ?2 WHERE group_id = ?1",
        params![group, next.epoch],
    )?;
    store_checkpoint(conn, &next, &json!({"transition": proof}), &bytes)
}

pub(crate) fn apply_passport_to_rosters(
    conn: &Connection,
    account: &str,
    passport: &identity::passport::Passport,
    now: i64,
) -> Result<Vec<String>, AppError> {
    let mut stmt = conn.prepare(
        "SELECT g.group_id, g.owner_id, g.encryption_mode, g.delivery_devices, g.epoch, c.digest, c.body_json
         FROM group_members m JOIN groups g ON g.group_id = m.group_id
         JOIN group_roster_checkpoints c ON c.group_id = g.group_id
         WHERE m.public_id = ?1 AND c.epoch = (SELECT max(h.epoch) FROM group_roster_checkpoints h WHERE h.group_id = g.group_id)",
    )?;
    let groups = stmt
        .query_map([account], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, String>(2)?,
                row.get::<_, String>(3)?,
                row.get::<_, i32>(4)?,
                row.get::<_, String>(5)?,
                row.get::<_, String>(6)?,
            ))
        })?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    let mut updated = Vec::new();
    if groups.is_empty() {
        return Ok(updated);
    }
    let encoded = STANDARD.encode(passport.to_bytes());
    for (group, owner, mode, policy, epoch, digest, previous) in groups {
        let proof = PassportTransition {
            previous_digest: digest,
            passport: encoded.clone(),
        };
        let Ok((next, bytes)) =
            group_roster::verify_passport_transition(previous.as_bytes(), &proof)
        else {
            continue;
        };
        if epoch < next.epoch
            || next.owner_id != owner
            || next.encryption_mode != mode
            || next.delivery_devices != policy
            || !same_live_members(&next.members, &live_members(conn, &group, &policy, now)?)
        {
            continue;
        }
        conn.execute(
            "UPDATE groups SET epoch = ?2 WHERE group_id = ?1",
            params![group, next.epoch],
        )?;
        store_checkpoint(
            conn,
            &next,
            &json!({"passportTransition": proof, "body": STANDARD.encode(&bytes)}),
            &bytes,
        )?;
        updated.push(group);
    }
    Ok(updated)
}

pub async fn confirm_roster(
    State(state): State<AppState>,
    Json(req): Json<ConfirmRosterRequest>,
) -> Result<Json<Value>, AppError> {
    let group = normalize_hex_id(&req.group_id);
    let owner = verify_group_actor(&state, &req.auth, "group_roster_confirm", &group)?;
    let device = normalize_hex_id(&req.auth.device_id);
    let proof = req.proof;
    let bad_proof = || AppError::BadRequest("invalid_roster_checkpoint".into());
    let master = decode_master_vk(&proof.ed, &proof.ml)?;
    let sig = HybridSignature {
        ed25519: hex::decode(&proof.sig_ed)
            .map_err(|_| bad_proof())?
            .try_into()
            .map_err(|_| bad_proof())?,
        mldsa: STANDARD.decode(&proof.sig_ml).map_err(|_| bad_proof())?,
    };
    let body = identity::group_roster::verify_checkpoint(
        &group,
        &owner,
        proof.epoch,
        &proof.ct,
        &master,
        &sig,
    )
    .map_err(|_| bad_proof())?;
    let roster: Roster = serde_json::from_slice(&body).map_err(|_| bad_proof())?;
    if roster.group_id != group
        || roster.owner_id != owner
        || roster.epoch != proof.epoch
        || !group_roster::valid_roster(&roster)
    {
        return Err(bad_proof());
    }
    let digest = hex::encode(Sha256::digest(&body));
    let now = now_unix();
    let proof_json = json!({ "ownerId": owner, "proof": proof });
    let snapshot = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;
        let valid_device: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM devices WHERE public_id = ?1 AND device_id = ?2 AND role = 'master'
             AND revoked = 0 AND (session_expires_at = 0 OR session_expires_at > ?3))",
            params![owner, device, now], |r| r.get(0),
        )?;
        let current: Option<(i64, String, String)> = tx.query_row(
            "SELECT epoch, encryption_mode, delivery_devices FROM groups WHERE group_id = ?1 AND owner_id = ?2",
            params![group, owner], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        ).optional()?;
        let Some((epoch, mode, policy)) = current.filter(|_| valid_device) else {
            return Err(AppError::Forbidden("group_owner_master_required".into()));
        };
        let head: Option<(i64, String, String, String)> = tx.query_row(
            "SELECT epoch, digest, owner_id, body_json FROM group_roster_checkpoints WHERE group_id = ?1 ORDER BY epoch DESC LIMIT 1",
            [&group], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
        ).optional()?;
        if head.as_ref().is_some_and(|(head_epoch, hash, _, _)| *head_epoch == epoch && *hash == digest) {
            return fetch_group_snapshot_conn(&tx, &group)?.ok_or_else(|| AppError::NotFound("group_not_found".into()));
        }
        let prior_code_epoch = head.as_ref()
            .map(|(_, _, _, body)| serde_json::from_str::<Roster>(body).map(|roster| roster.code_epoch))
            .transpose().map_err(|_| AppError::Internal("invalid_stored_roster_checkpoint".into()))?
            .unwrap_or_default();
        let next_epoch = if head.as_ref().is_some_and(|(head_epoch, _, _, _)| *head_epoch < epoch) {
            Some(epoch)
        } else {
            epoch.checked_add(1)
        };
        if head.as_ref().is_some_and(|(_, _, pinned, _)| pinned != &owner)
            || (roster.code_epoch != 0 && roster.code_epoch != prior_code_epoch && roster.code_epoch != roster.epoch)
            || head.as_ref().map_or("", |(_, digest, _, _)| digest.as_str()) != roster.previous_digest
            || next_epoch != Some(i64::from(roster.epoch))
            || mode != roster.encryption_mode
            || !matches!(roster.delivery_devices.as_str(), "MASTER_ONLY" | "ALL")
            || (policy != "LEGACY" && policy != roster.delivery_devices)
            || live_members(&tx, &group, &roster.delivery_devices, now)? != roster.members
        {
            return Err(AppError::Conflict("group_roster_changed".into()));
        }
        tx.execute(
            "UPDATE groups SET epoch = ?2, delivery_devices = ?3, updated_at = ?4 WHERE group_id = ?1",
            params![group, roster.epoch, roster.delivery_devices, now],
        )?;
        store_checkpoint(&tx, &roster, &proof_json, &body)?;
        let snapshot = fetch_group_snapshot_conn(&tx, &group)?.ok_or_else(|| AppError::NotFound("group_not_found".into()))?;
        tx.commit()?;
        Ok(snapshot)
    })?;
    broadcast_group_update(&state, &group, &snapshot);
    Ok(Json(
        json!({ "group": group_snapshot_response(&state, &snapshot, &owner)? }),
    ))
}
