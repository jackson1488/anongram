use std::path::PathBuf;

use axum::{
    extract::{Path, State},
    Json,
};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use identity::passport::Passport;
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};

use crate::crypto_auth::{
    decode_master_vk, normalize_hex_id, random_hex, resolve_signature_fields,
    validate_ed25519_pk_hex, validate_session_id, verify_device_ed25519_action,
    verify_hybrid_auth_signature, SignatureDto,
};
use crate::db::{now_unix, Db};
use crate::error::AppError;
use crate::handlers::auth_accounts::{build_effective_device_policy, sync_passport_devices_tx};
use crate::state::AppState;

const LINK_SESSION_TTL_SECS: i64 = 180;
const MAX_ARCHIVE_BYTES: usize = 25 * 1024 * 1024;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceLinkInitRequest {
    pub ephemeral_kem_pk_b64: String,
    pub device_name: Option<String>,
    pub platform: Option<String>,
    pub app_version: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceLinkApproveRequest {
    pub session_id: String,
    pub public_id: String,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
    #[serde(alias = "blobBase64", default)]
    pub passport_blob_base64: Option<String>,
    #[serde(default)]
    pub approver_device_id_hex: Option<String>,
    #[serde(default)]
    pub approver_ed25519_hex: Option<String>,
    pub new_device_id_hex: String,
    pub new_device_pk_hex: String,
    pub new_device_name: Option<String>,
    pub platform: Option<String>,
    pub app_version: Option<String>,
    pub accept_secret_chats: Option<bool>,
    pub accept_calls: Option<bool>,
    pub encrypted_archive_b64: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceLinkAckRequest {
    pub session_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceRevokeRequest {
    pub public_id: String,
    pub revoked_device_id_hex: String,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
    #[serde(alias = "blobBase64")]
    pub passport_blob_base64: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceCapabilitiesRequest {
    pub public_id: String,
    pub device_id_hex: String,
    pub accept_secret_chats: bool,
    pub accept_calls: bool,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceRevokeOthersRequest {
    pub public_id: String,
    pub keep_device_id_hex: String,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
    #[serde(alias = "blobBase64")]
    pub passport_blob_base64: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionTtlRequest {
    pub public_id: String,
    pub ttl_secs: i64,
    pub nonce: String,
    pub signature: Option<SignatureDto>,
    pub ed25519_hex: Option<String>,
    pub mldsa_base64: Option<String>,
}

fn infer_platform(raw: Option<&str>, device_name: &str) -> String {
    if let Some(p) = raw.map(str::trim).filter(|s| !s.is_empty()) {
        return p.to_ascii_lowercase();
    }
    let lower = device_name.to_ascii_lowercase();
    if lower.contains("firefox") {
        "firefox".to_string()
    } else if lower.contains("chrome") || lower.contains("chromium") {
        "chrome".to_string()
    } else if lower.contains("iphone") || lower.contains("ipad") || lower.contains("ios") {
        "ios".to_string()
    } else if lower.contains("mac") || lower.contains("darwin") {
        "macos".to_string()
    } else if lower.contains("windows") {
        "windows".to_string()
    } else if lower.contains("linux") {
        "linux".to_string()
    } else if lower.contains("web") || lower.contains("browser") {
        "web".to_string()
    } else if lower.contains("desktop") {
        "desktop".to_string()
    } else {
        "android".to_string()
    }
}

/// `POST /api/v1/device-link/init`
pub async fn init_device_link(
    State(state): State<AppState>,
    Json(req): Json<DeviceLinkInitRequest>,
) -> Result<Json<Value>, AppError> {
    let kem_pk_b64 = req.ephemeral_kem_pk_b64.trim();
    let kem_bytes = BASE64
        .decode(kem_pk_b64)
        .map_err(|_| AppError::BadRequest("invalid_ephemeral_kem_pk_b64".to_string()))?;
    if kem_bytes.is_empty() {
        return Err(AppError::BadRequest("empty_ephemeral_kem_pk".to_string()));
    }

    let digest = Sha256::digest(&kem_bytes);
    let fingerprint_hex = hex::encode(&digest[..8]); // 16 hex chars
    let session_id = random_hex(16); // 32 hex chars
    let device_name = req
        .device_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("New Device")
        .to_string();
    let platform = infer_platform(req.platform.as_deref(), &device_name);
    let app_version = req
        .app_version
        .as_deref()
        .map(str::trim)
        .unwrap_or("")
        .to_string();
    let expires_at = now_unix() + LINK_SESSION_TTL_SECS;

    state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO device_link_sessions(
                session_id, ephemeral_kem_pk_b64, fingerprint_hex, device_name,
                platform, app_version, status, public_id, device_id_hex, transfer_path, expires_at
             ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, 'pending', NULL, NULL, NULL, ?7)",
            params![
                session_id,
                kem_pk_b64,
                fingerprint_hex,
                device_name,
                platform,
                app_version,
                expires_at
            ],
        )?;
        Ok(())
    })?;

    let qr_uri = format!("anongram://link?sid={session_id}&fp={fingerprint_hex}");
    Ok(Json(json!({
        "sessionId": session_id,
        "qrUri": qr_uri,
        "fingerprintHex": fingerprint_hex,
        "platform": platform,
        "appVersion": app_version,
        "expiresAt": expires_at
    })))
}

/// `GET /api/v1/device-link/session/:sessionId`
pub async fn get_device_link_session(
    State(state): State<AppState>,
    Path(raw_sid): Path<String>,
) -> Result<Json<Value>, AppError> {
    let session_id = validate_session_id(&raw_sid)?;
    let now = now_unix();

    let row = state.db.with_conn(|conn| {
        let res: Option<(String, String, String, String, String, String, i64)> = conn
            .query_row(
                "SELECT ephemeral_kem_pk_b64, fingerprint_hex, device_name, platform, app_version, status, expires_at
                 FROM device_link_sessions WHERE session_id = ?1",
                params![session_id],
                |r| {
                    Ok((
                        r.get(0)?,
                        r.get(1)?,
                        r.get(2)?,
                        r.get(3)?,
                        r.get(4)?,
                        r.get(5)?,
                        r.get(6)?,
                    ))
                },
            )
            .optional()?;
        Ok(res)
    })?;

    match row {
        None => Err(AppError::NotFound("session_not_found".to_string())),
        Some((kem_pk, fp, device_name, platform, app_version, status, expires_at)) => {
            let effective_status = if status == "pending" && expires_at < now {
                "expired".to_string()
            } else {
                status
            };
            Ok(Json(json!({
                "sessionId": session_id,
                "status": effective_status,
                "ephemeralKemPkB64": kem_pk,
                "fingerprintHex": fp,
                "deviceName": device_name,
                "platform": platform,
                "appVersion": app_version,
                "expiresAt": expires_at
            })))
        }
    }
}

/// `POST /api/v1/device-link/approve`
pub async fn approve_device_link(
    State(state): State<AppState>,
    Json(req): Json<DeviceLinkApproveRequest>,
) -> Result<Json<Value>, AppError> {
    let session_id = validate_session_id(&req.session_id)?;
    let public_id = normalize_hex_id(&req.public_id);
    let new_device_id = normalize_hex_id(&req.new_device_id_hex);
    if new_device_id.is_empty() || !new_device_id.chars().all(|c| c.is_ascii_hexdigit()) {
        return Err(AppError::BadRequest("invalid_new_device_id_hex".to_string()));
    }
    let new_device_pk = validate_ed25519_pk_hex(&req.new_device_pk_hex)?;

    let archive_bytes = BASE64
        .decode(req.encrypted_archive_b64.trim())
        .map_err(|_| AppError::BadRequest("invalid_encrypted_archive_b64".to_string()))?;
    if archive_bytes.len() > MAX_ARCHIVE_BYTES {
        return Err(AppError::PayloadTooLarge(
            "encrypted_archive_exceeds_25mb".to_string(),
        ));
    }

    let now = now_unix();
    let approver_device_id = req
        .approver_device_id_hex
        .as_deref()
        .map(normalize_hex_id)
        .filter(|s| !s.is_empty());

    // Delegated path: non-master device B with `can_manage_devices = 1` approves C (depth-1, C gets can_manage_devices = 0).
    if let Some(approver_id) = approver_device_id {
        let approver_sig_hex = req
            .approver_ed25519_hex
            .as_deref()
            .or(req.ed25519_hex.as_deref())
            .or_else(|| req.signature.as_ref().map(|s| s.ed25519_hex.as_str()))
            .unwrap_or("")
            .trim();
        if approver_sig_hex.is_empty() {
            return Err(AppError::BadRequest("missing_approver_signature".to_string()));
        }

        let (session_device_name, session_platform, session_app_version, approver_pk_hex, cur_passport_ver) =
            state.db.with_conn(|conn| {
                let sess: Option<(String, String, String, String, i64)> = conn
                    .query_row(
                        "SELECT status, device_name, platform, app_version, expires_at
                         FROM device_link_sessions WHERE session_id = ?1",
                        params![session_id],
                        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
                    )
                    .optional()?;
                let (sess_status, sess_dev_name, sess_platform, sess_app_ver, expires_at) =
                    sess.ok_or_else(|| AppError::NotFound("session_not_found".to_string()))?;
                if sess_status != "pending" {
                    return Err(AppError::Conflict("session_already_processed".to_string()));
                }
                if expires_at < now {
                    return Err(AppError::Gone("session_expired".to_string()));
                }

                let meta = Db::get_account_status_and_keys(conn, &public_id)?
                    .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
                if meta.status == "burned" {
                    return Err(AppError::Gone("account_burned".to_string()));
                }

                let approver_row: Option<(String, String, i64, i64)> = conn
                    .query_row(
                        "SELECT device_pk_hex, role, revoked, can_manage_devices
                         FROM devices WHERE public_id = ?1 AND device_id = ?2",
                        params![public_id, approver_id],
                        |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                    )
                    .optional()?;
                let Some((pk_hex, role, revoked, can_manage)) = approver_row else {
                    return Err(AppError::Unauthorized("approver_device_not_found".to_string()));
                };
                if revoked != 0 {
                    return Err(AppError::Unauthorized("approver_device_revoked".to_string()));
                }
                if !role.eq_ignore_ascii_case("master") && can_manage == 0 {
                    return Err(AppError::Forbidden("delegated_linking_not_permitted".to_string()));
                }
                Ok((sess_dev_name, sess_platform, sess_app_ver, pk_hex, meta.passport_version))
            })?;

        state.db.consume_challenge(
            req.nonce.trim(),
            &public_id,
            "approve_link_delegated",
            now,
        )?;
        let extra = format!("{session_id}|{new_device_id}|{new_device_pk}");
        verify_device_ed25519_action(
            &approver_pk_hex,
            "approve_link_delegated",
            &public_id,
            req.nonce.trim(),
            &extra,
            approver_sig_hex,
        )?;

        tokio::fs::create_dir_all(&state.transfers_dir)
            .await
            .map_err(|e| AppError::internal(format!("create_transfers_dir: {e}")))?;
        let transfer_path: PathBuf = state.transfers_dir.join(format!("{session_id}.bin"));
        tokio::fs::write(&transfer_path, &archive_bytes)
            .await
            .map_err(|e| AppError::internal(format!("write_transfer_bin: {e}")))?;
        let transfer_path_str = transfer_path.to_string_lossy().to_string();

        let final_device_name = req
            .new_device_name
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(&session_device_name)
            .to_string();
        let final_platform = infer_platform(
            req.platform.as_deref().or(Some(session_platform.as_str())),
            &final_device_name,
        );
        let final_app_version = req
            .app_version
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(session_app_version.as_str())
            .to_string();
        let accept_secret_chats = req.accept_secret_chats.unwrap_or(true) as i64;
        let accept_calls = req.accept_calls.unwrap_or(true) as i64;

        let db_res = state.db.with_conn(|conn| {
            let tx = conn.transaction()?;
            let updated = tx.execute(
                "UPDATE device_link_sessions
                 SET status = 'approved', public_id = ?1, device_id_hex = ?2, transfer_path = ?3
                 WHERE session_id = ?4 AND status = 'pending'",
                params![public_id, new_device_id, transfer_path_str, session_id],
            )?;
            if updated == 0 {
                return Err(AppError::Conflict("session_already_processed".to_string()));
            }
            tx.execute(
                "INSERT INTO devices(
                    public_id, device_id, device_pk_hex, device_name, role, revoked,
                    added_at, last_seen_at, platform, app_version, accept_secret_chats, accept_calls,
                    can_send, can_delete_everyone, can_manage_devices, can_manage_explicit,
                    added_by_device_id, revoked_at
                 )
                 VALUES(?1, ?2, ?3, ?4, 'linked', 0, ?5, ?5, ?6, ?7, ?8, ?9, 1, 1, 0, 0, ?10, 0)
                 ON CONFLICT(public_id, device_id) DO UPDATE SET
                    device_pk_hex = excluded.device_pk_hex,
                    device_name = excluded.device_name,
                    revoked = 0,
                    revoked_at = 0,
                    added_at = excluded.added_at,
                    last_seen_at = excluded.last_seen_at,
                    platform = excluded.platform,
                    app_version = excluded.app_version,
                    accept_secret_chats = excluded.accept_secret_chats,
                    accept_calls = excluded.accept_calls,
                    can_manage_devices = 0,
                    can_manage_explicit = 0,
                    added_by_device_id = excluded.added_by_device_id",
                params![
                    public_id,
                    new_device_id,
                    new_device_pk,
                    final_device_name,
                    now,
                    final_platform,
                    final_app_version,
                    accept_secret_chats,
                    accept_calls,
                    approver_id
                ],
            )?;
            tx.commit()?;
            Ok(())
        });

        if let Err(err) = db_res {
            let _ = tokio::fs::remove_file(&transfer_path).await;
            return Err(err);
        }

        let ws_notice = json!({
            "type": "device_link_approved",
            "sessionId": session_id,
            "publicId": public_id,
            "deviceIdHex": new_device_id
        })
        .to_string();
        state.ws_hub.notify_link_session(&session_id, &ws_notice);

        return Ok(Json(json!({
            "status": "approved",
            "sessionId": session_id,
            "publicId": public_id,
            "deviceIdHex": new_device_id,
            "delegatedBy": approver_id,
            "passportVersion": cur_passport_ver
        })));
    }

    // Master path: full Passport update with hybrid Ed25519 + ML-DSA-87 signature.
    let (ed_hex, ml_b64) =
        resolve_signature_fields(&req.signature, &req.ed25519_hex, &req.mldsa_base64)?;

    let passport_b64_trimmed = req
        .passport_blob_base64
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| AppError::BadRequest("missing_passport_blob".to_string()))?;

    let passport_bytes = BASE64
        .decode(passport_b64_trimmed)
        .map_err(|_| AppError::BadRequest("invalid_passport_base64".to_string()))?;
    let passport = Passport::from_bytes(&passport_bytes)
        .map_err(|_| AppError::BadRequest("invalid_passport_blob".to_string()))?;
    if passport.public_id() != public_id {
        return Err(AppError::BadRequest("public_id_mismatch".to_string()));
    }

    // Verify session state and account state before consuming challenge
    let (session_device_name, session_platform, session_app_version, master_vk, new_version) =
        state.db.with_conn(|conn| {
            let sess: Option<(String, String, String, String, i64)> = conn
                .query_row(
                    "SELECT status, device_name, platform, app_version, expires_at
                     FROM device_link_sessions WHERE session_id = ?1",
                    params![session_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
                )
                .optional()?;
            let (sess_status, sess_dev_name, sess_platform, sess_app_ver, expires_at) =
                sess.ok_or_else(|| AppError::NotFound("session_not_found".to_string()))?;
            if sess_status != "pending" {
                return Err(AppError::Conflict("session_already_processed".to_string()));
            }
            if expires_at < now {
                return Err(AppError::Gone("session_expired".to_string()));
            }

            let meta = Db::get_account_status_and_keys(conn, &public_id)?
                .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
            if meta.status == "burned" {
                return Err(AppError::Gone("account_burned".to_string()));
            }

            let new_ver = passport.version() as i64;
            if new_ver <= meta.passport_version {
                return Err(AppError::Conflict(
                    "version_rollback_or_downgrade_rejected".to_string(),
                ));
            }

            let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
            if passport.body().master != master_vk {
                return Err(AppError::Unauthorized("master_key_mismatch".to_string()));
            }

            Ok((sess_dev_name, sess_platform, sess_app_ver, master_vk, new_ver))
        })?;

    let extra = new_version.to_string();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "update_passport", now)?;

    verify_hybrid_auth_signature(
        &master_vk,
        "update_passport",
        &public_id,
        req.nonce.trim(),
        &extra,
        ed_hex,
        ml_b64,
    )?;

    tokio::fs::create_dir_all(&state.transfers_dir)
        .await
        .map_err(|e| AppError::internal(format!("create_transfers_dir: {e}")))?;
    let transfer_path: PathBuf = state.transfers_dir.join(format!("{session_id}.bin"));
    tokio::fs::write(&transfer_path, &archive_bytes)
        .await
        .map_err(|e| AppError::internal(format!("write_transfer_bin: {e}")))?;
    let transfer_path_str = transfer_path.to_string_lossy().to_string();

    let final_device_name = req
        .new_device_name
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&session_device_name)
        .to_string();
    let final_platform = infer_platform(
        req.platform.as_deref().or(Some(session_platform.as_str())),
        &final_device_name,
    );
    let final_app_version = req
        .app_version
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(session_app_version.as_str())
        .to_string();
    let accept_secret_chats = req.accept_secret_chats.unwrap_or(true) as i64;
    let accept_calls = req.accept_calls.unwrap_or(true) as i64;

    let db_res = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;

        let updated = tx.execute(
            "UPDATE device_link_sessions
             SET status = 'approved', public_id = ?1, device_id_hex = ?2, transfer_path = ?3
             WHERE session_id = ?4 AND status = 'pending'",
            params![public_id, new_device_id, transfer_path_str, session_id],
        )?;
        if updated == 0 {
            return Err(AppError::Conflict("session_already_processed".to_string()));
        }

        tx.execute(
            "UPDATE accounts
             SET passport_version = ?1, passport_blob_b64 = ?2, updated_at = ?3
             WHERE public_id = ?4",
            params![
                new_version,
                passport_b64_trimmed,
                now,
                public_id
            ],
        )?;

        sync_passport_devices_tx(&tx, &public_id, &passport, now)?;

        tx.execute(
            "INSERT INTO devices(
                public_id, device_id, device_pk_hex, device_name, role, revoked,
                added_at, last_seen_at, platform, app_version, accept_secret_chats, accept_calls,
                can_send, can_delete_everyone, can_manage_devices, can_manage_explicit, revoked_at
             )
             VALUES(?1, ?2, ?3, ?4, 'linked', 0, ?5, ?5, ?6, ?7, ?8, ?9, 1, 1, 0, 0, 0)
             ON CONFLICT(public_id, device_id) DO UPDATE SET
                device_pk_hex = excluded.device_pk_hex,
                device_name = excluded.device_name,
                revoked = 0,
                revoked_at = 0,
                added_at = excluded.added_at,
                last_seen_at = excluded.last_seen_at,
                platform = excluded.platform,
                app_version = excluded.app_version,
                accept_secret_chats = excluded.accept_secret_chats,
                accept_calls = excluded.accept_calls,
                can_manage_devices = 0,
                can_manage_explicit = 0",
            params![
                public_id,
                new_device_id,
                new_device_pk,
                final_device_name,
                now,
                final_platform,
                final_app_version,
                accept_secret_chats,
                accept_calls
            ],
        )?;

        let groups = crate::handlers::groups::apply_passport_to_rosters(&tx, &public_id, &passport, now)?;
        tx.commit()?;
        Ok(groups)
    });

    let roster_changes = match db_res {
        Ok(groups) => groups,
        Err(err) => {
            let _ = tokio::fs::remove_file(&transfer_path).await;
            return Err(err);
        }
    };
    crate::handlers::groups::broadcast_roster_changes(&state, &roster_changes);

    let ws_notice = json!({
        "type": "device_link_approved",
        "sessionId": session_id,
        "publicId": public_id,
        "deviceIdHex": new_device_id
    })
    .to_string();
    state.ws_hub.notify_link_session(&session_id, &ws_notice);

    Ok(Json(json!({
        "status": "approved",
        "sessionId": session_id,
        "publicId": public_id,
        "deviceIdHex": new_device_id,
        "passportVersion": new_version
    })))
}

/// `GET /api/v1/device-link/poll/:sessionId`
pub async fn poll_device_link(
    State(state): State<AppState>,
    Path(raw_sid): Path<String>,
) -> Result<Json<Value>, AppError> {
    let session_id = validate_session_id(&raw_sid)?;
    let now = now_unix();

    struct PollRow {
        status: String,
        public_id: Option<String>,
        device_id_hex: Option<String>,
        transfer_path: Option<String>,
        expires_at: i64,
    }

    let row = state.db.with_conn(|conn| {
        let res: Option<PollRow> = conn
            .query_row(
                "SELECT status, public_id, device_id_hex, transfer_path, expires_at
                 FROM device_link_sessions WHERE session_id = ?1",
                params![session_id],
                |r| {
                    Ok(PollRow {
                        status: r.get(0)?,
                        public_id: r.get(1)?,
                        device_id_hex: r.get(2)?,
                        transfer_path: r.get(3)?,
                        expires_at: r.get(4)?,
                    })
                },
            )
            .optional()?;
        Ok(res)
    })?;

    let row = row.ok_or_else(|| AppError::NotFound("session_not_found".to_string()))?;

    if row.status == "pending" && row.expires_at < now {
        return Ok(Json(json!({
            "status": "expired",
            "publicId": null,
            "deviceIdHex": null,
            "passportBlobBase64": null,
            "encryptedArchiveB64": null
        })));
    }

    if row.status != "approved" {
        return Ok(Json(json!({
            "status": row.status,
            "publicId": null,
            "deviceIdHex": null,
            "passportBlobBase64": null,
            "encryptedArchiveB64": null
        })));
    }

    let public_id = row
        .public_id
        .ok_or_else(|| AppError::Internal("approved_session_missing_public_id".to_string()))?;
    let device_id_hex = row
        .device_id_hex
        .ok_or_else(|| AppError::Internal("approved_session_missing_device_id".to_string()))?;

    let passport_blob_b64: String = state.db.with_conn(|conn| {
        let res: Option<(String, String)> = conn
            .query_row(
                "SELECT status, passport_blob_b64 FROM accounts WHERE public_id = ?1",
                params![public_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        match res {
            None => Err(AppError::NotFound("account_not_found".to_string())),
            Some((st, _)) if st == "burned" => Err(AppError::Gone("account_burned".to_string())),
            Some((_, blob)) => Ok(blob),
        }
    })?;

    let bin_path = row
        .transfer_path
        .map(PathBuf::from)
        .unwrap_or_else(|| state.transfers_dir.join(format!("{session_id}.bin")));
    let archive_bytes = tokio::fs::read(&bin_path)
        .await
        .map_err(|_| AppError::Gone("transfer_archive_not_found".to_string()))?;
    let archive_b64 = BASE64.encode(archive_bytes);

    Ok(Json(json!({
        "status": "approved",
        "publicId": public_id,
        "deviceIdHex": device_id_hex,
        "passportBlobBase64": passport_blob_b64,
        "encryptedArchiveB64": archive_b64
    })))
}

/// `POST /api/v1/device-link/ack`
pub async fn ack_device_link(
    State(state): State<AppState>,
    Json(req): Json<DeviceLinkAckRequest>,
) -> Result<Json<Value>, AppError> {
    let session_id = validate_session_id(&req.session_id)?;

    let (transfer_path_opt, chunk_paths) = state.db.with_conn(|conn| {
        let p: Option<Option<String>> = conn
            .query_row(
                "SELECT transfer_path FROM device_link_sessions WHERE session_id = ?1",
                params![session_id],
                |r| r.get(0),
            )
            .optional()?;
        let mut cstmt = conn.prepare(
            "SELECT chunk_path FROM device_link_chunks WHERE session_id = ?1",
        )?;
        let chunk_paths: Vec<String> = cstmt
            .query_map(params![session_id], |r| r.get(0))?
            .collect::<Result<Vec<_>, _>>()?;
        drop(cstmt);
        let _ = conn.execute(
            "DELETE FROM device_link_chunks WHERE session_id = ?1",
            params![session_id],
        );
        conn.execute(
            "DELETE FROM device_link_sessions WHERE session_id = ?1",
            params![session_id],
        )?;
        Ok((p.flatten(), chunk_paths))
    })?;

    let bin_path = transfer_path_opt
        .map(PathBuf::from)
        .unwrap_or_else(|| state.transfers_dir.join(format!("{session_id}.bin")));
    if tokio::fs::try_exists(&bin_path).await.unwrap_or(false) {
        let _ = tokio::fs::remove_file(&bin_path).await;
    }
    for cp in chunk_paths {
        if !cp.is_empty() {
            let _ = tokio::fs::remove_file(&cp).await;
        }
    }

    Ok(Json(json!({ "status": "acked" })))
}

/// `POST /api/v1/device/revoke`
pub async fn revoke_device(
    State(state): State<AppState>,
    Json(req): Json<DeviceRevokeRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let revoked_device_id = normalize_hex_id(&req.revoked_device_id_hex);
    if revoked_device_id.is_empty() {
        return Err(AppError::BadRequest("missing_revoked_device_id".to_string()));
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

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;

    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let new_version = passport.version() as i64;
    if new_version <= meta.passport_version {
        return Err(AppError::Conflict(
            "version_rollback_or_downgrade_rejected".to_string(),
        ));
    }

    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    if passport.body().master != master_vk {
        return Err(AppError::Unauthorized("master_key_mismatch".to_string()));
    }

    let now = now_unix();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "device_revoke", now)?;

    verify_hybrid_auth_signature(
        &master_vk,
        "device_revoke",
        &public_id,
        req.nonce.trim(),
        &revoked_device_id,
        ed_hex,
        ml_b64,
    )?;

    let (extra_revoked, roster_changes) = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;

        let target_role: Option<String> = tx
            .query_row(
                "SELECT role FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![public_id, revoked_device_id],
                |r| r.get(0),
            )
            .optional()?;
        if target_role.as_deref() == Some("master") {
            return Err(AppError::BadRequest("cannot_revoke_master_device".to_string()));
        }

        tx.execute(
            "UPDATE accounts
             SET passport_version = ?1, passport_blob_b64 = ?2, updated_at = ?3
             WHERE public_id = ?4",
            params![
                new_version,
                req.passport_blob_base64.trim(),
                now,
                public_id
            ],
        )?;

        tx.execute(
            "INSERT INTO devices(
                public_id, device_id, device_pk_hex, device_name, role, revoked,
                added_at, last_seen_at, platform, app_version, accept_secret_chats, accept_calls,
                can_manage_devices, revoked_at
             ) VALUES(?1, ?2, '', 'Revoked Device', 'linked', 1, ?3, ?3, 'android', '', 1, 0, 0, ?3)
             ON CONFLICT(public_id, device_id) DO UPDATE SET
                revoked = 1,
                revoked_at = CASE WHEN devices.revoked_at > 0 THEN devices.revoked_at ELSE excluded.revoked_at END,
                last_seen_at = excluded.last_seen_at",
            params![public_id, revoked_device_id, now],
        )?;

        let passport_revoked = sync_passport_devices_tx(&tx, &public_id, &passport, now)?;
        let groups = crate::handlers::groups::apply_passport_to_rosters(&tx, &public_id, &passport, now)?;
        tx.commit()?;
        Ok((passport_revoked, groups))
    })?;

    let notice = json!({
        "type": "device_revoked",
        "deviceId": revoked_device_id
    })
    .to_string();
    state
        .ws_hub
        .disconnect_device(&public_id, &revoked_device_id, Some(&notice));

    for other_revoked in extra_revoked {
        if other_revoked != revoked_device_id {
            let msg = json!({
                "type": "device_revoked",
                "deviceId": other_revoked
            })
            .to_string();
            state
                .ws_hub
                .disconnect_device(&public_id, &other_revoked, Some(&msg));
        }
    }
    crate::handlers::groups::broadcast_roster_changes(&state, &roster_changes);

    Ok(Json(json!({
        "status": "revoked",
        "publicId": public_id,
        "revokedDeviceIdHex": revoked_device_id,
        "passportVersion": new_version
    })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceSelfLogoutRequest {
    pub public_id: String,
    pub device_id_hex: String,
    pub nonce: String,
    pub ed25519_hex: String,
}

/// `POST /api/v1/device/self-logout`
/// Voluntary logout by a linked (non-master) device signed with its own Ed25519 DeviceKey.
/// Immediately marks the device revoked (`revoked = 1, revoked_at = now`) so Master sees it
/// move from Active Sessions to Session History right away.
pub async fn device_self_logout(
    State(state): State<AppState>,
    Json(req): Json<DeviceSelfLogoutRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let device_id = normalize_hex_id(&req.device_id_hex);
    if public_id.is_empty() || device_id.is_empty() {
        return Err(AppError::BadRequest("invalid_ids".to_string()));
    }
    let now = now_unix();
    let (role, device_pk_hex) = state.db.with_conn(|conn| {
        let row: Option<(String, String)> = conn
            .query_row(
                "SELECT role, device_pk_hex FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![public_id, device_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        row.ok_or_else(|| AppError::NotFound("device_not_found".to_string()))
    })?;
    if role.eq_ignore_ascii_case("master") {
        return Err(AppError::BadRequest("cannot_self_logout_master".to_string()));
    }
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "device_self_logout", now)?;
    verify_device_ed25519_action(
        &device_pk_hex,
        "device_self_logout",
        &public_id,
        req.nonce.trim(),
        &device_id,
        req.ed25519_hex.trim(),
    )?;

    state.db.with_conn(|conn| {
        conn.execute(
            "UPDATE devices
             SET revoked = 1,
                 revoked_at = CASE WHEN revoked_at > 0 THEN revoked_at ELSE ?3 END,
                 session_expires_at = 0
             WHERE public_id = ?1 AND device_id = ?2 AND LOWER(role) != 'master'",
            params![public_id, device_id, now],
        )?;
        conn.execute(
            "DELETE FROM offline_envelopes WHERE recipient_id = ?1 AND target_device_id = ?2",
            params![public_id, device_id],
        )?;
        Ok(())
    })?;

    let notice = json!({
        "type": "device_revoked",
        "publicId": public_id,
        "deviceId": device_id
    })
    .to_string();
    state.ws_hub.send_to_device(&public_id, &device_id, &notice);

    Ok(Json(json!({
        "status": "logged_out",
        "deviceIdHex": device_id,
        "revokedAt": now
    })))
}

/// `POST /api/v1/device-link/reject`
/// Immediately cleans up a pending QR device link session if declined by user.
pub async fn reject_device_link(
    State(state): State<AppState>,
    Json(req): Json<DeviceLinkAckRequest>,
) -> Result<Json<Value>, AppError> {
    let session_id = validate_session_id(&req.session_id)?;

    let transfer_path_opt = state.db.with_conn(|conn| {
        let p: Option<Option<String>> = conn
            .query_row(
                "SELECT transfer_path FROM device_link_sessions WHERE session_id = ?1",
                params![session_id],
                |r| r.get(0),
            )
            .optional()?;
        conn.execute(
            "DELETE FROM device_link_sessions WHERE session_id = ?1",
            params![session_id],
        )?;
        Ok(p.flatten())
    })?;

    if let Some(p) = transfer_path_opt {
        if !p.is_empty() && tokio::fs::try_exists(&p).await.unwrap_or(false) {
            let _ = tokio::fs::remove_file(&p).await;
        }
    }

    let ws_notice = json!({
        "type": "device_link_rejected",
        "sessionId": session_id
    })
    .to_string();
    state.ws_hub.notify_link_session(&session_id, &ws_notice);

    Ok(Json(json!({ "status": "rejected" })))
}

/// `GET /api/v1/account/:publicId/devices`
/// Lists active (non-revoked) devices and account auto-terminate TTL.
/// `GET /api/v1/account/:publicId/devices`
/// - Owner-signed requests (`X-AnonGram-*` over `devices_list|<publicId>`) receive full device
///   metadata, policies, TTL, and `revokedDevices`.
/// - Unauthenticated / stranger requests (used by peers for E2EE multi-device fan-out) receive
///   ONLY anonymous active crypto keys (`deviceIdHex`, `devicePkHex`) — zero model names,
///   platforms, timestamps, policies, or revoked history!
pub async fn get_account_devices(
    State(state): State<AppState>,
    Path(raw_public_id): Path<String>,
    headers: axum::http::HeaderMap,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&raw_public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }

    let verified_caller = crate::crypto_auth::verify_optional_signed_read_headers(
        &state.db,
        &headers,
        "devices_list",
        &public_id,
    )
    .ok()
    .flatten();
    let is_owner = verified_caller
        .as_ref()
        .map(|(pid, _)| pid == &public_id)
        .unwrap_or(false);

    let (ttl_secs, avatar_spec, avatar_updated_at, devices, revoked_devices) = state.db.with_conn(|conn| {
        let acct: Option<(String, i64, String, i64)> = conn
            .query_row(
                "SELECT status, session_auto_terminate_secs, avatar_spec, avatar_updated_at FROM accounts WHERE public_id = ?1",
                params![public_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .optional()?;
        let (status, ttl, av_spec, av_ts) = acct.ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
        if status == "burned" {
            return Err(AppError::Gone("account_burned".to_string()));
        }

        // Автоматически переводим устройства с истёкшим индивидуальным таймером в отозванные
        let now_ts = now_unix();
        let _ = conn.execute(
            "UPDATE devices
             SET revoked = 1, revoked_at = CASE WHEN revoked_at > 0 THEN revoked_at ELSE ?2 END
             WHERE public_id = ?1 AND LOWER(role) != 'master' AND revoked = 0 AND session_expires_at > 0 AND session_expires_at <= ?2",
            params![public_id, now_ts],
        );

        let mut stmt = conn.prepare(
            "SELECT device_id, device_pk_hex, device_name, role, revoked,
                    added_at, last_seen_at, platform, app_version,
                    accept_secret_chats, accept_calls,
                    can_send, can_delete_everyone, can_manage_devices, added_by_device_id, revoked_at, policy_json
             FROM devices
             WHERE public_id = ?1 AND revoked = 0
             ORDER BY CASE WHEN role = 'master' THEN 0 ELSE 1 END ASC, last_seen_at DESC",
        )?;
        let rows = stmt
            .query_map(params![public_id], |r| {
                let role: String = r.get(3)?;
                let is_master = role == "master";
                let added_at = r.get::<_, i64>(5).unwrap_or(0);
                let last_seen = r.get::<_, i64>(6).unwrap_or(0);
                let accept_calls = r.get::<_, i64>(10).unwrap_or(1) != 0;
                let can_send = r.get::<_, i64>(11).unwrap_or(1) != 0;
                let can_delete_everyone = r.get::<_, i64>(12).unwrap_or(1) != 0;
                let can_manage_devices = if is_master {
                    true
                } else {
                    r.get::<_, i64>(13).unwrap_or(0) != 0
                };
                let raw_policy_json = r.get::<_, String>(16).unwrap_or_else(|_| "{}".to_string());
                let effective_policy = build_effective_device_policy(
                    &role,
                    can_manage_devices,
                    accept_calls,
                    can_send,
                    can_delete_everyone,
                    &raw_policy_json,
                );
                Ok(json!({
                    "deviceIdHex": r.get::<_, String>(0)?,
                    "devicePkHex": r.get::<_, String>(1)?,
                    "deviceName": r.get::<_, String>(2)?,
                    "role": role,
                    "revoked": r.get::<_, i64>(4)? != 0,
                    "addedAt": if added_at > 0 { added_at } else { last_seen },
                    "lastSeenAt": last_seen,
                    "platform": r.get::<_, String>(7)?,
                    "appVersion": r.get::<_, String>(8)?,
                    "acceptSecretChats": r.get::<_, i64>(9)? != 0,
                    "acceptCalls": accept_calls,
                    "canSend": can_send,
                    "canDeleteEveryone": can_delete_everyone,
                    "canManageDevices": can_manage_devices,
                    "addedByDeviceId": r.get::<_, String>(14).unwrap_or_default(),
                    "revokedAt": r.get::<_, i64>(15).unwrap_or(0),
                    "policyJson": effective_policy.to_string(),
                    "policy": effective_policy
                }))
            })?
            .collect::<Result<Vec<_>, _>>()?;

        let mut rev_stmt = conn.prepare(
            "SELECT device_id, device_name, platform, app_version,
                    added_at, last_seen_at, revoked_at, added_by_device_id
             FROM devices
             WHERE public_id = ?1 AND revoked = 1
             ORDER BY CASE WHEN revoked_at > 0 THEN revoked_at ELSE last_seen_at END DESC
             LIMIT 50",
        )?;
        let revoked_rows = rev_stmt
            .query_map(params![public_id], |r| {
                let added_at = r.get::<_, i64>(4).unwrap_or(0);
                let last_seen = r.get::<_, i64>(5).unwrap_or(0);
                let revoked_at = r.get::<_, i64>(6).unwrap_or(0);
                let start_ts = if added_at > 0 { added_at } else { last_seen };
                let end_ts = if revoked_at > 0 { revoked_at } else { last_seen }.max(start_ts);
                Ok(json!({
                    "deviceIdHex": r.get::<_, String>(0)?,
                    "deviceName": r.get::<_, String>(1)?,
                    "platform": r.get::<_, String>(2)?,
                    "appVersion": r.get::<_, String>(3)?,
                    "addedAt": start_ts,
                    "revokedAt": end_ts,
                    "addedByDeviceId": r.get::<_, String>(7).unwrap_or_default()
                }))
            })?
            .collect::<Result<Vec<_>, _>>()?;

        Ok((ttl, av_spec, av_ts, rows, revoked_rows))
    })?;

    if !is_owner {
        let anon_devices: Vec<Value> = devices
            .into_iter()
            .map(|d| {
                json!({
                    "deviceIdHex": d.get("deviceIdHex").and_then(Value::as_str).unwrap_or(""),
                    "devicePkHex": d.get("devicePkHex").and_then(Value::as_str).unwrap_or(""),
                    "role": d.get("role").and_then(Value::as_str).unwrap_or("linked"),
                    "revoked": false
                })
            })
            .collect();
        return Ok(Json(json!({
            "publicId": public_id,
            "devices": anon_devices,
            "revokedDevices": []
        })));
    }

    Ok(Json(json!({
        "publicId": public_id,
        "sessionAutoTerminateSecs": ttl_secs,
        "avatarSpec": avatar_spec,
        "avatarUpdatedAt": avatar_updated_at,
        "devices": devices,
        "revokedDevices": revoked_devices
    })))
}

/// `POST /api/v1/device/capabilities`
pub async fn update_device_capabilities(
    State(state): State<AppState>,
    Json(req): Json<DeviceCapabilitiesRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let device_id = normalize_hex_id(&req.device_id_hex);
    if device_id.is_empty() {
        return Err(AppError::BadRequest("missing_device_id".to_string()));
    }
    let (ed_hex, ml_b64) =
        resolve_signature_fields(&req.signature, &req.ed25519_hex, &req.mldsa_base64)?;

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    let now = now_unix();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "device_cap", now)?;

    let extra = format!(
        "{}:{}:{}",
        device_id, req.accept_secret_chats as u8, req.accept_calls as u8
    );
    verify_hybrid_auth_signature(
        &master_vk,
        "device_cap",
        &public_id,
        req.nonce.trim(),
        &extra,
        ed_hex,
        ml_b64,
    )?;

    let updated_policy = state.db.with_conn(|conn| {
        let existing: Option<(String, i64, i64, i64, String)> = conn
            .query_row(
                "SELECT role, can_manage_devices, can_send, can_delete_everyone, policy_json
                 FROM devices WHERE public_id = ?1 AND device_id = ?2 AND revoked = 0",
                params![public_id, device_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)),
            )
            .optional()?;
        let Some((role, can_manage, can_send, can_del, raw_policy)) = existing else {
            return Err(AppError::NotFound("device_not_found".to_string()));
        };
        let mut pol = build_effective_device_policy(
            &role,
            can_manage != 0,
            req.accept_calls,
            can_send != 0,
            can_del != 0,
            &raw_policy,
        );
        if let Some(obj) = pol.as_object_mut() {
            obj.insert("acceptCalls".to_string(), Value::Bool(req.accept_calls));
            let prev = obj.get("policyVersion").and_then(Value::as_i64).unwrap_or(0);
            obj.insert("policyVersion".to_string(), Value::Number(((prev + 1).max(now)).into()));
        }
        let pol_str = pol.to_string();
        conn.execute(
            "UPDATE devices
             SET accept_secret_chats = ?1, accept_calls = ?2, policy_json = ?3
             WHERE public_id = ?4 AND device_id = ?5 AND revoked = 0",
            params![
                req.accept_secret_chats as i64,
                req.accept_calls as i64,
                pol_str,
                public_id,
                device_id
            ],
        )?;
        Ok(pol)
    })?;

    let ws_notice = json!({
        "type": "device_permissions_updated",
        "publicId": public_id,
        "deviceId": device_id,
        "policy": updated_policy
    })
    .to_string();
    state
        .ws_hub
        .send_to_device(&public_id, &device_id, &ws_notice);

    Ok(Json(json!({
        "status": "updated",
        "deviceIdHex": device_id,
        "acceptSecretChats": req.accept_secret_chats,
        "acceptCalls": req.accept_calls,
        "policy": updated_policy
    })))
}

/// `POST /api/v1/device/revoke-others`
pub async fn revoke_other_devices(
    State(state): State<AppState>,
    Json(req): Json<DeviceRevokeOthersRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let keep_device_id = normalize_hex_id(&req.keep_device_id_hex);
    if keep_device_id.is_empty() {
        return Err(AppError::BadRequest("missing_keep_device_id".to_string()));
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

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }
    let new_version = passport.version() as i64;
    if new_version <= meta.passport_version {
        return Err(AppError::Conflict(
            "version_rollback_or_downgrade_rejected".to_string(),
        ));
    }

    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    if passport.body().master != master_vk {
        return Err(AppError::Unauthorized("master_key_mismatch".to_string()));
    }

    let now = now_unix();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "device_revoke_others", now)?;
    verify_hybrid_auth_signature(
        &master_vk,
        "device_revoke_others",
        &public_id,
        req.nonce.trim(),
        &keep_device_id,
        ed_hex,
        ml_b64,
    )?;

    let (revoked_ids, roster_changes) = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;

        let mut stmt = tx.prepare(
            "SELECT device_id FROM devices
             WHERE public_id = ?1 AND device_id != ?2 AND role != 'master' AND revoked = 0",
        )?;
        let targets: Vec<String> = stmt
            .query_map(params![public_id, keep_device_id], |r| r.get(0))?
            .collect::<Result<Vec<_>, _>>()?;
        drop(stmt);

        tx.execute(
            "UPDATE accounts
             SET passport_version = ?1, passport_blob_b64 = ?2, updated_at = ?3
             WHERE public_id = ?4",
            params![
                new_version,
                req.passport_blob_base64.trim(),
                now,
                public_id
            ],
        )?;

        tx.execute(
            "UPDATE devices
             SET revoked = 1,
                 revoked_at = CASE WHEN revoked_at > 0 THEN revoked_at ELSE ?3 END
             WHERE public_id = ?1 AND device_id != ?2 AND role != 'master'",
            params![public_id, keep_device_id, now],
        )?;

        sync_passport_devices_tx(&tx, &public_id, &passport, now)?;
        let groups = crate::handlers::groups::apply_passport_to_rosters(&tx, &public_id, &passport, now)?;
        tx.commit()?;
        Ok((targets, groups))
    })?;

    for dev_id in &revoked_ids {
        let msg = json!({
            "type": "device_revoked",
            "deviceId": dev_id
        })
        .to_string();
        state.ws_hub.disconnect_device(&public_id, dev_id, Some(&msg));
    }
    crate::handlers::groups::broadcast_roster_changes(&state, &roster_changes);

    Ok(Json(json!({
        "status": "revoked_others",
        "revokedCount": revoked_ids.len(),
        "passportVersion": new_version
    })))
}

/// `POST /api/v1/account/session-ttl`
pub async fn update_session_ttl(
    State(state): State<AppState>,
    Json(req): Json<SessionTtlRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if !(86400..=31_536_000).contains(&req.ttl_secs) {
        return Err(AppError::BadRequest("invalid_session_ttl_range".to_string()));
    }

    let (ed_hex, ml_b64) =
        resolve_signature_fields(&req.signature, &req.ed25519_hex, &req.mldsa_base64)?;
    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    let now = now_unix();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "session_ttl", now)?;
    let extra = req.ttl_secs.to_string();
    verify_hybrid_auth_signature(
        &master_vk,
        "session_ttl",
        &public_id,
        req.nonce.trim(),
        &extra,
        ed_hex,
        ml_b64,
    )?;

    state.db.with_conn(|conn| {
        conn.execute(
            "UPDATE accounts SET session_auto_terminate_secs = ?1 WHERE public_id = ?2",
            params![req.ttl_secs, public_id],
        )?;
        Ok(())
    })?;

    Ok(Json(json!({
        "status": "updated",
        "sessionAutoTerminateSecs": req.ttl_secs
    })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UploadTransferChunkRequest {
    pub public_id: String,
    pub seq: i64,
    pub kind: String,
    pub is_final: Option<bool>,
    pub encrypted_chunk_b64: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FetchChunksQuery {
    pub after_seq: Option<i64>,
    pub limit: Option<i64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AckTransferChunksRequest {
    pub session_id: String,
    pub up_to_seq: i64,
}

const MAX_CHUNK_BYTES: usize = 6 * 1024 * 1024;
const STREAM_CHUNK_TTL_SECS: i64 = 600;

/// `POST /api/v1/device-link/chunk/:sessionId`
/// Uploads an E2EE-encrypted transfer chunk (chats/media) for progressive streaming to the linked device.
pub async fn upload_transfer_chunk(
    State(state): State<AppState>,
    Path(raw_sid): Path<String>,
    Json(req): Json<UploadTransferChunkRequest>,
) -> Result<Json<Value>, AppError> {
    let session_id = validate_session_id(&raw_sid)?;
    let public_id = normalize_hex_id(&req.public_id);
    if req.seq < 0 {
        return Err(AppError::BadRequest("invalid_chunk_seq".to_string()));
    }
    let chunk_bytes = BASE64
        .decode(req.encrypted_chunk_b64.trim())
        .map_err(|_| AppError::BadRequest("invalid_encrypted_chunk_b64".to_string()))?;
    if chunk_bytes.len() > MAX_CHUNK_BYTES {
        return Err(AppError::PayloadTooLarge("chunk_exceeds_6mb".to_string()));
    }

    let now = now_unix();
    let expires_at = now + STREAM_CHUNK_TTL_SECS;

    state.db.with_conn(|conn| {
        let sess: Option<(String, Option<String>)> = conn
            .query_row(
                "SELECT status, public_id FROM device_link_sessions WHERE session_id = ?1",
                params![session_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let (status, sess_pid) = sess.ok_or_else(|| AppError::NotFound("session_not_found".to_string()))?;
        if status != "approved" {
            return Err(AppError::Conflict("session_not_approved".to_string()));
        }
        if sess_pid.as_deref() != Some(public_id.as_str()) {
            return Err(AppError::Unauthorized("public_id_mismatch".to_string()));
        }
        Ok(())
    })?;

    tokio::fs::create_dir_all(&state.transfers_dir)
        .await
        .map_err(|e| AppError::internal(format!("create_transfers_dir: {e}")))?;
    let chunk_path = state.transfers_dir.join(format!("{session_id}_{}.chk", req.seq));
    tokio::fs::write(&chunk_path, &chunk_bytes)
        .await
        .map_err(|e| AppError::internal(format!("write_chunk_chk: {e}")))?;
    let chunk_path_str = chunk_path.to_string_lossy().to_string();
    let is_final_int = if req.is_final.unwrap_or(false) { 1i64 } else { 0i64 };
    let kind = req.kind.trim().to_string();

    state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO device_link_chunks(session_id, seq, kind, chunk_path, is_final, created_at, expires_at)
             VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(session_id, seq) DO UPDATE SET
               kind = excluded.kind,
               chunk_path = excluded.chunk_path,
               is_final = excluded.is_final,
               expires_at = excluded.expires_at",
            params![session_id, req.seq, kind, chunk_path_str, is_final_int, now, expires_at],
        )?;
        conn.execute(
            "UPDATE device_link_sessions SET expires_at = ?1 WHERE session_id = ?2 AND expires_at < ?1",
            params![expires_at, session_id],
        )?;
        Ok(())
    })?;

    let ws_notice = json!({
        "type": "device_link_chunk",
        "sessionId": session_id,
        "seq": req.seq,
        "kind": kind,
        "isFinal": req.is_final.unwrap_or(false)
    })
    .to_string();
    state.ws_hub.notify_link_session(&session_id, &ws_notice);

    Ok(Json(json!({
        "status": "stored",
        "sessionId": session_id,
        "seq": req.seq
    })))
}

/// `GET /api/v1/device-link/chunks/:sessionId?afterSeq=-1&limit=6`
pub async fn fetch_transfer_chunks(
    State(state): State<AppState>,
    Path(raw_sid): Path<String>,
    axum::extract::Query(q): axum::extract::Query<FetchChunksQuery>,
) -> Result<Json<Value>, AppError> {
    let session_id = validate_session_id(&raw_sid)?;
    let after_seq = q.after_seq.unwrap_or(-1);
    let limit = q.limit.unwrap_or(6).clamp(1, 20);

    let (sess_status, rows) = state.db.with_conn(|conn| {
        let sess_status: Option<String> = conn
            .query_row(
                "SELECT status FROM device_link_sessions WHERE session_id = ?1",
                params![session_id],
                |r| r.get(0),
            )
            .optional()?;
        let status = sess_status.unwrap_or_else(|| "missing".to_string());
        let mut stmt = conn.prepare(
            "SELECT seq, kind, chunk_path, is_final
             FROM device_link_chunks
             WHERE session_id = ?1 AND seq > ?2
             ORDER BY seq ASC
             LIMIT ?3",
        )?;
        let rows: Vec<(i64, String, String, i64)> = stmt
            .query_map(params![session_id, after_seq, limit], |r| {
                Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
            })?
            .collect::<Result<Vec<_>, _>>()?;
        Ok((status, rows))
    })?;

    let mut out = Vec::with_capacity(rows.len());
    for (seq, kind, path, is_final) in rows {
        if let Ok(bytes) = tokio::fs::read(&path).await {
            out.push(json!({
                "seq": seq,
                "kind": kind,
                "isFinal": is_final != 0,
                "encryptedChunkB64": BASE64.encode(bytes)
            }));
        }
    }

    Ok(Json(json!({
        "sessionId": session_id,
        "sessionStatus": sess_status,
        "chunks": out
    })))
}

/// `POST /api/v1/device-link/chunk-ack`
pub async fn ack_transfer_chunks(
    State(state): State<AppState>,
    Json(req): Json<AckTransferChunksRequest>,
) -> Result<Json<Value>, AppError> {
    let session_id = validate_session_id(&req.session_id)?;
    let paths = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT chunk_path FROM device_link_chunks WHERE session_id = ?1 AND seq <= ?2",
        )?;
        let paths: Vec<String> = stmt
            .query_map(params![session_id, req.up_to_seq], |r| r.get(0))?
            .collect::<Result<Vec<_>, _>>()?;
        drop(stmt);
        conn.execute(
            "DELETE FROM device_link_chunks WHERE session_id = ?1 AND seq <= ?2",
            params![session_id, req.up_to_seq],
        )?;
        Ok(paths)
    })?;

    for p in paths {
        let _ = tokio::fs::remove_file(&p).await;
    }

    Ok(Json(json!({ "status": "acked", "upToSeq": req.up_to_seq })))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DelegationCertDto {
    pub device_id_hex: String,
    pub device_pk_hex: String,
    pub issued_at: i64,
    pub expires_at: i64,
    pub ed25519_hex: String,
    pub mldsa_base64: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ActivateOfflineCertRequest {
    pub public_id: String,
    pub device_id_hex: String,
    pub device_pk_hex: String,
    pub device_name: String,
    pub platform: Option<String>,
    pub app_version: Option<String>,
    pub issued_at: i64,
    pub expires_at: i64,
    pub can_send: Option<bool>,
    pub can_delete_everyone: Option<bool>,
    pub can_manage_devices: Option<bool>,
    pub cert_ed25519_hex: String,
    pub cert_mldsa_base64: Option<String>,
    pub delegation_cert: Option<DelegationCertDto>,
    pub nonce: String,
    pub device_nonce_ed25519_hex: String,
}

/// `POST /api/v1/devices/activate-offline-cert`
/// Activates a linked device provisioned offline via Wi-Fi Direct / Bluetooth:
/// - Verifies either direct Master hybrid signature (`Ed25519 + ML-DSA`) OR a depth-1 delegated chain
///   (`Master -> B (can_manage_devices=1, revoked=0) -> C`).
/// - Verifies proof-of-possession of `devicePkHex` over a fresh server challenge `nonce`.
/// - Strictly rejects `403 device_revoked` if Master pre-revoked (tombstone `revoked=1`) this device.
pub async fn activate_offline_cert(
    State(state): State<AppState>,
    Json(req): Json<ActivateOfflineCertRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    let device_id = normalize_hex_id(&req.device_id_hex);
    if public_id.is_empty() || device_id.is_empty() {
        return Err(AppError::BadRequest("invalid_device_or_account_id".to_string()));
    }
    let device_pk = crate::crypto_auth::validate_ed25519_pk_hex(&req.device_pk_hex)?;
    let now = now_unix();
    if req.expires_at > 0 && now > req.expires_at {
        return Err(AppError::Unauthorized("offline_cert_expired".to_string()));
    }

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "activate_offline_cert", now)?;

    // Proof-of-possession by the activating device
    crate::crypto_auth::verify_device_ed25519_action(
        &device_pk,
        "activate_offline_cert",
        &public_id,
        req.nonce.trim(),
        &device_id,
        req.device_nonce_ed25519_hex.trim(),
    )?;

    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    let can_send = if req.can_send.unwrap_or(true) { 1i64 } else { 0i64 };
    let can_del = if req.can_delete_everyone.unwrap_or(true) { 1i64 } else { 0i64 };
    let mut can_manage = if req.can_manage_devices.unwrap_or(false) { 1i64 } else { 0i64 };
    let issued_str = req.issued_at.to_string();

    let added_by_device_id = if let Some(deleg) = &req.delegation_cert {
        // Depth-1 delegated chain: Master -> Parent B -> Child C
        if deleg.expires_at > 0 && now > deleg.expires_at {
            return Err(AppError::Unauthorized("delegation_cert_expired".to_string()));
        }
        let parent_id = normalize_hex_id(&deleg.device_id_hex);
        let parent_pk = crate::crypto_auth::validate_ed25519_pk_hex(&deleg.device_pk_hex)?;
        let parent_extra = format!("{}|{}|{}|1", parent_id, parent_pk, deleg.expires_at);
        let parent_issued = deleg.issued_at.to_string();
        verify_hybrid_auth_signature(
            &master_vk,
            "delegation_cert",
            &public_id,
            &parent_issued,
            &parent_extra,
            deleg.ed25519_hex.trim(),
            deleg.mldsa_base64.trim(),
        )?;

        // Ensure parent device is not revoked and still permitted to manage devices
        let parent_state: Option<(i64, i64)> = state.db.with_conn(|conn| {
            conn.query_row(
                "SELECT revoked, can_manage_devices FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![public_id, parent_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()
            .map_err(Into::into)
        })?;
        if let Some((p_revoked, p_can_manage)) = parent_state {
            if p_revoked != 0 {
                return Err(AppError::Forbidden("parent_device_revoked".to_string()));
            }
            if p_can_manage == 0 {
                return Err(AppError::Forbidden("parent_device_cannot_manage".to_string()));
            }
        }

        // Depth-1 rule: child device C cannot delegate further
        can_manage = 0;
        let child_extra = format!(
            "{}|{}|{}|{}|{}|{}|0",
            parent_id, device_id, device_pk, req.expires_at, can_send, can_del
        );
        crate::crypto_auth::verify_device_ed25519_action(
            &parent_pk,
            "child_offline_cert",
            &public_id,
            &issued_str,
            &child_extra,
            req.cert_ed25519_hex.trim(),
        )?;
        parent_id
    } else {
        // Direct Master-signed OfflineDeviceCert
        let extra = format!(
            "{}|{}|{}|{}|{}|{}",
            device_id, device_pk, req.expires_at, can_send, can_del, can_manage
        );
        let mldsa_b64 = req.cert_mldsa_base64.as_deref().unwrap_or("");
        verify_hybrid_auth_signature(
            &master_vk,
            "offline_cert",
            &public_id,
            &issued_str,
            &extra,
            req.cert_ed25519_hex.trim(),
            mldsa_b64.trim(),
        )?;
        String::new()
    };

    let device_name = req.device_name.trim().chars().take(64).collect::<String>();
    let final_name = if device_name.is_empty() { "Linked Device".to_string() } else { device_name };
    let final_platform = infer_platform(req.platform.as_deref(), &final_name);
    let final_app_ver = req.app_version.as_deref().unwrap_or("").trim().to_string();

    state.db.with_conn(|conn| {
        // Strictly honor Master's pre-revocation tombstone!
        let existing_revoked: Option<i64> = conn
            .query_row(
                "SELECT revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
                params![public_id, device_id],
                |r| r.get(0),
            )
            .optional()?;
        if existing_revoked == Some(1) {
            return Err(AppError::Forbidden("device_revoked".to_string()));
        }

        conn.execute(
            "INSERT INTO devices(
                public_id, device_id, device_pk_hex, device_name, role, revoked,
                added_at, last_seen_at, platform, app_version, accept_secret_chats, accept_calls,
                can_send, can_delete_everyone, can_manage_devices, added_by_device_id
             )
             VALUES(?1, ?2, ?3, ?4, 'linked', 0, ?5, ?6, ?7, ?8, 1, 1, ?9, ?10, ?11, ?12)
             ON CONFLICT(public_id, device_id) DO UPDATE SET
                device_pk_hex = excluded.device_pk_hex,
                device_name = excluded.device_name,
                last_seen_at = excluded.last_seen_at,
                platform = excluded.platform,
                app_version = excluded.app_version",
            params![
                public_id,
                device_id,
                device_pk,
                final_name,
                req.issued_at.max(1),
                now,
                final_platform,
                final_app_ver,
                can_send,
                can_del,
                can_manage,
                added_by_device_id
            ],
        )?;
        Ok(())
    })?;

    Ok(Json(json!({
        "status": "activated",
        "publicId": public_id,
        "deviceIdHex": device_id,
        "addedByDeviceId": added_by_device_id
    })))
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceHistoryDeleteRequest {
    pub public_id: String,
    pub device_ids: Vec<String>,
    pub nonce: String,
    #[serde(default)]
    pub signature: Option<SignatureDto>,
    #[serde(default)]
    pub ed25519_hex: Option<String>,
    #[serde(default)]
    pub mldsa_base64: Option<String>,
}

/// `POST /api/v1/device/history/delete`
/// Физически удаляет отозванные сеансы (`revoked = 1`) из таблицы `devices` на сервере
/// и мгновенно рассылает WS-уведомление `session_history_deleted` всем активным устройствам аккаунта.
pub async fn delete_session_history(
    State(state): State<AppState>,
    Json(req): Json<DeviceHistoryDeleteRequest>,
) -> Result<Json<Value>, AppError> {
    let public_id = normalize_hex_id(&req.public_id);
    if public_id.is_empty() {
        return Err(AppError::BadRequest("invalid_public_id".to_string()));
    }

    let mut clean_ids: Vec<String> = req
        .device_ids
        .iter()
        .map(|id| normalize_hex_id(id))
        .filter(|id| !id.is_empty())
        .collect();
    clean_ids.sort();
    clean_ids.dedup();
    if clean_ids.is_empty() {
        return Err(AppError::BadRequest("missing_device_ids".to_string()));
    }
    if clean_ids.len() > 200 {
        clean_ids.truncate(200);
    }

    let (ed_hex, ml_b64) =
        resolve_signature_fields(&req.signature, &req.ed25519_hex, &req.mldsa_base64)?;

    let meta = state
        .db
        .with_conn(|conn| Db::get_account_status_and_keys(conn, &public_id))?
        .ok_or_else(|| AppError::NotFound("account_not_found".to_string()))?;
    if meta.status == "burned" {
        return Err(AppError::Gone("account_burned".to_string()));
    }

    let master_vk = decode_master_vk(&meta.master_ed25519_hex, &meta.master_mldsa_b64)?;
    let now = now_unix();
    state
        .db
        .consume_challenge(req.nonce.trim(), &public_id, "delete_session_history", now)?;

    let canonical_extra = clean_ids.join(",");
    verify_hybrid_auth_signature(
        &master_vk,
        "delete_session_history",
        &public_id,
        req.nonce.trim(),
        &canonical_extra,
        ed_hex,
        ml_b64,
    )?;

    let (deleted_count, active_device_ids) = state.db.with_conn(|conn| {
        let tx = conn.transaction()?;
        let mut deleted: usize = 0;
        for dev_id in &clean_ids {
            let affected = tx.execute(
                "DELETE FROM devices
                 WHERE public_id = ?1 AND device_id = ?2 AND revoked = 1 AND LOWER(role) != 'master'",
                params![public_id, dev_id],
            )?;
            deleted += affected;
        }
        let mut stmt = tx.prepare(
            "SELECT device_id FROM devices WHERE public_id = ?1 AND revoked = 0",
        )?;
        let active: Vec<String> = stmt
            .query_map(params![public_id], |r| r.get::<_, String>(0))?
            .collect::<Result<Vec<_>, _>>()?;
        drop(stmt);
        tx.commit()?;
        Ok::<(usize, Vec<String>), AppError>((deleted, active))
    })?;

    let ws_notice = json!({
        "type": "session_history_deleted",
        "deviceIds": clean_ids
    })
    .to_string();
    for active_id in &active_device_ids {
        state
            .ws_hub
            .send_to_device(&public_id, active_id, &ws_notice);
    }

    Ok(Json(json!({
        "status": "deleted",
        "deletedCount": deleted_count,
        "deletedDeviceIds": clean_ids
    })))
}
