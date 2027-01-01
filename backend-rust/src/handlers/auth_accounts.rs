use std::collections::HashSet;

use axum::{
    extract::{Path, Query, State},
    Json,
};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use identity::passport::Passport;
use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::crypto_auth::{
    decode_master_vk, hash_lite_token, normalize_hex_id, random_hex, resolve_signature_fields,
    validate_and_normalize_handle, validate_ed25519_pk_hex, verify_device_ed25519_action,
    verify_hybrid_auth_signature, verify_lite_token, SignatureDto,
};
use crate::db::{now_unix, Db};
use crate::error::AppError;
use crate::state::AppState;

const PROTOCOL_VERSION: u32 = 2;
const CHALLENGE_TTL_SECS: i64 = 120;
const LITE_MAX_FAILED_ATTEMPTS: i64 = 5;
const LITE_LOCKOUT_SECS: i64 = 300;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChallengeQuery {
    pub public_id: String,
    pub action: String,
}

#[derive(Deserialize)]
pub struct HandleCheckQuery {
    pub handle: String,
}

#[derive(Deserialize)]
pub struct SearchQuery {
    pub q: String,
}

#[derive(Deserialize)]
pub struct ResolveKeyQuery {
    pub key: String,
}

#[derive(Deserialize, Default)]
pub struct AvatarViewerQuery {
    #[serde(default)]
    pub viewer: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RegisterAccountRequest {
    pub public_id: String,
    pub passport_blob_base64: String,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
    pub handle: Option<String>,
    #[serde(default)]
    pub display_name: Option<String>,
    #[serde(default)]
    pub lite_auth_token_hex: Option<String>,
    pub device_id_hex: Option<String>,
    pub device_name: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RecoverLiteRequest {
    pub public_id: Option<String>,
    pub handle: Option<String>,
    pub lite_auth_token_hex: String,
    pub new_device_id_hex: String,
    pub new_device_pk_hex: String,
    pub new_device_name: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdatePassportRequest {
    pub public_id: String,
    #[serde(alias = "blobBase64")]
    pub passport_blob_base64: String,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BurnAccountRequest {
    pub public_id: String,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadPrekeysRequest {
    pub expires_at: i64,
    pub prekey_signature: SignatureDto,
    pub public_id: String,
    pub x25519_hex: String,
    pub mlkem_base64: String,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RegisterPushTokenRequest {
    pub public_id: String,
    pub device_id: String,
    pub platform: String,
    pub token: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchResultItem {
    pub public_id: String,
    pub handle: Option<String>,
    pub display_name: String,
    pub master_ed25519_hex: String,
    pub passport_blob_base64: String,
    pub avatar_spec: String,
    pub avatar_updated_at: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SetAvatarRequest {
    pub public_id: String,
    pub device_id_hex: Option<String>,
    pub avatar_spec: String,
    pub avatars_json: Option<String>,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SetAppearanceRequest {
    pub public_id: String,
    pub device_id_hex: Option<String>,
    pub profile_appearance_json: String,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

/// `GET /health`
pub async fn health() -> Json<Value> {
    Json(json!({
        "status": "ok",
        "service": "anongram-relay",
        "protocol": PROTOCOL_VERSION,
        "timestamp": now_unix()
    }))
}

/// `GET /api/v1/auth/challenge?publicId=...&action=...`
pub async fn get_auth_challenge(
    State(state): State<AppState>,
    Query(query): Query<ChallengeQuery>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&query.public_id);
    let action = query.action.trim();
    if public_id.is_empty() || public_id.len() > 128 {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }
    if action.is_empty()
        || action.len() > 64
        || !action
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
    {
        return Err(AppError::BadRequest("invalid_action".to_string()));
    }

    let nonce = random_hex(32);
    let expires_at = now_unix() + CHALLENGE_TTL_SECS;

    state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO auth_challenges(nonce, public_id, action, expires_at)
             VALUES(?1, ?2, ?3, ?4)",
            params![nonce, public_id, action, expires_at],
        )?;
        Ok(())
    })?;

    Ok(Json(json!({
        "nonce": nonce,
        "expiresAt": expires_at
    })))
}

/// `GET /api/v1/handle/check?handle=...`
pub async fn check_handle(
    State(state): State<AppState>,
    Query(query): Query<HandleCheckQuery>,
) -> Result<Json<Value>, AppError> {
    match validate_and_normalize_handle(&query.handle) {
        Err(reason) => Ok(Json(json!({
            "valid": false,
            "available": false,
            "normalized": "",
            "reason": reason
        }))),
        Ok(norm_handle) => {
            let taken = state.db.with_conn(|conn| {
                let exists: Option<i64> = conn
                    .query_row(
                        "SELECT 1 FROM handles WHERE handle_norm = ?1",
                        params![norm_handle.norm],
                        |r| r.get(0),
                    )
                    .optional()?;
                Ok(exists.is_some())
            })?;

            Ok(Json(json!({
                "valid": true,
                "available": !taken,
                "normalized": norm_handle.norm,
                "reason": if taken { "already_taken" } else { "ok" }
            })))
        }
    }
}

/// `GET /api/v1/search?q=...`
pub async fn search_directory(
    State(state): State<AppState>,
    Query(query): Query<SearchQuery>,
) -> Result<Json<Value>, AppError> {
    let raw = query.q.trim();
    if raw.chars().count() < 2 {
        return Ok(Json(json!({ "results": [] })));
    }

    let handle_query = raw.strip_prefix('@').unwrap_or(raw).to_lowercase();
    let hex_query = raw.to_ascii_lowercase();
    let is_hex_prefix = hex_query.len() >= 6 && hex_query.chars().all(|c| c.is_ascii_hexdigit());

    let results = state.db.with_conn(|conn| {
        let mut items = Vec::new();
        let mut seen = HashSet::new();

        // 1. Exact handle match first
        if let Some(item) = conn
            .query_row(
                "SELECT a.public_id, h.handle_display, a.display_name, a.master_ed25519_hex, a.passport_blob_b64,
                        CASE WHEN a.hide_avatar != 0 THEN '' ELSE a.avatar_spec END, a.avatar_updated_at
                 FROM accounts a
                 JOIN handles h ON h.public_id = a.public_id
                 WHERE a.status = 'active' AND h.handle_norm = ?1",
                params![handle_query],
                |r| {
                    Ok(SearchResultItem {
                        public_id: r.get(0)?,
                        handle: r.get(1)?,
                        display_name: r.get(2)?,
                        master_ed25519_hex: r.get(3)?,
                        passport_blob_base64: r.get(4)?,
                        avatar_spec: r.get(5)?,
                        avatar_updated_at: r.get(6)?,
                    })
                },
            )
            .optional()?
        {
            if seen.insert(item.public_id.clone()) {
                items.push(item);
            }
        }

        // 2. Handle prefix match
        let handle_like = format!("{}%", escape_like(&handle_query));
        let mut stmt = conn.prepare(
            "SELECT a.public_id, h.handle_display, a.display_name, a.master_ed25519_hex, a.passport_blob_b64,
                    CASE WHEN a.hide_avatar != 0 THEN '' ELSE a.avatar_spec END, a.avatar_updated_at
             FROM handles h
             JOIN accounts a ON a.public_id = h.public_id
             WHERE a.status = 'active' AND h.handle_norm LIKE ?1 ESCAPE '\\'
             ORDER BY h.handle_norm ASC
             LIMIT 20",
        )?;
        let rows = stmt.query_map(params![handle_like], |r| {
            Ok(SearchResultItem {
                public_id: r.get(0)?,
                handle: r.get(1)?,
                display_name: r.get(2)?,
                master_ed25519_hex: r.get(3)?,
                passport_blob_base64: r.get(4)?,
                avatar_spec: r.get(5)?,
                avatar_updated_at: r.get(6)?,
            })
        })?;
        for row in rows {
            let item = row?;
            if seen.insert(item.public_id.clone()) {
                items.push(item);
                if items.len() >= 20 {
                    return Ok(items);
                }
            }
        }
        drop(stmt);

        // 3. Public ID or Master Ed25519 hex exact/prefix match (>= 6 hex chars)
        if is_hex_prefix {
            let hex_like = format!("{}%", escape_like(&hex_query));
            let mut stmt = conn.prepare(
                "SELECT a.public_id, h.handle_display, a.display_name, a.master_ed25519_hex, a.passport_blob_b64,
                        CASE WHEN a.hide_avatar != 0 THEN '' ELSE a.avatar_spec END, a.avatar_updated_at
                 FROM accounts a
                 LEFT JOIN handles h ON h.public_id = a.public_id
                 WHERE a.status = 'active'
                   AND (a.public_id LIKE ?1 ESCAPE '\\' OR a.master_ed25519_hex LIKE ?1 ESCAPE '\\')
                 LIMIT 20",
            )?;
            let rows = stmt.query_map(params![hex_like], |r| {
                Ok(SearchResultItem {
                    public_id: r.get(0)?,
                    handle: r.get(1)?,
                    display_name: r.get(2)?,
                    master_ed25519_hex: r.get(3)?,
                    passport_blob_base64: r.get(4)?,
                    avatar_spec: r.get(5)?,
                    avatar_updated_at: r.get(6)?,
                })
            })?;
            for row in rows {
                let item = row?;
                if seen.insert(item.public_id.clone()) {
                    items.push(item);
                    if items.len() >= 20 {
                        break;
                    }
                }
            }
        }

        Ok(items)
    })?;

    Ok(Json(json!({ "results": results })))
}

fn escape_like(s: &str) -> String {
    s.replace('\\', "\\\\")
        .replace('%', "\\%")
        .replace('_', "\\_")
}

/// `GET /api/v1/account/resolve-key?key=...`
pub async fn resolve_key(
    State(state): State<AppState>,
    Query(query): Query<ResolveKeyQuery>,
) -> Result<Json<Value>, AppError> {
    let key = normalize_hex_id(&query.key);
    if key.is_empty() {
        return Err(AppError::BadRequest("missing_key".to_string()));
    }

    let found = state.db.with_conn(|conn| {
        let row: Option<(String, String, String, String, Option<String>)> = conn
            .query_row(
                "SELECT a.public_id, a.master_ed25519_hex, a.status, a.display_name, h.handle_display
                 FROM accounts a
                 LEFT JOIN handles h ON h.public_id = a.public_id
                 WHERE a.public_id = ?1 OR a.master_ed25519_hex = ?1
                 LIMIT 1",
                params![key],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
            )
            .optional()?;
        Ok(row)
    })?;

    match found {
        None => Err(AppError::NotFound("account_not_found".to_string())),
        Some((_, _, status, _, _)) if status == "burned" => {
            Err(AppError::Gone("account_burned".to_string()))
        }
        Some((public_id, master_vk_hex, _, display_name, handle)) => Ok(Json(json!({
            "publicId": public_id,
            "masterVkHex": master_vk_hex,
            "displayName": display_name,
            "handle": handle,
            "exists": true
        }))),
    }
}

/// `POST /api/v1/account/register`
pub async fn register_account(
    State(state): State<AppState>,
    Json(req): Json<RegisterAccountRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("missing_public_id".to_string()));
    }

    let (ed_hex, ml_b64) =
        resolve_signature_fields(&req.signature, &req.ed25519_hex, &req.mldsa_base64)?;

    let passport_bytes = BASE64
        .decode(req.passport_blob_base64.trim())
        .map_err(|_| AppError::BadRequest("invalid_passport_base64".to_string()))?;
    let passport = Passport::from_bytes(&passport_bytes)
        .map_err(|_| AppError::BadRequest("invalid_passport_blob".to_string()))?;

    if passport.public_id() != public_id {
        return Err(AppError::BadRequest("public_id_mismatch".to_string()));
    }

    let normalized_handle = match req.handle.as_deref() {
        Some(raw) if !raw.is_empty() => {
            let norm = validate_and_normalize_handle(raw).map_err(AppError::BadRequest)?;
            Some(norm)
        }
        _ => None,
    };

    // Reject burned accounts upfront before consuming challenge
    let existing_status = state.db.with_conn(|conn| {
        let st: Option<String> = conn
            .query_row(
                "SELECT status FROM accounts WHERE public_id = ?1",
                params![public_id],
                |r| r.get(0),
            )
            .optional()?;
        Ok(st)
    })?;
    if existing_status.as_deref() == Some("burned") {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let handle_norm_or_empty = normalized_handle
        .as_ref()
        .map(|h| h.norm.as_str())
        .unwrap_or("");
    let extra = format!("{handle_norm_or_empty}|{}", passport.version());

    let now = now_unix();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "register", now)?;

    verify_hybrid_auth_signature(
        &passport.body().master,
        "register",
        &public_id,
        req.nonce.trim(),
        &extra,
        ed_hex,
        ml_b64,
    )?;

    let lite_token = req
        .lite_auth_token_hex
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    let lite_verifier = match lite_token {
        Some(token) => tokio::task::spawn_blocking(move || hash_lite_token(&token))
            .await
            .map_err(|e| AppError::internal(format!("join_hash: {e}")))??,
        None => String::new(),
    };

    let master_ed_hex = hex::encode(passport.body().master.ed25519);
    let master_ml_b64 = BASE64.encode(&passport.body().master.mldsa);
    let passport_version = passport.version() as i64;
    let requested_device_id = req.device_id_hex.as_deref().map(normalize_hex_id);
    let device_name = req
        .device_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Primary Device")
        .to_string();

    state.db.with_conn(|conn| {
        let tx = conn.transaction()?;

        let existing: Option<String> = tx
            .query_row(
                "SELECT status FROM accounts WHERE public_id = ?1",
                params![public_id],
                |r| r.get(0),
            )
            .optional()?;
        match existing.as_deref() {
            Some("burned") => return Err(AppError::Gone("account_burned".to_string())),
            Some(_) => return Err(AppError::Conflict("account_already_exists".to_string())),
            None => {}
        }

        if let Some(ref h) = normalized_handle {
            let taken: Option<String> = tx
                .query_row(
                    "SELECT public_id FROM handles WHERE handle_norm = ?1",
                    params![h.norm],
                    |r| r.get(0),
                )
                .optional()?;
            if taken.is_some() {
                return Err(AppError::Conflict("handle_taken".to_string()));
            }
        }

        let initial_display_name: String = req
            .display_name
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(|s| s.chars().take(64).collect::<String>())
            .or_else(|| {
                normalized_handle
                    .as_ref()
                    .map(|h| h.display.trim_start_matches('@').to_string())
            })
            .unwrap_or_default();

        tx.execute(
            "INSERT INTO accounts(
                public_id, master_ed25519_hex, master_mldsa_b64,
                passport_version, passport_blob_b64, lite_recovery_verifier,
                lite_failed_attempts, lite_locked_until, status, display_name, last_active_at, created_at, updated_at, burned_at
             ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, 0, 0, 'active', ?7, ?8, ?8, ?8, NULL)",
            params![
                public_id,
                master_ed_hex,
                master_ml_b64,
                passport_version,
                req.passport_blob_base64.trim(),
                lite_verifier,
                initial_display_name,
                now
            ],
        )?;

        if let Some(ref h) = normalized_handle {
            tx.execute(
                "INSERT INTO handles(handle_norm, handle_display, public_id, updated_at)
                 VALUES(?1, ?2, ?3, ?4)",
                params![h.norm, h.display, public_id, now],
            )?;
        }

        let devices = &passport.body().devices;
        if devices.is_empty() {
            let dev_id = requested_device_id
                .clone()
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| public_id[..32.min(public_id.len())].to_string());
            tx.execute(
                "INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, revoked, added_at, last_seen_at)
                 VALUES(?1, ?2, ?3, ?4, 'master', 0, ?5, ?5)",
                params![public_id, dev_id, master_ed_hex, device_name, now],
            )?;
        } else {
            let mut master_assigned = false;
            for (idx, d) in devices.iter().enumerate() {
                let did = hex::encode(d.device_id);
                let dpk = hex::encode(d.key.ed25519);
                let is_master = match requested_device_id.as_deref() {
                    Some(req_id) if !req_id.is_empty() => did == req_id,
                    _ => idx == 0,
                };
                if is_master {
                    master_assigned = true;
                }
                let role = if is_master { "master" } else { "linked" };
                let name = if is_master {
                    device_name.as_str()
                } else {
                    "Linked Device"
                };
                tx.execute(
                    "INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, revoked, added_at, last_seen_at)
                     VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                    params![
                        public_id,
                        did,
                        dpk,
                        name,
                        role,
                        d.revoked as i64,
                        d.added_at as i64,
                        now
                    ],
                )?;
            }
            if !master_assigned {
                if let Some(req_id) = requested_device_id.filter(|s| !s.is_empty()) {
                    tx.execute(
                        "INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, revoked, added_at, last_seen_at)
                         VALUES(?1, ?2, ?3, ?4, 'master', 0, ?5, ?5)",
                        params![public_id, req_id, master_ed_hex, device_name, now],
                    )?;
                }
            }
        }

        tx.commit()?;
        Ok(())
    })?;

    Ok(Json(json!({
        "status": "registered",
        "publicId": public_id,
        "handle": normalized_handle.map(|h| h.display),
        "passportVersion": passport_version
    })))
}

/// `POST /api/v1/account/recover-lite`
pub async fn recover_lite(
    State(state): State<AppState>,
    Json(req): Json<RecoverLiteRequest>,
) -> Result<Json<Value>, AppError> {
    let new_device_id = normalize_hex_id(&req.new_device_id_hex);
    if new_device_id.is_empty() || !new_device_id.chars().all(|c| c.is_ascii_hexdigit()) {
        return Err(AppError::BadRequest(
            "invalid_new_device_id_hex".to_string(),
        ));
    }
    let new_device_pk = validate_ed25519_pk_hex(&req.new_device_pk_hex)?;
    let new_device_name = req
        .new_device_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Lite Recovered Device")
        .to_string();

    let now = now_unix();

    // Resolve account by publicId or handle
    let target_public_id = match (
        req.public_id
            .as_deref()
            .map(normalize_hex_id)
            .filter(|s| !s.is_empty()),
        req.handle
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty()),
    ) {
        (Some(pid), _) => pid,
        (None, Some(raw_handle)) => {
            let norm = validate_and_normalize_handle(raw_handle).map_err(AppError::BadRequest)?;
            state.db.with_conn(|conn| {
                let pid: Option<String> = conn
                    .query_row(
                        "SELECT public_id FROM handles WHERE handle_norm = ?1",
                        params![norm.norm],
                        |r| r.get(0),
                    )
                    .optional()?;
                pid.ok_or_else(|| AppError::NotFound("account_not_found".to_string()))
            })?
        }
        (None, None) => {
            return Err(AppError::BadRequest(
                "missing_public_id_or_handle".to_string(),
            ))
        }
    };

    struct AccountRow {
        status: String,
        verifier: String,
        failed_attempts: i64,
        locked_until: i64,
        passport_version: i64,
        passport_blob_b64: String,
    }

    let acc = state.db.with_conn(|conn| {
        let row: Option<AccountRow> = conn
            .query_row(
                "SELECT status, lite_recovery_verifier, lite_failed_attempts, lite_locked_until,
                        passport_version, passport_blob_b64
                 FROM accounts WHERE public_id = ?1",
                params![target_public_id],
                |r| {
                    Ok(AccountRow {
                        status: r.get(0)?,
                        verifier: r.get(1)?,
                        failed_attempts: r.get(2)?,
                        locked_until: r.get(3)?,
                        passport_version: r.get(4)?,
                        passport_blob_b64: r.get(5)?,
                    })
                },
            )
            .optional()?;
        row.ok_or_else(|| AppError::NotFound("account_not_found".to_string()))
    })?;

    if acc.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    if acc.verifier.trim().is_empty() {
        return Err(AppError::BadRequest(
            "lite_recovery_not_configured".to_string(),
        ));
    }

    if req.lite_auth_token_hex.trim().is_empty() {
        return Err(AppError::BadRequest("missing_lite_auth_token".to_string()));
    }

    if acc.locked_until > now {
        return Err(AppError::TooManyRequests {
            message: "lite_recovery_locked".to_string(),
            locked_until: acc.locked_until,
            retry_after_seconds: acc.locked_until - now,
        });
    }

    let token = req.lite_auth_token_hex.trim().to_string();
    let stored_verifier = acc.verifier.clone();
    let valid = tokio::task::spawn_blocking(move || verify_lite_token(&token, &stored_verifier))
        .await
        .map_err(|e| AppError::internal(format!("join_verify: {e}")))??;

    if !valid {
        let base_attempts = if acc.locked_until > 0 && acc.locked_until <= now {
            0
        } else {
            acc.failed_attempts
        };
        let new_attempts = base_attempts + 1;
        let new_locked_until = if new_attempts >= LITE_MAX_FAILED_ATTEMPTS {
            now + LITE_LOCKOUT_SECS
        } else {
            0
        };

        state.db.with_conn(|conn| {
            conn.execute(
                "UPDATE accounts
                 SET lite_failed_attempts = ?1, lite_locked_until = ?2, updated_at = ?3
                 WHERE public_id = ?4",
                params![new_attempts, new_locked_until, now, target_public_id],
            )?;
            Ok(())
        })?;

        return Err(AppError::Unauthorized(
            "invalid_lite_auth_token".to_string(),
        ));
    }

    let handle_display: Option<String> = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;

        tx.execute(
            "UPDATE accounts
             SET lite_failed_attempts = 0, lite_locked_until = 0, updated_at = ?1
             WHERE public_id = ?2",
            params![now, target_public_id],
        )?;

        let existing_revoked: Option<i64> = tx
            .query_row(
                "SELECT revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![target_public_id, new_device_id],
                |r| r.get(0),
            )
            .optional()?;
        if existing_revoked == Some(1) {
            return Err(AppError::Forbidden("device_revoked".to_string()));
        }

        tx.execute(
            "INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, revoked, added_at, last_seen_at)
             VALUES(?1, ?2, ?3, ?4, 'linked', 0, ?5, ?5)
             ON CONFLICT(public_id, device_id) DO UPDATE SET
                device_pk_hex = excluded.device_pk_hex,
                device_name = excluded.device_name,
                last_seen_at = excluded.last_seen_at",
            params![
                target_public_id,
                new_device_id,
                new_device_pk,
                new_device_name,
                now
            ],
        )?;

        let handle_opt: Option<String> = tx
            .query_row(
                "SELECT handle_display FROM handles WHERE public_id = ?1",
                params![target_public_id],
                |r| r.get(0),
            )
            .optional()?;

        tx.commit()?;
        Ok(handle_opt)
    })?;

    Ok(Json(json!({
        "status": "recovered_lite",
        "publicId": target_public_id,
        "handle": handle_display,
        "passportVersion": acc.passport_version,
        "passportBlobBase64": acc.passport_blob_b64,
        "deviceIdHex": new_device_id,
        "role": "linked",
        "emptyAccount": true
    })))
}

/// `GET /api/v1/passport/:publicId`
pub async fn get_passport(
    State(state): State<AppState>,
    Path(raw_public_id): Path<String>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&raw_public_id);
    let row = state.db.with_conn(|conn| {
        let res: Option<(i64, String, String, i64, Option<String>, i64, String, i64)> = conn
            .query_row(
                "SELECT a.passport_version, a.passport_blob_b64, a.status, a.updated_at, h.handle_display,
                        a.session_auto_terminate_secs, a.avatar_spec, a.avatar_updated_at
                 FROM accounts a
                 LEFT JOIN handles h ON h.public_id = a.public_id
                 WHERE a.public_id = ?1",
                params![public_id],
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
                    ))
                },
            )
            .optional()?;
        Ok(res)
    })?;

    match row {
        None => Err(AppError::NotFound("passport_not_found".to_string())),
        Some((_, _, status, _, _, _, _, _)) if status == "burned" => {
            Err(AppError::Gone("account_burned".to_string()))
        }
        Some((
            version,
            blob_b64,
            _,
            updated_at,
            handle,
            session_ttl_secs,
            avatar_spec,
            avatar_updated_at,
        )) => Ok(Json(json!({
            "publicId": public_id,
            "version": version,
            "blobBase64": blob_b64,
            "passportBlobBase64": blob_b64,
            "handle": handle,
            "updatedAt": updated_at,
            "sessionAutoTerminateSecs": session_ttl_secs,
            "avatarSpec": avatar_spec,
            "avatarUpdatedAt": avatar_updated_at
        }))),
    }
}

/// `POST /api/v1/passport`
pub async fn update_passport(
    State(state): State<AppState>,
    Json(req): Json<UpdatePassportRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let (ed_hex, ml_b64) =
        resolve_signature_fields(&req.signature, &req.ed25519_hex, &req.mldsa_base64)?;

    let passport_bytes = BASE64
        .decode(req.passport_blob_base64.trim())
        .map_err(|_| AppError::BadRequest("invalid_passport_base64".to_string()))?;
    let passport = Passport::from_bytes(&passport_bytes)
        .map_err(|_| AppError::BadRequest("invalid_passport_blob".to_string()))?;

    if passport.public_id() != public_id {
        return Err(AppError::BadRequest("public_id_mismatch".to_string()));
    }

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?;
    let meta = meta.ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;

    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let new_version = passport.version() as i64;
    if new_version <= meta.passport_version {
        return Err(AppError::Conflict(
            "version_rollback_or_downgrade_rejected".to_string(),
        ));
    }

    let stored_master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    if passport.body().master != stored_master_vk {
        return Err(AppError::Unauthorized("master_key_mismatch".to_string()));
    }

    let now = now_unix();
    let extra = new_version.to_string();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "update_passport", now)?;

    verify_hybrid_auth_signature(
        &stored_master_vk,
        "update_passport",
        &public_id,
        req.nonce.trim(),
        &extra,
        ed_hex,
        ml_b64,
    )?;

    let (newly_revoked, roster_changes) = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;
        tx.execute(
            "UPDATE accounts
             SET passport_version = ?1, passport_blob_b64 = ?2, updated_at = ?3
             WHERE public_id = ?4",
            params![new_version, req.passport_blob_base64.trim(), now, public_id],
        )?;

        let revoked_ids = sync_passport_devices_tx(&tx, &public_id, &passport, now)?;
        let groups = crate::handlers::groups::apply_passport_to_rosters(&tx, &public_id, &passport, now)?;
        tx.commit()?;
        Ok((revoked_ids, groups))
    })?;

    for revoked_did in newly_revoked {
        let notice = json!({
            "type": "device_revoked",
            "deviceId": revoked_did
        })
        .to_string();
        state
            .ws_hub
            .disconnect_device(&public_id, &revoked_did, Some(&notice));
    }
    crate::handlers::groups::broadcast_roster_changes(&state, &roster_changes);

    Ok(Json(json!({
        "status": "saved",
        "publicId": public_id,
        "version": new_version
    })))
}

/// Synchronizes `devices` table rows from a verified `Passport` inside an open transaction.
/// Returns device IDs that are marked `revoked == true`.
pub fn sync_passport_devices_tx(
    tx: &rusqlite::Transaction<'_>,
    public_id: &str,
    passport: &Passport,
    now: i64,
) -> Result<Vec<String>, AppError> {
    let mut revoked_ids = Vec::new();
    for d in &passport.body().devices {
        let did = hex::encode(d.device_id);
        let dpk = hex::encode(d.key.ed25519);
        let revoked_flag = if d.revoked { 1i64 } else { 0i64 };
        if d.revoked {
            revoked_ids.push(did.clone());
            tx.execute(
                "DELETE FROM offline_envelopes WHERE recipient_id = ?1 AND target_device_id = ?2",
                params![public_id, did],
            )?;
        }
        let effective_added = if (d.added_at as i64) > 0 {
            d.added_at as i64
        } else {
            now
        };
        let effective_revoked_at = if d.revoked { now } else { 0i64 };
        tx.execute(
            "INSERT INTO devices(
                public_id, device_id, device_pk_hex, device_name, role, revoked,
                added_at, last_seen_at, can_manage_devices, can_manage_explicit, revoked_at
             )
             VALUES(?1, ?2, ?3, 'Linked Device', 'linked', ?4, ?5, ?6, 0, 0, ?7)
             ON CONFLICT(public_id, device_id) DO UPDATE SET
                device_pk_hex = excluded.device_pk_hex,
                added_at = CASE WHEN devices.added_at > 0 THEN devices.added_at ELSE excluded.added_at END,
                revoked = CASE WHEN devices.revoked = 1 THEN 1 ELSE excluded.revoked END,
                revoked_at = CASE
                    WHEN devices.revoked_at > 0 THEN devices.revoked_at
                    WHEN excluded.revoked = 1 THEN excluded.revoked_at
                    ELSE 0
                END",
            params![public_id, did, dpk, revoked_flag, effective_added, now, effective_revoked_at],
        )?;
    }
    Ok(revoked_ids)
}

/// `POST /api/v1/account/burn`
pub async fn burn_account(
    State(state): State<AppState>,
    Json(req): Json<BurnAccountRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let (ed_hex, ml_b64) =
        resolve_signature_fields(&req.signature, &req.ed25519_hex, &req.mldsa_base64)?;

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?;
    let meta = meta.ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;

    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;

    let now = now_unix();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "burn_account", now)?;

    verify_hybrid_auth_signature(
        &master_vk,
        "burn_account",
        &public_id,
        req.nonce.trim(),
        "BURN_FOREVER",
        ed_hex,
        ml_b64,
    )?;

    state.db.with_conn(|conn| {
        let tx = conn.transaction()?;
        tx.execute(
            "UPDATE accounts
             SET status = 'burned',
                 passport_blob_b64 = '',
                 lite_recovery_verifier = '',
                 avatar_spec = '',
                 avatars_json = '[]',
                 profile_appearance_json = '',
                 display_name = '',
                 bio = '',
                 birthday = '',
                 burned_at = ?1,
                 updated_at = ?1
             WHERE public_id = ?2",
            params![now, public_id],
        )?;
        tx.execute(
            "DELETE FROM handles WHERE public_id = ?1",
            params![public_id],
        )?;
        tx.execute(
            "DELETE FROM peer_acl WHERE owner_id = ?1 OR target_id = ?1",
            params![public_id],
        )?;
        tx.execute(
            "DELETE FROM devices WHERE public_id = ?1",
            params![public_id],
        )?;
        tx.execute(
            "DELETE FROM prekeys WHERE public_id = ?1",
            params![public_id],
        )?;
        tx.execute(
            "DELETE FROM offline_envelopes WHERE recipient_id = ?1 OR sender_id = ?1",
            params![public_id],
        )?;
        tx.execute(
            "DELETE FROM push_tokens WHERE public_id = ?1",
            params![public_id],
        )?;
        tx.execute(
            "DELETE FROM device_fcm_tokens WHERE public_id = ?1",
            params![public_id],
        )?;
        tx.execute(
            "DELETE FROM auth_challenges WHERE public_id = ?1",
            params![public_id],
        )?;
        tx.commit()?;
        Ok(())
    })?;

    let notice = json!({
        "type": "account_burned",
        "publicId": public_id
    })
    .to_string();
    state.ws_hub.disconnect_account(&public_id, Some(&notice));

    let deleted_broadcast = json!({
        "type": "account_deleted",
        "publicId": public_id,
        "masterVkHex": meta.master_ed25519_hex,
        "deletedAt": now
    })
    .to_string();
    state.ws_hub.broadcast_all(&deleted_broadcast);

    Ok(Json(json!({
        "status": "burned_forever"
    })))
}

/// `POST /api/v1/prekeys`
pub async fn upload_prekeys(
    State(state): State<AppState>,
    Json(req): Json<UploadPrekeysRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let (ed_hex, ml_b64) =
        resolve_signature_fields(&req.signature, &req.ed25519_hex, &req.mldsa_base64)?;

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?;
    let meta = meta.ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    let now = now_unix();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "update_prekeys", now)?;

    let sig = &req.prekey_signature;
    let invalid = || AppError::Unauthorized("invalid_prekey".into());
    let signature = crypto::sign::HybridSignature {
        ed25519: hex::decode(&sig.ed25519_hex)
            .map_err(|_| invalid())?
            .try_into()
            .map_err(|_| invalid())?,
        mldsa: BASE64.decode(&sig.mldsa_base64).map_err(|_| invalid())?,
    };
    identity::prekey::verify(
        &public_id,
        &master_vk,
        &req.x25519_hex,
        &req.mlkem_base64,
        req.expires_at,
        now,
        &signature,
    )
    .map_err(|_| invalid())?;
    let extra = format!("{}:{}:{}", req.x25519_hex, req.mlkem_base64, req.expires_at);
    verify_hybrid_auth_signature(
        &master_vk,
        "update_prekeys",
        &public_id,
        req.nonce.trim(),
        &extra,
        ed_hex,
        ml_b64,
    )?;

    state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO prekeys(public_id, x25519_hex, mlkem_b64, signature_ed25519_hex, signature_mldsa_b64, updated_at, expires_at)
             VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(public_id) DO UPDATE SET
                x25519_hex = excluded.x25519_hex,
                mlkem_b64 = excluded.mlkem_b64,
                signature_ed25519_hex = excluded.signature_ed25519_hex,
                signature_mldsa_b64 = excluded.signature_mldsa_b64,
                updated_at = excluded.updated_at,
                expires_at = excluded.expires_at",
            params![public_id, req.x25519_hex, req.mlkem_base64, sig.ed25519_hex, sig.mldsa_base64, now, req.expires_at],
        )?;
        Ok(())
    })?;

    Ok(Json(json!({ "status": "saved", "publicId": public_id })))
}

/// GET /api/v1/prekeys/:publicId. Never serve legacy challenge signatures or passport placeholders.
pub async fn get_prekeys(
    State(state): State<AppState>,
    Path(raw_public_id): Path<String>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&raw_public_id);
    let data = state.db.with_conn(|conn| {
        let meta = Db::get_account_status_and_keys(conn, &public_id)?
            .ok_or_else(|| AppError::NotFound("account_not_found".into()))?;
        if meta.status == "burned" {
            return Err(AppError::Gone("account_burned".into()));
        }
        conn.query_row(
            "SELECT x25519_hex, mlkem_b64, signature_ed25519_hex, signature_mldsa_b64, updated_at, expires_at
             FROM prekeys WHERE public_id = ?1 AND expires_at > ?2",
            params![public_id, now_unix()],
            |r| Ok(json!({
                "publicId": public_id,
                "masterEd25519Hex": meta.master_ed25519_hex,
                "masterMldsaBase64": meta.master_mldsa_b64,
                "x25519Hex": r.get::<_, String>(0)?,
                "mlkemBase64": r.get::<_, String>(1)?,
                "signature": { "ed25519Hex": r.get::<_, String>(2)?, "mldsaBase64": r.get::<_, String>(3)? },
                "updatedAt": r.get::<_, i64>(4)?,
                "expiresAt": r.get::<_, i64>(5)?
            })),
        ).optional()?.ok_or_else(|| AppError::NotFound("signed_prekey_unavailable".into()))
    })?;

    Ok(Json(data))
}

/// `POST /api/v1/push/register`
pub async fn register_push_token(
    State(state): State<AppState>,
    Json(req): Json<RegisterPushTokenRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let device_id = normalize_hex_id(&req.device_id);
    if public_id.is_empty() || device_id.is_empty() || req.token.trim().is_empty() {
        return Err(AppError::BadRequest(
            "invalid_push_registration".to_string(),
        ));
    }

    let now = now_unix();
    state.db.with_conn(|conn| {
        let meta = Db::get_account_status_and_keys(conn, &public_id)?;
        let meta = meta.ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
        if meta.status == "burned" {
            return Err(AppError::Gone("account_burned".to_string()));
        }

        let dev: Option<i64> = conn
            .query_row(
                "SELECT revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![public_id, device_id],
                |r| r.get(0),
            )
            .optional()?;
        match dev {
            None => return Err(AppError::NotFound("device_not_found".to_string())),
            Some(1) => return Err(AppError::Forbidden("device_revoked".to_string())),
            Some(_) => {}
        }

        conn.execute(
            "INSERT INTO push_tokens(public_id, device_id, platform, token, updated_at)
             VALUES(?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(public_id, device_id) DO UPDATE SET
                platform = excluded.platform,
                token = excluded.token,
                updated_at = excluded.updated_at",
            params![
                public_id,
                device_id,
                req.platform.trim(),
                req.token.trim(),
                now
            ],
        )?;
        Ok(())
    })?;

    Ok(Json(json!({ "status": "registered" })))
}

/// `GET /api/v1/server-config`
pub async fn get_server_config(State(state): State<AppState>) -> Result<Json<Value>, AppError> {
    let endpoint = state.db.with_conn(|conn| {
        let val: Option<String> = conn
            .query_row(
                "SELECT value FROM server_config_state WHERE key = 'active_endpoint'",
                [],
                |r| r.get(0),
            )
            .optional()?;
        Ok(val)
    })?;

    Ok(Json(json!({
        "activeEndpoint": endpoint,
        "protocol": PROTOCOL_VERSION
    })))
}

/// `GET /api/v1/account/:publicId/avatar`
/// Returns avatar & live profile metadata (accepts either `publicId` or `masterVkHex`).
/// `GET /api/v1/account/:publicId/avatar`
/// Returns profile metadata respecting privacy flags & per-peer ACL.
/// SECURITY: Unsigned `?viewer=` query parameters are NEVER trusted for `is_self` or `peer_acl`;
/// caller identity is only recognized when cryptographically proven via Ed25519 `X-AnonGram-*` headers.
pub async fn get_account_avatar(
    State(state): State<AppState>,
    Path(raw_public_id): Path<String>,
    headers: axum::http::HeaderMap,
    Query(_viewer_query): Query<AvatarViewerQuery>,
) -> Result<Json<Value>, AppError> {
    let lookup_id = normalize_hex_id(&raw_public_id);
    if lookup_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }
    let verified_caller = crate::crypto_auth::verify_optional_signed_read_headers(
        &state.db,
        &headers,
        "profile_view",
        &lookup_id,
    )
    .ok()
    .flatten();
    let viewer_id = verified_caller.map(|(pid, _)| pid).unwrap_or_default();

    struct ProfileMetaRow {
        public_id: String,
        master_vk_hex: String,
        status: String,
        avatar_spec: String,
        avatars_json: String,
        appearance_json: String,
        avatar_updated_at: i64,
        display_name: String,
        bio: String,
        birthday: String,
        hide_last_seen: i64,
        hide_avatar: i64,
        hide_bio: i64,
        hide_birthday: i64,
        allow_voice: i64,
        allow_video: i64,
        allow_calls: i64,
        allow_typing: i64,
        last_active_at: i64,
        handle: Option<String>,
    }

    let (row, acl_opt) = state.db.with_conn(|conn| {
        let acc = conn
            .query_row(
                "SELECT a.public_id, a.master_ed25519_hex, a.status, a.avatar_spec, a.avatars_json,
                        a.profile_appearance_json, a.avatar_updated_at, a.display_name, a.bio, a.birthday,
                        a.hide_last_seen, a.hide_avatar, a.hide_bio, a.hide_birthday,
                        a.allow_voice, a.allow_video, a.allow_calls, a.allow_typing,
                        a.last_active_at, h.handle_display
                 FROM accounts a
                 LEFT JOIN handles h ON h.public_id = a.public_id
                 WHERE a.public_id = ?1 OR a.master_ed25519_hex = ?1
                 LIMIT 1",
                params![lookup_id],
                |r| {
                    Ok(ProfileMetaRow {
                        public_id: r.get(0)?,
                        master_vk_hex: r.get(1)?,
                        status: r.get(2)?,
                        avatar_spec: r.get(3)?,
                        avatars_json: r.get(4)?,
                        appearance_json: r.get(5)?,
                        avatar_updated_at: r.get(6)?,
                        display_name: r.get(7)?,
                        bio: r.get(8)?,
                        birthday: r.get(9)?,
                        hide_last_seen: r.get(10)?,
                        hide_avatar: r.get(11)?,
                        hide_bio: r.get(12)?,
                        hide_birthday: r.get(13)?,
                        allow_voice: r.get(14)?,
                        allow_video: r.get(15)?,
                        allow_calls: r.get(16)?,
                        allow_typing: r.get(17)?,
                        last_active_at: r.get(18)?,
                        handle: r.get(19)?,
                    })
                },
            )
            .optional()?;

        let acl = if let (Some(ref acc_row), false) = (&acc, viewer_id.is_empty()) {
            conn.query_row(
                "SELECT allow_voice, allow_video, allow_calls, allow_typing,
                        hide_last_seen, hide_avatar, hide_bio, hide_birthday, blocked
                 FROM peer_acl
                 WHERE owner_id = ?1 AND target_id = ?2
                 LIMIT 1",
                params![acc_row.public_id, viewer_id],
                |r| {
                    Ok((
                        r.get::<_, i64>(0)?,
                        r.get::<_, i64>(1)?,
                        r.get::<_, i64>(2)?,
                        r.get::<_, i64>(3)?,
                        r.get::<_, i64>(4)?,
                        r.get::<_, i64>(5)?,
                        r.get::<_, i64>(6)?,
                        r.get::<_, i64>(7)?,
                        r.get::<_, i64>(8)?,
                    ))
                },
            )
            .optional()?
        } else {
            None
        };

        Ok((acc, acl))
    })?;

    match row {
        None => Err(AppError::NotFound("account_not_found".to_string())),
        Some(r) if r.status == "burned" => Err(AppError::Gone("account_burned".to_string())),
        Some(r) => {
            let is_self =
                !viewer_id.is_empty() && (viewer_id == r.public_id || viewer_id == r.master_vk_hex);
            let is_blocked = !is_self && acl_opt.map(|a| a.8 != 0).unwrap_or(false);
            let hide_ls = if is_self {
                r.hide_last_seen != 0
            } else {
                is_blocked || acl_opt.map(|a| a.4 != 0).unwrap_or(r.hide_last_seen != 0)
            };
            let hide_av = if is_self {
                r.hide_avatar != 0
            } else {
                is_blocked || acl_opt.map(|a| a.5 != 0).unwrap_or(r.hide_avatar != 0)
            };
            let hide_b = if is_self {
                r.hide_bio != 0
            } else {
                is_blocked || acl_opt.map(|a| a.6 != 0).unwrap_or(r.hide_bio != 0)
            };
            let hide_bd = if is_self {
                r.hide_birthday != 0
            } else {
                is_blocked || acl_opt.map(|a| a.7 != 0).unwrap_or(r.hide_birthday != 0)
            };
            let allow_voice = if is_self {
                r.allow_voice != 0
            } else {
                !is_blocked && acl_opt.map(|a| a.0 != 0).unwrap_or(r.allow_voice != 0)
            };
            let allow_video = if is_self {
                r.allow_video != 0
            } else {
                !is_blocked && acl_opt.map(|a| a.1 != 0).unwrap_or(r.allow_video != 0)
            };
            let allow_calls = if is_self {
                r.allow_calls != 0
            } else {
                !is_blocked && acl_opt.map(|a| a.2 != 0).unwrap_or(r.allow_calls != 0)
            };
            let allow_typing = if is_self {
                r.allow_typing != 0
            } else {
                !is_blocked && acl_opt.map(|a| a.3 != 0).unwrap_or(r.allow_typing != 0)
            };
            let mask_ls = !is_self && hide_ls;
            let mask_av = !is_self && hide_av;
            let mask_b = !is_self && hide_b;
            let mask_bd = !is_self && hide_bd;
            let is_online = !mask_ls && state.ws_hub.is_account_online(&r.public_id);
            let effective_last_seen = if mask_ls { 0 } else { r.last_active_at };

            Ok(Json(json!({
                "publicId": r.public_id,
                "masterVkHex": r.master_vk_hex,
                "displayName": if is_blocked { "" } else { r.display_name.as_str() },
                "handle": if is_blocked { "" } else { r.handle.as_deref().unwrap_or("") },
                "bio": if mask_b { "" } else { r.bio.as_str() },
                "birthday": if mask_bd { "" } else { r.birthday.as_str() },
                "avatarSpec": if mask_av { "" } else { r.avatar_spec.as_str() },
                "avatarsJson": if mask_av { "[]" } else { r.avatars_json.as_str() },
                "profileAppearanceJson": r.appearance_json,
                "avatarUpdatedAt": r.avatar_updated_at,
                "online": is_online,
                "lastSeenSec": effective_last_seen,
                "hideLastSeen": hide_ls,
                "hideAvatar": hide_av,
                "hideBio": hide_b,
                "hideBirthday": hide_bd,
                "allowVoice": allow_voice,
                "allowVideo": allow_video,
                "allowCalls": allow_calls,
                "allowTyping": allow_typing,
                "blocked": is_blocked
            })))
        }
    }
}

/// `POST /api/v1/account/avatar`
/// Updates user profile avatar (`emoji|...` or `img|<b64>` or `""` to clear) and broadcasts
/// real-time `profile_avatar_updated` over active WebSocket connections.
pub async fn set_account_avatar(
    State(state): State<AppState>,
    Json(req): Json<SetAvatarRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }
    let spec = req.avatar_spec.trim();
    if spec.len() > 1_048_576 {
        return Err(AppError::PayloadTooLarge("avatar_too_large".to_string()));
    }

    let device_id = req
        .device_id_hex
        .as_deref()
        .map(normalize_hex_id)
        .unwrap_or_default();
    let (ed_hex, ml_b64) = if let Some(sig) = &req.signature {
        (sig.ed25519_hex.as_str(), sig.mldsa_base64.as_str())
    } else {
        (
            req.ed25519_hex.as_deref().unwrap_or(""),
            req.mldsa_base64.as_deref().unwrap_or(""),
        )
    };
    if ed_hex.is_empty() {
        return Err(AppError::BadRequest("missing_signature".to_string()));
    }

    let now = now_unix();
    let actor_tag = if device_id.is_empty() {
        "master"
    } else {
        device_id.as_str()
    };
    let extra = format!("{}:{}", actor_tag, spec.len());

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "set_avatar", now)?;

    if !ml_b64.is_empty() {
        let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
        verify_hybrid_auth_signature(
            &master_vk,
            "set_avatar",
            &public_id,
            req.nonce.trim(),
            &extra,
            ed_hex,
            ml_b64,
        )?;
    } else {
        if device_id.is_empty() {
            return Err(AppError::Unauthorized("missing_device_id".to_string()));
        }
        let dev: Option<(String, String, i64)> = state.db.with_conn(|conn| {
            conn.query_row(
                "SELECT device_pk_hex, role, revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![public_id, device_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()
            .map_err(Into::into)
        })?;
        let (dev_pk, role, revoked) =
            dev.ok_or_else(|| AppError::NotFound("device_not_found".to_string()))?;
        if revoked != 0 {
            return Err(AppError::Forbidden("device_revoked".to_string()));
        }
        if verify_device_ed25519_action(
            &dev_pk,
            "set_avatar",
            &public_id,
            req.nonce.trim(),
            &extra,
            ed_hex,
        )
        .is_err()
        {
            if role == "master" {
                verify_device_ed25519_action(
                    &meta.master_ed25519_hex,
                    "set_avatar",
                    &public_id,
                    req.nonce.trim(),
                    &extra,
                    ed_hex,
                )?;
            } else {
                return Err(AppError::Unauthorized(
                    "invalid_device_signature".to_string(),
                ));
            }
        }
    }

    let avatars_json = req
        .avatars_json
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(if spec.is_empty() { "[]" } else { "" });
    if avatars_json.len() > 4_194_304 {
        return Err(AppError::PayloadTooLarge(
            "avatars_json_too_large".to_string(),
        ));
    }

    let hide_avatar: bool = state
        .db
        .with_conn(|conn| {
            if avatars_json.is_empty() {
                conn.execute(
                    "UPDATE accounts SET avatar_spec = ?1, avatar_updated_at = ?2, updated_at = ?2 WHERE public_id = ?3",
                    params![spec, now, public_id],
                )?;
            } else {
                conn.execute(
                    "UPDATE accounts SET avatar_spec = ?1, avatars_json = ?2, avatar_updated_at = ?3, updated_at = ?3 WHERE public_id = ?4",
                    params![spec, avatars_json, now, public_id],
                )?;
            }
            let h: i64 = conn
                .query_row(
                    "SELECT hide_avatar FROM accounts WHERE public_id = ?1",
                    params![public_id],
                    |r| r.get(0),
                )
                .unwrap_or(0);
            Ok(h != 0)
        })?;

    crate::handlers::ws::broadcast_avatar_per_viewer(
        &state,
        &public_id,
        &meta.master_ed25519_hex,
        spec,
        avatars_json,
        hide_avatar,
        now,
    );

    Ok(Json(json!({
        "status": "saved",
        "publicId": public_id,
        "avatarSpec": spec,
        "avatarsJson": avatars_json,
        "avatarUpdatedAt": now
    })))
}

/// `POST /api/v1/account/appearance`
/// Saves user profile cover/color/emoji palette and broadcasts `profile_appearance_updated` over WS.
pub async fn set_account_appearance(
    State(state): State<AppState>,
    Json(req): Json<SetAppearanceRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }
    let appearance = req.profile_appearance_json.trim();
    if appearance.len() > 4096 {
        return Err(AppError::PayloadTooLarge(
            "appearance_too_large".to_string(),
        ));
    }

    let device_id = req
        .device_id_hex
        .as_deref()
        .map(normalize_hex_id)
        .unwrap_or_default();
    let (ed_hex, ml_b64) = if let Some(sig) = &req.signature {
        (sig.ed25519_hex.as_str(), sig.mldsa_base64.as_str())
    } else {
        (
            req.ed25519_hex.as_deref().unwrap_or(""),
            req.mldsa_base64.as_deref().unwrap_or(""),
        )
    };
    if ed_hex.is_empty() {
        return Err(AppError::BadRequest("missing_signature".to_string()));
    }

    let now = now_unix();
    let actor_tag = if device_id.is_empty() {
        "master"
    } else {
        device_id.as_str()
    };
    let extra = format!("{}:{}", actor_tag, appearance.len());

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "set_appearance", now)?;

    if !ml_b64.is_empty() {
        let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
        verify_hybrid_auth_signature(
            &master_vk,
            "set_appearance",
            &public_id,
            req.nonce.trim(),
            &extra,
            ed_hex,
            ml_b64,
        )?;
    } else {
        if device_id.is_empty() {
            return Err(AppError::Unauthorized("missing_device_id".to_string()));
        }
        let dev: Option<(String, String, i64)> = state.db.with_conn(|conn| {
            conn.query_row(
                "SELECT device_pk_hex, role, revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![public_id, device_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()
            .map_err(Into::into)
        })?;
        let (dev_pk, role, revoked) =
            dev.ok_or_else(|| AppError::NotFound("device_not_found".to_string()))?;
        if revoked != 0 {
            return Err(AppError::Forbidden("device_revoked".to_string()));
        }
        if verify_device_ed25519_action(
            &dev_pk,
            "set_appearance",
            &public_id,
            req.nonce.trim(),
            &extra,
            ed_hex,
        )
        .is_err()
        {
            if role == "master" {
                verify_device_ed25519_action(
                    &meta.master_ed25519_hex,
                    "set_appearance",
                    &public_id,
                    req.nonce.trim(),
                    &extra,
                    ed_hex,
                )?;
            } else {
                return Err(AppError::Unauthorized(
                    "invalid_device_signature".to_string(),
                ));
            }
        }
    }

    state.db.with_conn(|conn| {
        conn.execute(
            "UPDATE accounts SET profile_appearance_json = ?1, updated_at = ?2 WHERE public_id = ?3",
            params![appearance, now, public_id],
        )?;
        Ok(())
    })?;

    let frame = json!({
        "type": "profile_appearance_updated",
        "publicId": public_id,
        "profileAppearanceJson": appearance,
        "updatedAt": now
    })
    .to_string();
    state.ws_hub.broadcast_all(&frame);

    Ok(Json(json!({
        "status": "saved",
        "publicId": public_id,
        "profileAppearanceJson": appearance,
        "updatedAt": now
    })))
}

/// `GET /api/v1/account/:publicId/key-proof`
/// Returns the peer's current master Ed25519 verifying key and deterministic transparency proof digest
/// so clients can automatically verify end-to-end encryption keys without exposing contacts.
pub async fn get_key_proof(
    State(state): State<AppState>,
    Path(raw_public_id): Path<String>,
) -> Result<Json<Value>, AppError> {
    let lookup_id = normalize_hex_id(&raw_public_id);
    if lookup_id.is_empty() || lookup_id.len() > 128 {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }

    let row: Option<(String, String, String, i64, i64)> = state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT public_id, master_ed25519_hex, status, created_at, updated_at
             FROM accounts
             WHERE public_id = ?1 OR master_ed25519_hex = ?1
             LIMIT 1",
            params![lookup_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
        )
        .optional()
        .map_err(Into::into)
    })?;

    let (public_id, master_vk_hex, status, created_at, updated_at) =
        row.ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;

    let now = now_unix();
    let proof_input = format!(
        "anongram-kt-v1|{}|{}|{}",
        public_id,
        master_vk_hex.to_ascii_lowercase(),
        created_at
    );
    use sha2::{Digest, Sha256};
    let proof_hash = hex::encode(Sha256::digest(proof_input.as_bytes()));

    Ok(Json(json!({
        "publicId": public_id,
        "status": status,
        "masterVkHex": master_vk_hex.to_ascii_lowercase(),
        "keyVersion": 1,
        "createdAt": created_at,
        "updatedAt": updated_at,
        "verifiedAt": now,
        "proofHashHex": proof_hash
    })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SetInactivityTtlRequest {
    pub public_id: String,
    #[serde(default)]
    pub device_id_hex: String,
    pub inactivity_ttl_secs: i64,
    pub nonce: String,
    pub ed25519_hex: String,
    #[serde(default)]
    pub mldsa_base64: String,
}

/// `POST /api/v1/account/inactivity-ttl`
/// Persists the user's auto-delete inactivity period (`inactivity_ttl_secs`) on the server.
pub async fn set_inactivity_ttl(
    State(state): State<AppState>,
    Json(req): Json<SetInactivityTtlRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }
    let ttl_secs = req.inactivity_ttl_secs.clamp(86400 * 30, 86400 * 365 * 2);
    let now = now_unix();

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Forbidden("account_burned".to_string()));
    }

    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "set_inactivity_ttl", now)?;

    let device_id = normalize_hex_id(&req.device_id_hex);
    let actor_tag = if device_id.is_empty() {
        "master"
    } else {
        device_id.as_str()
    };
    let extra = format!("{}:{}", actor_tag, ttl_secs);
    let ed_hex = req.ed25519_hex.trim();
    let ml_b64 = req.mldsa_base64.trim();

    if !ml_b64.is_empty() {
        let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
        verify_hybrid_auth_signature(
            &master_vk,
            "set_inactivity_ttl",
            &public_id,
            req.nonce.trim(),
            &extra,
            ed_hex,
            ml_b64,
        )?;
    } else {
        verify_device_ed25519_action(
            &meta.master_ed25519_hex,
            "set_inactivity_ttl",
            &public_id,
            req.nonce.trim(),
            &extra,
            ed_hex,
        )?;
    }

    state.db.with_conn(|conn| {
        conn.execute(
            "UPDATE accounts
             SET inactivity_ttl_secs = ?1, last_active_at = ?2, updated_at = ?2
             WHERE public_id = ?3",
            params![ttl_secs, now, public_id],
        )?;
        Ok(())
    })?;

    Ok(Json(json!({
        "status": "saved",
        "publicId": public_id,
        "inactivityTtlSecs": ttl_secs
    })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateProfileHttpRequest {
    pub public_id: String,
    pub device_id_hex: Option<String>,
    pub display_name: Option<String>,
    pub handle: Option<String>,
    pub bio: Option<String>,
    pub birthday: Option<String>,
    pub hide_last_seen: Option<bool>,
    pub hide_avatar: Option<bool>,
    pub hide_bio: Option<bool>,
    pub hide_birthday: Option<bool>,
    pub allow_voice: Option<bool>,
    pub allow_video: Option<bool>,
    pub allow_calls: Option<bool>,
    pub allow_typing: Option<bool>,
    pub invite_policy: Option<String>,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

fn verify_account_or_device_action(
    state: &AppState,
    public_id: &str,
    device_id: &str,
    action: &str,
    nonce: &str,
    extra: &str,
    ed_hex: &str,
    ml_b64: &str,
    meta: &crate::db::AccountMeta,
) -> Result<String, AppError> {
    if ed_hex.is_empty() {
        return Err(AppError::BadRequest("missing_signature".to_string()));
    }
    if !ml_b64.is_empty() {
        let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
        verify_hybrid_auth_signature(&master_vk, action, public_id, nonce, extra, ed_hex, ml_b64)?;
        return Ok(if device_id.is_empty() {
            "master".to_string()
        } else {
            device_id.to_string()
        });
    }
    if device_id.is_empty() {
        return Err(AppError::Unauthorized("missing_device_id".to_string()));
    }
    let dev: Option<(String, String, i64)> = state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT device_pk_hex, role, revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
            params![public_id, device_id],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()
        .map_err(Into::into)
    })?;
    let (dev_pk, role, revoked) =
        dev.ok_or_else(|| AppError::NotFound("device_not_found".to_string()))?;
    if revoked != 0 {
        return Err(AppError::Forbidden("device_revoked".to_string()));
    }
    if verify_device_ed25519_action(&dev_pk, action, public_id, nonce, extra, ed_hex).is_err() {
        if role == "master" {
            verify_device_ed25519_action(
                &meta.master_ed25519_hex,
                action,
                public_id,
                nonce,
                extra,
                ed_hex,
            )?;
        } else {
            return Err(AppError::Unauthorized(
                "invalid_device_signature".to_string(),
            ));
        }
    }
    Ok(device_id.to_string())
}

/// `POST /api/v1/account/profile`
/// HTTP fallback for profile/privacy updates when WebSocket is disconnected.
pub async fn update_account_profile(
    State(state): State<AppState>,
    Json(req): Json<UpdateProfileHttpRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }
    let device_id = req
        .device_id_hex
        .as_deref()
        .map(normalize_hex_id)
        .unwrap_or_default();
    let (ed_hex, ml_b64) = if let Some(sig) = &req.signature {
        (sig.ed25519_hex.as_str(), sig.mldsa_base64.as_str())
    } else {
        (
            req.ed25519_hex.as_deref().unwrap_or(""),
            req.mldsa_base64.as_deref().unwrap_or(""),
        )
    };
    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }
    let now = now_unix();
    let actor_tag = if device_id.is_empty() {
        "master"
    } else {
        device_id.as_str()
    };
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "profile_sync", now)?;
    verify_account_or_device_action(
        &state,
        &public_id,
        &device_id,
        "profile_sync",
        req.nonce.trim(),
        actor_tag,
        ed_hex,
        ml_b64,
        &meta,
    )?;

    let mut handle_accepted = true;
    state.db.with_conn(|conn| {
        if let Some(ref dn) = req.display_name {
            let clean: String = dn.trim().chars().take(64).collect();
            conn.execute(
                "UPDATE accounts SET display_name = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![clean, now, public_id],
            )?;
        }
        if let Some(ref b) = req.bio {
            let clean: String = b.trim().chars().take(280).collect();
            conn.execute(
                "UPDATE accounts SET bio = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![clean, now, public_id],
            )?;
        }
        if let Some(ref bd) = req.birthday {
            let clean: String = bd.trim().chars().take(32).collect();
            conn.execute(
                "UPDATE accounts SET birthday = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![clean, now, public_id],
            )?;
        }
        if let Some(hls) = req.hide_last_seen {
            conn.execute(
                "UPDATE accounts SET hide_last_seen = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![hls as i64, now, public_id],
            )?;
        }
        if let Some(hav) = req.hide_avatar {
            conn.execute(
                "UPDATE accounts SET hide_avatar = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![hav as i64, now, public_id],
            )?;
        }
        if let Some(hb) = req.hide_bio {
            conn.execute(
                "UPDATE accounts SET hide_bio = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![hb as i64, now, public_id],
            )?;
        }
        if let Some(hbd) = req.hide_birthday {
            conn.execute(
                "UPDATE accounts SET hide_birthday = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![hbd as i64, now, public_id],
            )?;
        }
        if let Some(av) = req.allow_voice {
            conn.execute(
                "UPDATE accounts SET allow_voice = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![av as i64, now, public_id],
            )?;
        }
        if let Some(avid) = req.allow_video {
            conn.execute(
                "UPDATE accounts SET allow_video = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![avid as i64, now, public_id],
            )?;
        }
        if let Some(ac) = req.allow_calls {
            conn.execute(
                "UPDATE accounts SET allow_calls = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![ac as i64, now, public_id],
            )?;
        }
        if let Some(at) = req.allow_typing {
            conn.execute(
                "UPDATE accounts SET allow_typing = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![at as i64, now, public_id],
            )?;
        }
        if let Some(ref ip) = req.invite_policy {
            let norm = match ip.trim().to_ascii_uppercase().as_str() {
                "NOBODY" => "NOBODY",
                "CONTACTS" => "CONTACTS",
                _ => "EVERYBODY",
            };
            conn.execute(
                "UPDATE accounts SET invite_policy = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![norm, now, public_id],
            )?;
        }
        if let Some(ref raw_h) = req.handle {
            let stripped = raw_h.trim().trim_start_matches('@').trim();
            if stripped.is_empty() {
                conn.execute(
                    "DELETE FROM handles WHERE public_id = ?1",
                    params![public_id],
                )?;
            } else if let Ok(norm_h) = validate_and_normalize_handle(stripped) {
                let owner: Option<String> = conn
                    .query_row(
                        "SELECT public_id FROM handles WHERE handle_norm = ?1",
                        params![norm_h.norm],
                        |r| r.get(0),
                    )
                    .optional()?;
                if let Some(ref existing_owner) = owner {
                    if existing_owner != &public_id {
                        handle_accepted = false;
                    }
                }
                if handle_accepted {
                    conn.execute(
                        "DELETE FROM handles WHERE public_id = ?1",
                        params![public_id],
                    )?;
                    conn.execute(
                        "INSERT INTO handles(handle_norm, handle_display, public_id, updated_at)
                         VALUES(?1, ?2, ?3, ?4)",
                        params![norm_h.norm, norm_h.display, public_id, now],
                    )?;
                }
            } else {
                handle_accepted = false;
            }
        }
        Ok(())
    })?;

    crate::handlers::ws::broadcast_peer_profile_per_viewer(
        &state,
        &public_id,
        None,
        state.ws_hub.is_account_online(&public_id),
        now,
    );

    Ok(Json(json!({
        "status": "saved",
        "publicId": public_id,
        "handleAccepted": handle_accepted,
        "updatedAt": now
    })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RelaySendHttpRequest {
    pub public_id: String,
    pub device_id_hex: Option<String>,
    pub envelope: Value,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

/// `POST /api/v1/relay/send`
/// HTTP fallback for delivering E2EE `multi_envelope` payloads when WebSocket is disconnected.
pub async fn relay_send_http(
    State(state): State<AppState>,
    Json(req): Json<RelaySendHttpRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }
    state
        .rate_limiter
        .check_rate("relay_acct", &public_id, 60, 60)?;
    let device_id = req
        .device_id_hex
        .as_deref()
        .map(normalize_hex_id)
        .unwrap_or_default();
    let (ed_hex, ml_b64) = if let Some(sig) = &req.signature {
        (sig.ed25519_hex.as_str(), sig.mldsa_base64.as_str())
    } else {
        (
            req.ed25519_hex.as_deref().unwrap_or(""),
            req.mldsa_base64.as_deref().unwrap_or(""),
        )
    };
    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }
    let now = now_unix();
    let actor_tag = if device_id.is_empty() {
        "master"
    } else {
        device_id.as_str()
    };
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "relay_send", now)?;
    let sender_device_id = verify_account_or_device_action(
        &state,
        &public_id,
        &device_id,
        "relay_send",
        req.nonce.trim(),
        actor_tag,
        ed_hex,
        ml_b64,
        &meta,
    )?;

    let (delivered_count, queued_count, already_accepted) = if req.envelope.get("type").and_then(Value::as_str) == Some("group_envelope") {
        crate::handlers::ws::deliver_group_envelope(&state, &public_id, &sender_device_id, &req.envelope)?
    } else {
        crate::handlers::ws::deliver_multi_envelope(&state, &public_id, &sender_device_id, &req.envelope)
            .map(|(delivered, queued)| (delivered, queued, false))
            .map_err(|err| {
                if err.starts_with("forbidden_") || err == "device_revoked" {
                    AppError::Forbidden(err.to_string())
                } else {
                    AppError::BadRequest(err.to_string())
                }
            })?
    };

    Ok(Json(json!({
        "status": "ok",
        "alreadyAccepted": already_accepted,
        "delivered": delivered_count > 0,
        "deliveredCount": delivered_count,
        "queuedCount": queued_count
    })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RelayPullHttpRequest {
    pub public_id: String,
    pub device_id_hex: Option<String>,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
    pub since_seq: Option<i64>,
    pub ack_up_to: Option<i64>,
    pub ack_seqs: Option<Vec<i64>>,
    #[serde(default)]
    pub ack_only: bool,
    #[serde(default)]
    pub want_next_challenge: bool,
}

/// `POST /api/v1/relay/pull`
/// HTTP fallback for draining queued `offline_envelopes` when WebSocket is disconnected or stalled.
pub async fn relay_pull_http(
    State(state): State<AppState>,
    Json(req): Json<RelayPullHttpRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }
    state
        .rate_limiter
        .check_rate("relay_acct", &public_id, 60, 60)?;
    let device_id = req
        .device_id_hex
        .as_deref()
        .map(normalize_hex_id)
        .unwrap_or_default();
    let (ed_hex, ml_b64) = if let Some(sig) = &req.signature {
        (sig.ed25519_hex.as_str(), sig.mldsa_base64.as_str())
    } else {
        (
            req.ed25519_hex.as_deref().unwrap_or(""),
            req.mldsa_base64.as_deref().unwrap_or(""),
        )
    };
    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }
    let now = now_unix();
    let actor_tag = if device_id.is_empty() {
        "master"
    } else {
        device_id.as_str()
    };
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "relay_pull", now)?;
    let target_device_id = verify_account_or_device_action(
        &state,
        &public_id,
        &device_id,
        "relay_pull",
        req.nonce.trim(),
        actor_tag,
        ed_hex,
        ml_b64,
        &meta,
    )?;

    let target = if target_device_id == "master" {
        public_id.chars().take(32).collect::<String>()
    } else {
        target_device_id
    };
    let (envelopes, has_more) = if req.ack_only {
        if let Some(seqs) = req.ack_seqs.as_deref() {
            crate::handlers::ws::ack_offline_envelopes_by_ids(&state, &public_id, &target, seqs);
        }
        (Vec::new(), false)
    } else {
        crate::handlers::ws::fetch_offline_envelopes_paged(
            &state, &public_id, &target, req.since_seq, req.ack_up_to,
            req.ack_seqs.as_deref(), 200,
        )
    };
    let mut response = json!({"status": "ok", "envelopes": envelopes, "hasMore": has_more});
    if req.want_next_challenge {
        let nonce = random_hex(32);
        let expires_at = now_unix() + CHALLENGE_TTL_SECS;
        state.db.with_conn(|conn| {
            conn.execute(
                "INSERT INTO auth_challenges(nonce, public_id, action, expires_at)
                 VALUES(?1, ?2, 'relay_pull', ?3)",
                params![nonce, public_id, expires_at],
            )?;
            Ok(())
        })?;
        response["nextChallenge"] = json!({"nonce": nonce, "expiresAt": expires_at});
    }
    Ok(Json(response))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DevicePermissionsRequest {
    pub public_id: String,
    pub target_device_id: String,
    pub can_send: Option<bool>,
    pub can_delete_everyone: Option<bool>,
    pub can_manage_devices: Option<bool>,
    pub accept_calls: Option<bool>,
    pub can_delete_messages: Option<bool>,
    pub can_clear_history: Option<bool>,
    pub can_forward_messages: Option<bool>,
    pub can_delete_contacts: Option<bool>,
    pub can_edit_contacts: Option<bool>,
    pub can_edit_privacy: Option<bool>,
    pub can_edit_profile: Option<bool>,
    pub can_edit_avatars: Option<bool>,
    pub can_sync_drafts: Option<bool>,
    pub session_expires_at_sec: Option<i64>,
    pub policy_json: Option<String>,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

/// Builds the canonical policy JSON object for a device row, merging `policy_json`
/// with the legacy boolean columns and guaranteeing full permissions for `master`.
pub fn build_effective_device_policy(
    role: &str,
    can_manage_devices: bool,
    accept_calls: bool,
    can_send: bool,
    can_delete_everyone: bool,
    raw_policy_json: &str,
) -> Value {
    let is_master = role.eq_ignore_ascii_case("master");
    if is_master {
        return json!({
            "canManageDevices": true,
            "acceptCalls": true,
            "canSend": true,
            "canDeleteMessages": true,
            "canClearHistory": true,
            "canForwardMessages": true,
            "canDeleteContacts": true,
            "canEditContacts": true,
            "canEditPrivacy": true,
            "canEditProfile": true,
            "canEditAvatars": true,
            "canSyncDrafts": true,
            "sessionExpiresAtSec": 0,
            "policyVersion": 0
        });
    }
    let parsed: serde_json::Map<String, Value> = serde_json::from_str::<Value>(raw_policy_json)
        .ok()
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default();
    let read_bool = |key: &str, fallback: bool| -> bool {
        parsed.get(key).and_then(Value::as_bool).unwrap_or(fallback)
    };
    let policy_version = parsed
        .get("policyVersion")
        .and_then(Value::as_i64)
        .unwrap_or(0);
    let session_expires_at_sec = parsed
        .get("sessionExpiresAtSec")
        .and_then(Value::as_i64)
        .unwrap_or(0)
        .max(0);
    json!({
        "canManageDevices": can_manage_devices,
        "acceptCalls": accept_calls,
        "canSend": can_send,
        "canDeleteMessages": read_bool("canDeleteMessages", can_delete_everyone),
        "canClearHistory": read_bool("canClearHistory", true),
        "canForwardMessages": read_bool("canForwardMessages", true),
        "canDeleteContacts": read_bool("canDeleteContacts", true),
        "canEditContacts": read_bool("canEditContacts", true),
        "canEditPrivacy": read_bool("canEditPrivacy", true),
        "canEditProfile": read_bool("canEditProfile", true),
        "canEditAvatars": read_bool("canEditAvatars", true),
        "canSyncDrafts": read_bool("canSyncDrafts", false),
        "sessionExpiresAtSec": session_expires_at_sec,
        "policyVersion": policy_version
    })
}

/// `POST /api/v1/devices/permissions`
/// Master-only endpoint to update granular permissions of a linked device and push live over WS.
pub async fn set_device_permissions(
    State(state): State<AppState>,
    Json(req): Json<DevicePermissionsRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let target_device_id = normalize_hex_id(&req.target_device_id);
    if public_id.is_empty() || target_device_id.is_empty() {
        return Err(AppError::BadRequest("invalid_ids".to_string()));
    }
    let (ed_hex, ml_b64) = if let Some(sig) = &req.signature {
        (sig.ed25519_hex.as_str(), sig.mldsa_base64.as_str())
    } else {
        (
            req.ed25519_hex.as_deref().unwrap_or(""),
            req.mldsa_base64.as_deref().unwrap_or(""),
        )
    };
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
        .consume_challenge(req.nonce.trim(), &public_id, "device_permissions", now)?;
    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    verify_hybrid_auth_signature(
        &master_vk,
        "device_permissions",
        &public_id,
        req.nonce.trim(),
        &target_device_id,
        ed_hex,
        ml_b64,
    )?;

    let incoming_policy_map: serde_json::Map<String, Value> = req
        .policy_json
        .as_deref()
        .and_then(|s| serde_json::from_str::<Value>(s).ok())
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default();

    let updated_policy = state.db.with_conn(|conn| {
        let existing: Option<(String, i64, i64, i64, i64, String)> = conn
            .query_row(
                "SELECT role, can_send, can_delete_everyone, can_manage_devices, accept_calls, policy_json
                 FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![public_id, target_device_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?)),
            )
            .optional()?;
        let Some((role, cur_send, cur_del_all, cur_manage, cur_calls, cur_policy_json)) = existing else {
            return Err(AppError::NotFound("device_not_found".to_string()));
        };

        let cur = build_effective_device_policy(
            &role,
            cur_manage != 0,
            cur_calls != 0,
            cur_send != 0,
            cur_del_all != 0,
            &cur_policy_json,
        );
        let cur_bool = |key: &str, fallback: bool| -> bool {
            cur.get(key).and_then(Value::as_bool).unwrap_or(fallback)
        };
        let pick_bool = |explicit: Option<bool>, key: &str, fallback: bool| -> bool {
            explicit
                .or_else(|| incoming_policy_map.get(key).and_then(Value::as_bool))
                .unwrap_or_else(|| cur_bool(key, fallback))
        };

        let can_manage_devices = pick_bool(req.can_manage_devices, "canManageDevices", false);
        let accept_calls = pick_bool(req.accept_calls, "acceptCalls", true);
        let can_send = pick_bool(req.can_send, "canSend", true);
        let can_delete_messages = pick_bool(
            req.can_delete_messages.or(req.can_delete_everyone),
            "canDeleteMessages",
            true,
        );
        let can_clear_history = pick_bool(req.can_clear_history, "canClearHistory", true);
        let can_forward_messages = pick_bool(req.can_forward_messages, "canForwardMessages", true);
        let can_delete_contacts = pick_bool(req.can_delete_contacts, "canDeleteContacts", true);
        let can_edit_contacts = pick_bool(req.can_edit_contacts, "canEditContacts", true);
        let can_edit_privacy = pick_bool(req.can_edit_privacy, "canEditPrivacy", true);
        let can_edit_profile = pick_bool(req.can_edit_profile, "canEditProfile", true);
        let can_edit_avatars = pick_bool(req.can_edit_avatars, "canEditAvatars", true);
        let can_sync_drafts = pick_bool(req.can_sync_drafts, "canSyncDrafts", false);
        let cur_exp = cur
            .get("sessionExpiresAtSec")
            .and_then(Value::as_i64)
            .unwrap_or(0);
        let raw_exp = req
            .session_expires_at_sec
            .or_else(|| incoming_policy_map.get("sessionExpiresAtSec").and_then(Value::as_i64))
            .unwrap_or(cur_exp);
        // Ограничиваем кастомный таймер отключения максимумом 60 дней от текущего момента (0 = выкл)
        let max_exp = now + 60 * 86_400;
        let session_expires_at_sec = if raw_exp <= 0 || role.eq_ignore_ascii_case("master") {
            0
        } else {
            raw_exp.min(max_exp)
        };
        let prev_ver = cur.get("policyVersion").and_then(Value::as_i64).unwrap_or(0);
        let next_ver = (prev_ver + 1).max(now);

        let merged_policy = json!({
            "canManageDevices": can_manage_devices,
            "acceptCalls": accept_calls,
            "canSend": can_send,
            "canDeleteMessages": can_delete_messages,
            "canClearHistory": can_clear_history,
            "canForwardMessages": can_forward_messages,
            "canDeleteContacts": can_delete_contacts,
            "canEditContacts": can_edit_contacts,
            "canEditPrivacy": can_edit_privacy,
            "canEditProfile": can_edit_profile,
            "canEditAvatars": can_edit_avatars,
            "canSyncDrafts": can_sync_drafts,
            "sessionExpiresAtSec": session_expires_at_sec,
            "policyVersion": next_ver
        });
        let merged_json_str = merged_policy.to_string();

        conn.execute(
            "UPDATE devices
             SET can_send = ?1,
                 can_delete_everyone = ?2,
                 can_manage_devices = ?3,
                 accept_calls = ?4,
                 policy_json = ?5,
                 session_expires_at = ?6,
                 can_manage_explicit = 1
             WHERE public_id = ?7 AND device_id = ?8",
            params![
                can_send as i64,
                can_delete_messages as i64,
                can_manage_devices as i64,
                accept_calls as i64,
                merged_json_str,
                session_expires_at_sec,
                public_id,
                target_device_id
            ],
        )?;
        Ok(merged_policy)
    })?;

    // Immediately notify the target linked device over WebSocket if online.
    let ws_notice = json!({
        "type": "device_permissions_updated",
        "publicId": public_id,
        "deviceId": target_device_id,
        "policy": updated_policy
    })
    .to_string();
    let pushed_live = state
        .ws_hub
        .send_to_device(&public_id, &target_device_id, &ws_notice);

    Ok(Json(json!({
        "status": "ok",
        "targetDeviceId": target_device_id,
        "canSend": updated_policy["canSend"],
        "canDeleteEveryone": updated_policy["canDeleteMessages"],
        "canManageDevices": updated_policy["canManageDevices"],
        "acceptCalls": updated_policy["acceptCalls"],
        "policy": updated_policy,
        "pushedLive": pushed_live
    })))
}

/// `GET /.well-known/assetlinks.json`
/// Digital Asset Links manifest enabling zero-browser Android App Links for `https://api.anongram.kairat.engineer/q/...`.
pub async fn android_assetlinks() -> Json<Value> {
    Json(json!([
        {
            "relation": ["delegate_permission/common.handle_all_urls"],
            "target": {
                "namespace": "android_app",
                "package_name": "com.anongram.app",
                "sha256_cert_fingerprints": [
                    "64:6D:AC:B4:54:71:7F:D7:10:B6:98:D6:46:87:0F:C5:12:E8:F8:ED:E4:76:1C:5F:FD:4F:F3:0C:13:71:5C:37"
                ]
            }
        }
    ]))
}

/// `GET /q/:kind`
/// Lightweight instant deep-link trampoline if a camera/browser opens `https://api.anongram.kairat.engineer/q/<kind>?...`
/// before Android App Links autoVerify finishes.
pub async fn qr_deep_link_trampoline(
    Path(raw_kind): Path<String>,
    axum::extract::RawQuery(raw_query): axum::extract::RawQuery,
) -> axum::response::Html<String> {
    let safe_kind: String = raw_kind
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .take(32)
        .collect();
    let kind = if safe_kind.is_empty() {
        "user".to_string()
    } else {
        safe_kind.to_ascii_lowercase()
    };
    let query_part = raw_query
        .as_deref()
        .map(str::trim)
        .filter(|q| !q.is_empty())
        .map(|q| format!("?{q}"))
        .unwrap_or_default();
    let scheme_url = format!("anongram://{kind}{query_part}");
    let intent_url =
        format!("intent://{kind}{query_part}#Intent;scheme=anongram;package=com.anongram.app;end");
    let escaped_scheme = scheme_url.replace('"', "&quot;").replace('<', "&lt;");
    let escaped_intent = intent_url.replace('"', "&quot;").replace('<', "&lt;");
    let html = format!(
        r#"<!doctype html>
<html lang="ru">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>AnonGram</title>
<style>
body{{margin:0;background:#0D0D12;color:#F4F4F8;font-family:system-ui,-apple-system,sans-serif;display:flex;align-items:center;justify-content:center;min-height:100vh;padding:24px;box-sizing:border-box;text-align:center}}
.card{{max-width:340px;width:100%;background:#171722;border:1px solid #2A2A3B;border-radius:24px;padding:28px 22px}}
h1{{margin:0 0 10px;font-size:20px}}
p{{margin:0 0 22px;color:#A7A7BC;font-size:14px;line-height:1.45}}
a.btn{{display:inline-block;width:100%;box-sizing:border-box;padding:14px 18px;border-radius:24px;background:#8B5CF6;color:#FFFFFF;font-weight:600;text-decoration:none;font-size:15px}}
</style>
<script>
(function(){{
  var intentUrl = "{escaped_intent}";
  var schemeUrl = "{escaped_scheme}";
  window.location.replace(intentUrl);
  setTimeout(function(){{ window.location.href = schemeUrl; }}, 450);
}})();
</script>
</head>
<body>
<div class="card">
  <h1>AnonGram</h1>
  <p>Открытие ссылки в приложении AnonGram…</p>
  <a class="btn" href="{escaped_intent}">Открыть в AnonGram</a>
</div>
</body>
</html>"#
    );
    axum::response::Html(html)
}

/// Short-lived coturn REST credentials. The shared secret stays on the relay.
pub async fn turn_credentials(
    State(state): State<AppState>,
    headers: axum::http::HeaderMap,
) -> Result<impl axum::response::IntoResponse, AppError> {
    use hmac::{Hmac, Mac};
    let (caller, _) = crate::crypto_auth::verify_optional_signed_read_headers(
        &state.db, &headers, "turn_credentials", "turn"
    )?.ok_or_else(|| AppError::Unauthorized("turn_auth_required".into()))?;
    state.rate_limiter.check_rate("turn", &caller, 6, 60)?;
    let disabled = || AppError::NotFound("turn_disabled".into());
    let url = std::env::var("ANONGRAM_TURNS_URL").map_err(|_|disabled())?;
    let secret = std::env::var("ANONGRAM_TURN_SECRET").map_err(|_|disabled())?;
    if !url.starts_with("turns:") || secret.len() < 32 {return Err(disabled());}
    let expires = now_unix() + 600;
    let username = format!("{expires}:{}", random_hex(16));
    let mut mac = Hmac::<sha1::Sha1>::new_from_slice(secret.as_bytes()).map_err(|_|disabled())?;
    mac.update(username.as_bytes());
    let credential = BASE64.encode(mac.finalize().into_bytes());
    Ok(([(axum::http::header::CACHE_CONTROL, "no-store")],Json(json!({
        "urls":[url], "username":username, "credential":credential, "expiresAt":expires
    }))))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LinkedKey {
    public_id: String,
    device_id: String,
    pk: String,
    expires_at: i64,
    proof: String,
    nonce: String,
    auth: String,
}

// The master key has a separate hybrid proof. This directory can only serve linked devices.
pub async fn publish_linked_key(
    State(state): State<AppState>, Json(req): Json<LinkedKey>,
) -> Result<Json<Value>, AppError> {
    let now = now_unix();
    let fail = || AppError::Unauthorized("invalid_device_prekey".into());
    if req.pk.len() != 2136 || req.expires_at <= now || req.expires_at > now + 604800
        || req.public_id.contains('|') || req.device_id.contains('|')
        || BASE64.decode(&req.pk).map_err(|_| fail())?.len() != 1600 {
        return Err(fail());
    }
    state.db.consume_challenge(&req.nonce, &req.public_id, "update_prekeys", now)?;
    state.db.with_conn(|conn| {
        let key: String = conn.query_row(
            "SELECT device_pk_hex FROM devices JOIN accounts USING(public_id)
             WHERE public_id=?1 AND device_id=?2 AND role!='master' AND revoked=0 AND status!='burned'
             AND (session_expires_at=0 OR session_expires_at>?3)",
            params![req.public_id,req.device_id,now], |r| r.get(0)
        ).optional()?.ok_or_else(fail)?;
        let transcript = format!("ANONGRAM_LINKED_KEM_V1|{}|{}|{}|{}",req.public_id,req.device_id,req.expires_at,req.pk);
        verify_device_ed25519_action(&key,"update_prekeys",&req.public_id,&req.nonce,&transcript,&req.auth)?;
        let vk = hex::decode(&key).map_err(|_| fail())?.try_into().map_err(|_| fail())?;
        let sig = hex::decode(&req.proof).map_err(|_| fail())?.try_into().map_err(|_| fail())?;
        crypto::sign::verify_ed25519_raw(&vk,transcript.as_bytes(),&sig).map_err(|_| fail())?;
        let saved = conn.execute(
            "INSERT INTO linked_prekeys(public_id,device_id,pk,expires_at,proof) VALUES(?1,?2,?3,?4,?5)
             ON CONFLICT(public_id,device_id) DO UPDATE SET pk=excluded.pk,expires_at=excluded.expires_at,proof=excluded.proof
             WHERE excluded.expires_at>linked_prekeys.expires_at OR (excluded.expires_at=linked_prekeys.expires_at AND excluded.pk=linked_prekeys.pk)",
            params![req.public_id,req.device_id,req.pk,req.expires_at,req.proof]
        )?;
        if saved == 0 { return Err(AppError::Conflict("stale_prekey".into())); }
        Ok(())
    })?;
    Ok(Json(json!({"status":"saved"})))
}

pub async fn linked_key(
    State(state): State<AppState>, Path((id,device)): Path<(String,String)>,
) -> Result<Json<Value>, AppError> {
    state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT pk,expires_at,proof FROM linked_prekeys JOIN devices USING(public_id,device_id)
             JOIN accounts USING(public_id) WHERE public_id=?1 AND device_id=?2 AND role!='master'
             AND revoked=0 AND status!='burned' AND expires_at>?3 AND (session_expires_at=0 OR session_expires_at>?3)",
            params![id,device,now_unix()],
            |r| Ok(Json(json!({"pk":r.get::<_,String>(0)?, "expiresAt":r.get::<_,i64>(1)?, "proof":r.get::<_,String>(2)?})))
        ).optional()?.ok_or_else(|| AppError::NotFound("signed_prekey_unavailable".into()))
    })
}
