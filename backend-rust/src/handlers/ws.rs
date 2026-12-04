use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        State,
    },
    response::IntoResponse,
};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use futures_util::{SinkExt, StreamExt};
use identity::passport::Passport;
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};
use tokio::sync::mpsc;

use crate::crypto_auth::{
    decode_master_vk, normalize_hex_id, random_hex, validate_and_normalize_handle,
    validate_session_id, verify_device_ed25519_auth, verify_hybrid_auth_signature,
};
use crate::db::now_unix;
use crate::error::AppError;
use crate::state::AppState;

const WS_CHALLENGE_TTL_SECS: i64 = 60;
const OFFLINE_ENVELOPE_TTL_SECS: i64 = 7 * 24 * 3600;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WrapEntry {
    target_device_id: String,
    wrapped_cek_b64: String,
}

#[derive(Debug)]
struct PendingChallenge {
    public_id: String,
    device_id: String,
    nonce: String,
    expires_at: i64,
}

#[derive(Debug)]
struct AuthSession {
    public_id: String,
    device_id: String,
    conn_id: u64,
    presence_active: bool,
}

/// `GET /ws` WebSocket upgrade entrypoint.
pub async fn ws_handler(
    ws: WebSocketUpgrade,
    State(state): State<AppState>,
) -> impl IntoResponse {
    ws.on_upgrade(move |socket| handle_socket(socket, state))
}

async fn handle_socket(socket: WebSocket, state: AppState) {
    let (mut ws_sender, mut ws_receiver) = socket.split();
    let (tx, mut rx) = mpsc::unbounded_channel::<String>();

    let write_task = tokio::spawn(async move {
        while let Some(text) = rx.recv().await {
            if ws_sender.send(Message::Text(text)).await.is_err() {
                break;
            }
        }
        let _ = ws_sender.send(Message::Close(None)).await;
    });

    let mut pending: Option<PendingChallenge> = None;
    let mut authed: Option<AuthSession> = None;

    while let Some(Ok(msg)) = ws_receiver.next().await {
        let text = match msg {
            Message::Text(t) => t,
            Message::Binary(b) => match String::from_utf8(b) {
                Ok(s) => s,
                Err(_) => {
                    let _ = tx.send(json!({ "error": "invalid_utf8" }).to_string());
                    continue;
                }
            },
            Message::Close(_) => break,
            Message::Ping(_) | Message::Pong(_) => continue,
        };

        let val: Value = match serde_json::from_str(&text) {
            Ok(v) => v,
            Err(_) => {
                let _ = tx.send(json!({ "error": "malformed_json" }).to_string());
                continue;
            }
        };

        let msg_type = val.get("type").and_then(Value::as_str).unwrap_or("");

        match msg_type {
            "ping" => {
                let _ = tx.send(json!({ "type": "pong", "timestamp": now_unix() }).to_string());
            }

            "device_link_watch" => {
                let raw_sid = val
                    .get("sessionId")
                    .and_then(Value::as_str)
                    .unwrap_or("");
                match validate_session_id(raw_sid) {
                    Ok(sid) => {
                        state.ws_hub.watch_link_session(&sid, tx.clone());
                        let _ = tx.send(
                            json!({
                                "type": "device_link_watching",
                                "sessionId": sid
                            })
                            .to_string(),
                        );
                    }
                    Err(_) => {
                        let _ = tx.send(json!({ "error": "invalid_session_id" }).to_string());
                    }
                }
            }

            "auth_init" => {
                let public_id = val
                    .get("publicId")
                    .and_then(Value::as_str)
                    .map(normalize_hex_id)
                    .unwrap_or_default();
                let device_id = val
                    .get("deviceId")
                    .and_then(Value::as_str)
                    .map(normalize_hex_id)
                    .unwrap_or_default();

                if public_id.is_empty() || device_id.is_empty() {
                    let _ = tx.send(
                        json!({ "type": "auth_error", "error": "missing_ids" }).to_string(),
                    );
                    continue;
                }

                match check_device_eligible(&state, &public_id, &device_id) {
                    Ok(()) => {
                        let nonce = random_hex(32);
                        pending = Some(PendingChallenge {
                            public_id,
                            device_id,
                            nonce: nonce.clone(),
                            expires_at: now_unix() + WS_CHALLENGE_TTL_SECS,
                        });
                        let _ = tx.send(
                            json!({
                                "type": "auth_challenge",
                                "nonce": nonce
                            })
                            .to_string(),
                        );
                    }
                    Err(err_code) => {
                        let _ = tx.send(
                            json!({ "type": "auth_error", "error": err_code }).to_string(),
                        );
                    }
                }
            }

            "auth_verify" => {
                let public_id = val
                    .get("publicId")
                    .and_then(Value::as_str)
                    .map(normalize_hex_id)
                    .unwrap_or_default();
                let device_id = val
                    .get("deviceId")
                    .and_then(Value::as_str)
                    .map(normalize_hex_id)
                    .unwrap_or_default();
                let ed25519_hex = val
                    .get("ed25519Hex")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim();
                let mldsa_b64 = val
                    .get("mldsaBase64")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .trim();

                let Some(chal) = pending.take() else {
                    let _ = tx.send(
                        json!({ "type": "auth_error", "error": "missing_auth_init" }).to_string(),
                    );
                    continue;
                };

                let now = now_unix();
                if chal.expires_at < now
                    || chal.public_id != public_id
                    || chal.device_id != device_id
                {
                    let _ = tx.send(
                        json!({ "type": "auth_error", "error": "challenge_mismatch_or_expired" })
                            .to_string(),
                    );
                    continue;
                }

                match verify_ws_device_auth(
                    &state,
                    &public_id,
                    &device_id,
                    &chal.nonce,
                    ed25519_hex,
                    mldsa_b64,
                ) {
                    Ok(()) => {
                        if let Some(prev) = authed.take() {
                            state.ws_hub.unregister_device(
                                &prev.public_id,
                                &prev.device_id,
                                prev.conn_id,
                            );
                        }
                        let conn_id =
                            state
                                .ws_hub
                                .register_device(&public_id, &device_id, tx.clone());
                        authed = Some(AuthSession {
                            public_id: public_id.clone(),
                            device_id: device_id.clone(),
                            conn_id,
                            presence_active: false,
                        });

                        let _ = state.db.with_conn(|conn| {
                            conn.execute(
                                "UPDATE accounts SET last_active_at = ?1 WHERE public_id = ?2",
                                params![now, public_id],
                            )?;
                            Ok(())
                        });

                        let _ = tx.send(
                            json!({
                                "type": "auth_ack",
                                "publicId": public_id,
                                "deviceId": device_id
                            })
                            .to_string(),
                        );

                        flush_offline_envelopes(&state, &public_id, &device_id, &tx);
                        flush_pending_read_receipts(&state, &public_id, &tx);
                    }
                    Err(err_code) => {
                        let _ = tx.send(
                            json!({ "type": "auth_error", "error": err_code }).to_string(),
                        );
                    }
                }
            }

            "multi_envelope" => {
                let Some(ref sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                handle_multi_envelope(&state, sess, &val, &tx);
            }

            "envelope" => {
                let Some(ref sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                handle_legacy_envelope(&state, sess, &val, &tx);
            }

            "call_signal" => {
                let Some(ref sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                handle_call_signal(&state, sess, &val, &tx);
            }

            "typing" => {
                let Some(ref sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                let raw_target = val
                    .get("to")
                    .or_else(|| val.get("targetPublicId"))
                    .and_then(Value::as_str)
                    .map(normalize_hex_id)
                    .unwrap_or_default();
                let target_id = resolve_canonical_account_id(&state, &raw_target);
                if !target_id.is_empty() {
                    let (master_vk_hex, _) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
                    let is_typing = val.get("isTyping").and_then(Value::as_bool).unwrap_or(true);
                    let activity = val.get("activity").and_then(Value::as_str).unwrap_or("");
                    let frame = json!({
                        "type": "typing",
                        "from": sess.public_id,
                        "fromMasterVkHex": master_vk_hex,
                        "isTyping": is_typing,
                        "activity": activity,
                        "ts": now_unix()
                    })
                    .to_string();
                    state.ws_hub.send_to_account_devices(&target_id, &frame);
                }
            }

            "read_receipt" => {
                let Some(ref sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                let raw_target = val
                    .get("to")
                    .or_else(|| val.get("targetPublicId"))
                    .and_then(Value::as_str)
                    .map(normalize_hex_id)
                    .unwrap_or_default();
                let target_id = resolve_canonical_account_id(&state, &raw_target);
                if !target_id.is_empty() {
                    let (master_vk_hex, _) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
                    let last_read_id = val.get("lastReadId").and_then(Value::as_str).unwrap_or("");
                    let read_at = val.get("readAt").and_then(Value::as_i64).unwrap_or_else(now_unix);
                    let frame = json!({
                        "type": "read_receipt",
                        "from": sess.public_id,
                        "fromMasterVkHex": master_vk_hex,
                        "lastReadId": last_read_id,
                        "readAt": read_at
                    })
                    .to_string();
                    let delivered = state.ws_hub.send_to_account_devices(&target_id, &frame);
                    if delivered.is_empty() {
                        let _ = state.db.with_conn(|conn| {
                            conn.execute(
                                "INSERT INTO pending_read_receipts(target_id, from_id, from_master_vk_hex, last_read_id, read_at)
                                 VALUES(?1, ?2, ?3, ?4, ?5)
                                 ON CONFLICT(target_id, from_id) DO UPDATE SET
                                    from_master_vk_hex = excluded.from_master_vk_hex,
                                    last_read_id = excluded.last_read_id,
                                    read_at = excluded.read_at",
                                params![target_id, sess.public_id, master_vk_hex, last_read_id, read_at],
                            )?;
                            Ok(())
                        });
                    }
                }
            }

            "privacy_sync" => {
                let Some(ref mut sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                sess.presence_active = true;
                let hide_last_seen = val.get("hideLastSeen").and_then(Value::as_bool).unwrap_or(false);
                let hide_avatar = val.get("hideAvatar").and_then(Value::as_bool).unwrap_or(false);
                let hide_bio = val.get("hideBio").and_then(Value::as_bool).unwrap_or(false);
                let hide_birthday = val.get("hideBirthday").and_then(Value::as_bool).unwrap_or(false);
                let allow_voice = val.get("allowVoice").and_then(Value::as_bool).unwrap_or(true);
                let allow_video = val.get("allowVideo").and_then(Value::as_bool).unwrap_or(true);
                let allow_calls = val.get("allowCalls").and_then(Value::as_bool).unwrap_or(true);
                let allow_typing = val.get("allowTyping").and_then(Value::as_bool).unwrap_or(true);
                let now = now_unix();
                let _ = state.db.with_conn(|conn| {
                    conn.execute(
                        "UPDATE accounts
                         SET hide_last_seen = ?1, hide_avatar = ?2, hide_bio = ?3, hide_birthday = ?4,
                             allow_voice = ?5, allow_video = ?6, allow_calls = ?7, allow_typing = ?8,
                             last_active_at = ?9, updated_at = ?9
                         WHERE public_id = ?10",
                        params![
                            hide_last_seen as i64,
                            hide_avatar as i64,
                            hide_bio as i64,
                            hide_birthday as i64,
                            allow_voice as i64,
                            allow_video as i64,
                            allow_calls as i64,
                            allow_typing as i64,
                            now,
                            sess.public_id
                        ],
                    )?;
                    Ok(())
                });
                broadcast_peer_profile_per_viewer(
                    &state,
                    &sess.public_id,
                    Some(sess.conn_id),
                    true,
                    now,
                );
            }

            "peer_acl_sync" => {
                let Some(ref mut sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                sess.presence_active = true;
                handle_peer_acl_sync(&state, &sess.public_id, &val);
            }

            "presence_ping" => {
                let Some(ref mut sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                sess.presence_active = true;
                let online = val.get("online").and_then(Value::as_bool).unwrap_or(true);
                let explicit_hide_ls = val.get("hideLastSeen").and_then(Value::as_bool);
                let now = now_unix();
                let _ = state.db.with_conn(|conn| {
                    if let Some(hls) = explicit_hide_ls {
                        conn.execute(
                            "UPDATE accounts SET last_active_at = ?1, hide_last_seen = ?2 WHERE public_id = ?3",
                            params![now, hls as i64, sess.public_id],
                        )?;
                    } else {
                        conn.execute(
                            "UPDATE accounts SET last_active_at = ?1 WHERE public_id = ?2",
                            params![now, sess.public_id],
                        )?;
                    }
                    Ok(())
                });
                let (master_vk_hex, db_hide_ls) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
                let hide_last_seen = explicit_hide_ls.unwrap_or(db_hide_ls);
                broadcast_presence_per_viewer(
                    &state,
                    &sess.public_id,
                    Some(sess.conn_id),
                    &master_vk_hex,
                    online,
                    hide_last_seen,
                    now,
                );
            }

            "presence_query" => {
                let Some(ref sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                handle_presence_query(&state, &sess.public_id, &val, &tx);
            }

            "profile_full_sync" => {
                let Some(ref mut sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                sess.presence_active = true;
                handle_profile_full_sync(&state, sess.conn_id, &sess.public_id, &val, &tx);
            }

            "profile_handle_sync" => {
                let Some(ref mut sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                sess.presence_active = true;
                let raw_handle = val.get("handle").and_then(Value::as_str).unwrap_or("").trim();
                let stripped = raw_handle.trim_start_matches('@').trim();
                let now = now_unix();
                if stripped.is_empty() {
                    let _ = state.db.with_conn(|conn| {
                        conn.execute("DELETE FROM handles WHERE public_id = ?1", params![sess.public_id])?;
                        Ok(())
                    });
                    let (master_vk_hex, _) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
                    let frame = json!({
                        "type": "peer_handle_updated",
                        "publicId": sess.public_id,
                        "masterVkHex": master_vk_hex,
                        "handle": "",
                        "updatedAt": now
                    })
                    .to_string();
                    state.ws_hub.broadcast_except_conn(sess.conn_id, &frame);
                    broadcast_peer_profile_per_viewer(
                        &state,
                        &sess.public_id,
                        Some(sess.conn_id),
                        true,
                        now,
                    );
                } else if let Ok(norm_h) = validate_and_normalize_handle(raw_handle) {
                    let saved = state.db.with_conn(|conn| {
                        let owner: Option<String> = conn
                            .query_row(
                                "SELECT public_id FROM handles WHERE handle_norm = ?1",
                                params![norm_h.norm],
                                |r| r.get(0),
                            )
                            .optional()?;
                        if let Some(ref existing_owner) = owner {
                            if existing_owner != &sess.public_id {
                                return Ok(false);
                            }
                        }
                        conn.execute("DELETE FROM handles WHERE public_id = ?1", params![sess.public_id])?;
                        conn.execute(
                            "INSERT INTO handles(handle_norm, handle_display, public_id, updated_at)
                             VALUES(?1, ?2, ?3, ?4)",
                            params![norm_h.norm, norm_h.display, sess.public_id, now],
                        )?;
                        Ok(true)
                    });
                    if matches!(saved, Ok(true)) {
                        let (master_vk_hex, _) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
                        let frame = json!({
                            "type": "peer_handle_updated",
                            "publicId": sess.public_id,
                            "masterVkHex": master_vk_hex,
                            "handle": format!("@{}", norm_h.display),
                            "updatedAt": now
                        })
                        .to_string();
                        state.ws_hub.broadcast_except_conn(sess.conn_id, &frame);
                        broadcast_peer_profile_per_viewer(
                            &state,
                            &sess.public_id,
                            Some(sess.conn_id),
                            true,
                            now,
                        );
                    }
                }
            }

            _ => {
                let _ = tx.send(json!({ "error": "unknown_message_type" }).to_string());
            }
        }
    }

    if let Some(sess) = authed {
        state
            .ws_hub
            .unregister_device(&sess.public_id, &sess.device_id, sess.conn_id);
        if sess.presence_active && !state.ws_hub.is_account_online(&sess.public_id) {
            let now = now_unix();
            let _ = state.db.with_conn(|conn| {
                conn.execute(
                    "UPDATE accounts SET last_active_at = ?1 WHERE public_id = ?2",
                    params![now, sess.public_id],
                )?;
                Ok(())
            });
            let (master_vk_hex, hide_ls) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
            broadcast_presence_per_viewer(
                &state,
                &sess.public_id,
                None,
                &master_vk_hex,
                false,
                hide_ls,
                now,
            );
        }
    }
    drop(tx);
    let _ = write_task.await;
}

fn check_device_eligible(
    state: &AppState,
    public_id: &str,
    device_id: &str,
) -> Result<(), &'static str> {
    state
        .db
        .with_conn(|conn| {
            let acc_status: Option<String> = conn
                .query_row(
                    "SELECT status FROM accounts WHERE public_id = ?1",
                    params![public_id],
                    |r| r.get(0),
                )
                .optional()?;
            match acc_status.as_deref() {
                None => return Ok(Err("account_not_found")),
                Some("burned") => return Ok(Err("account_burned")),
                Some(_) => {}
            }

            let revoked: Option<i64> = conn
                .query_row(
                    "SELECT revoked FROM devices WHERE public_id = ?1 AND device_id = ?2",
                    params![public_id, device_id],
                    |r| r.get(0),
                )
                .optional()?;
            match revoked {
                None => Ok(Err("device_not_found")),
                Some(1) => Ok(Err("device_revoked")),
                Some(_) => Ok(Ok(())),
            }
        })
        .unwrap_or(Err("internal_error"))
}

fn verify_ws_device_auth(
    state: &AppState,
    public_id: &str,
    device_id: &str,
    nonce: &str,
    ed25519_hex: &str,
    mldsa_b64: &str,
) -> Result<(), &'static str> {
    let now = now_unix();

    let (device_pk_hex, role, passport_blob_b64, master_ed_hex, master_ml_b64) = state
        .db
        .with_conn(|conn| {
            let acc: Option<(String, String, String, String)> = conn
                .query_row(
                    "SELECT status, passport_blob_b64, master_ed25519_hex, master_mldsa_b64
                     FROM accounts WHERE public_id = ?1",
                    params![public_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                )
                .optional()?;
            let Some((status, blob, m_ed, m_ml)) = acc else {
                return Err(AppError::NotFound("account_not_found".to_string()));
            };
            if status == "burned" {
                return Err(AppError::Gone("account_burned".to_string()));
            }

            let dev: Option<(String, String, i64)> = conn
                .query_row(
                    "SELECT device_pk_hex, role, revoked
                     FROM devices WHERE public_id = ?1 AND device_id = ?2",
                    params![public_id, device_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                )
                .optional()?;
            let Some((dpk, role, revoked)) = dev else {
                return Err(AppError::NotFound("device_not_found".to_string()));
            };
            if revoked != 0 {
                return Err(AppError::Forbidden("device_revoked".to_string()));
            }

            Ok((dpk, role, blob, m_ed, m_ml))
        })
        .map_err(|e| match e {
            AppError::Gone(_) => "account_burned",
            AppError::Forbidden(_) => "device_revoked",
            AppError::NotFound(m) if m == "account_not_found" => "account_not_found",
            AppError::NotFound(_) => "device_not_found",
            _ => "internal_error",
        })?;

    // If ML-DSA signature is provided and a HybridVerifyingKey is known from the Passport
    // (or master key), verify full HybridSignature; otherwise verify Ed25519 DeviceKey.
    if !mldsa_b64.is_empty() {
        let mut matched_hybrid_vk = None;
        if let Ok(raw) = BASE64.decode(passport_blob_b64.trim()) {
            if let Ok(passport) = Passport::from_bytes(&raw) {
                for d in &passport.body().devices {
                    if hex::encode(d.device_id) == device_id {
                        if d.revoked {
                            return Err("device_revoked");
                        }
                        matched_hybrid_vk = Some(d.key.clone());
                        break;
                    }
                }
            }
        }
        if matched_hybrid_vk.is_none() && role == "master" {
            if let Ok(mk) = decode_master_vk(&master_ed_hex, &master_ml_b64) {
                if hex::encode(mk.ed25519) == device_pk_hex {
                    matched_hybrid_vk = Some(mk);
                }
            }
        }

        if let Some(hvk) = matched_hybrid_vk {
            verify_hybrid_auth_signature(
                &hvk,
                "ws_auth",
                public_id,
                nonce,
                device_id,
                ed25519_hex,
                mldsa_b64,
            )
            .map_err(|_| "invalid_signature")?;
        } else {
            verify_device_ed25519_auth(&device_pk_hex, public_id, nonce, device_id, ed25519_hex)
                .map_err(|_| "invalid_signature")?;
        }
    } else {
        verify_device_ed25519_auth(&device_pk_hex, public_id, nonce, device_id, ed25519_hex)
            .map_err(|_| "invalid_signature")?;
    }

    let _ = state.db.with_conn(|conn| {
        conn.execute(
            "UPDATE devices SET last_seen_at = ?1 WHERE public_id = ?2 AND device_id = ?3",
            params![now, public_id, device_id],
        )?;
        Ok(())
    });

    Ok(())
}

fn flush_offline_envelopes(
    state: &AppState,
    public_id: &str,
    device_id: &str,
    tx: &mpsc::UnboundedSender<String>,
) {
    let now = now_unix();
    let rows = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT id, sender_id, sender_device_id, shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at
             FROM offline_envelopes
             WHERE recipient_id = ?1 AND target_device_id = ?2
             ORDER BY id ASC",
        )?;
        let items: Vec<(i64, String, String, String, String, String, i64, i64)> = stmt
            .query_map(params![public_id, device_id], |r| {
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
            })?
            .collect::<Result<Vec<_>, _>>()?;
        drop(stmt);

        if !items.is_empty() {
            conn.execute(
                "DELETE FROM offline_envelopes WHERE recipient_id = ?1 AND target_device_id = ?2",
                params![public_id, device_id],
            )?;
        }
        Ok(items)
    });

    if let Ok(items) = rows {
        for (_id, sender_id, sender_device_id, shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at) in items {
            if expires_at < now {
                continue;
            }
            let frame = json!({
                "type": "envelope",
                "recipientId": public_id,
                "targetDeviceId": device_id,
                "senderId": sender_id,
                "senderDeviceId": sender_device_id,
                "shieldLevel": shield_level,
                "wrappedCekB64": wrapped_cek_b64,
                "ciphertextB64": ciphertext_b64,
                "timestamp": created_at
            })
            .to_string();
            let _ = tx.send(frame);
        }
    }
}

fn is_recipient_active(state: &AppState, recipient_id: &str) -> bool {
    state
        .db
        .with_conn(|conn| {
            let st: Option<String> = conn
                .query_row(
                    "SELECT status FROM accounts WHERE public_id = ?1",
                    params![recipient_id],
                    |r| r.get(0),
                )
                .optional()?;
            Ok(st.as_deref() == Some("active"))
        })
        .unwrap_or(false)
}

fn handle_multi_envelope(
    state: &AppState,
    sess: &AuthSession,
    val: &Value,
    tx: &mpsc::UnboundedSender<String>,
) {
    let raw_recipient_id = val
        .get("recipientId")
        .and_then(Value::as_str)
        .map(normalize_hex_id)
        .unwrap_or_default();
    let recipient_id = resolve_canonical_account_id(state, &raw_recipient_id);
    let shield_level = val
        .get("shieldLevel")
        .and_then(Value::as_str)
        .unwrap_or("pq_hybrid");
    let ciphertext_b64 = val
        .get("ciphertextB64")
        .and_then(Value::as_str)
        .unwrap_or("");
    let wraps_val = val.get("wraps").cloned().unwrap_or(Value::Null);
    let wraps: Vec<WrapEntry> = match serde_json::from_value(wraps_val) {
        Ok(w) => w,
        Err(_) => {
            let _ = tx.send(json!({ "error": "invalid_wraps" }).to_string());
            return;
        }
    };

    if recipient_id.is_empty() || ciphertext_b64.is_empty() || wraps.is_empty() {
        let _ = tx.send(json!({ "error": "invalid_multi_envelope" }).to_string());
        return;
    }
    if !is_recipient_active(state, &recipient_id) {
        let _ = tx.send(json!({ "error": "recipient_unavailable" }).to_string());
        return;
    }

    let now = now_unix();
    let expires_at = now + OFFLINE_ENVELOPE_TTL_SECS;
    let mut delivered_count = 0usize;
    let mut queued_count = 0usize;

    for wrap in wraps {
        let target_device_id = normalize_hex_id(&wrap.target_device_id);
        if target_device_id.is_empty() {
            continue;
        }

        let outbound = json!({
            "type": "envelope",
            "recipientId": recipient_id,
            "targetDeviceId": target_device_id,
            "senderId": sess.public_id,
            "senderDeviceId": sess.device_id,
            "shieldLevel": shield_level,
            "wrappedCekB64": wrap.wrapped_cek_b64,
            "ciphertextB64": ciphertext_b64,
            "timestamp": now
        })
        .to_string();

        if state
            .ws_hub
            .send_to_device(&recipient_id, &target_device_id, &outbound)
        {
            delivered_count += 1;
        } else {
            let stored = state.db.with_conn(|conn| {
                conn.execute(
                    "INSERT INTO offline_envelopes(
                        recipient_id, target_device_id, sender_id, sender_device_id,
                        shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at
                     ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
                    params![
                        recipient_id,
                        target_device_id,
                        sess.public_id,
                        sess.device_id,
                        shield_level,
                        wrap.wrapped_cek_b64,
                        ciphertext_b64,
                        now,
                        expires_at
                    ],
                )?;
                Ok(())
            });
            if stored.is_ok() {
                queued_count += 1;
            }
        }
    }

    let _ = tx.send(
        json!({
            "type": "ack",
            "delivered": delivered_count > 0,
            "deliveredCount": delivered_count,
            "queuedCount": queued_count
        })
        .to_string(),
    );
}

fn handle_legacy_envelope(
    state: &AppState,
    sess: &AuthSession,
    val: &Value,
    tx: &mpsc::UnboundedSender<String>,
) {
    let raw_recipient_id = val
        .get("recipientId")
        .and_then(Value::as_str)
        .map(normalize_hex_id)
        .unwrap_or_default();
    let recipient_id = resolve_canonical_account_id(state, &raw_recipient_id);
    let target_device_opt = val
        .get("targetDeviceId")
        .and_then(Value::as_str)
        .map(normalize_hex_id)
        .filter(|s| !s.is_empty());
    let shield_level = val
        .get("shieldLevel")
        .and_then(Value::as_str)
        .unwrap_or("pq_hybrid");
    let ciphertext_b64 = val
        .get("ciphertextB64")
        .or_else(|| val.get("payloadBase64"))
        .and_then(Value::as_str)
        .unwrap_or("");
    let wrapped_cek_b64 = val
        .get("wrappedCekB64")
        .and_then(Value::as_str)
        .unwrap_or("");

    if recipient_id.is_empty() || ciphertext_b64.is_empty() {
        let _ = tx.send(json!({ "error": "invalid_envelope" }).to_string());
        return;
    }
    if !is_recipient_active(state, &recipient_id) {
        let _ = tx.send(json!({ "error": "recipient_unavailable" }).to_string());
        return;
    }

    let now = now_unix();
    let expires_at = now + OFFLINE_ENVELOPE_TTL_SECS;

    let targets: Vec<String> = match target_device_opt {
        Some(tid) => vec![tid],
        None => state
            .db
            .with_conn(|conn| {
                let mut stmt = conn.prepare(
                    "SELECT device_id FROM devices WHERE public_id = ?1 AND revoked = 0",
                )?;
                let ids: Vec<String> = stmt
                    .query_map(params![recipient_id], |r| r.get(0))?
                    .collect::<Result<Vec<_>, _>>()?;
                Ok(ids)
            })
            .unwrap_or_default(),
    };

    let mut delivered_any = false;
    for tid in targets {
        let outbound = json!({
            "type": "envelope",
            "recipientId": recipient_id,
            "targetDeviceId": tid,
            "senderId": sess.public_id,
            "senderDeviceId": sess.device_id,
            "shieldLevel": shield_level,
            "wrappedCekB64": wrapped_cek_b64,
            "ciphertextB64": ciphertext_b64,
            "payloadBase64": ciphertext_b64,
            "timestamp": now
        })
        .to_string();

        if state
            .ws_hub
            .send_to_device(&recipient_id, &tid, &outbound)
        {
            delivered_any = true;
        } else {
            let _ = state.db.with_conn(|conn| {
                conn.execute(
                    "INSERT INTO offline_envelopes(
                        recipient_id, target_device_id, sender_id, sender_device_id,
                        shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at
                     ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
                    params![
                        recipient_id,
                        tid,
                        sess.public_id,
                        sess.device_id,
                        shield_level,
                        wrapped_cek_b64,
                        ciphertext_b64,
                        now,
                        expires_at
                    ],
                )?;
                Ok(())
            });
        }
    }

    let _ = tx.send(json!({ "type": "ack", "delivered": delivered_any }).to_string());
}

fn handle_call_signal(
    state: &AppState,
    sess: &AuthSession,
    val: &Value,
    tx: &mpsc::UnboundedSender<String>,
) {
    let call_id = val.get("callId").and_then(Value::as_str).unwrap_or("");
    let raw_recipient_id = val
        .get("recipientId")
        .and_then(Value::as_str)
        .map(normalize_hex_id)
        .unwrap_or_default();
    let recipient_id = resolve_canonical_account_id(state, &raw_recipient_id);
    let target_device_opt = val
        .get("targetDeviceId")
        .and_then(Value::as_str)
        .map(normalize_hex_id)
        .filter(|s| !s.is_empty());
    let signal_type = val
        .get("signalType")
        .and_then(Value::as_str)
        .unwrap_or("");
    let payload_json = val
        .get("payloadJson")
        .and_then(Value::as_str)
        .unwrap_or("{}");

    if call_id.is_empty() || recipient_id.is_empty() || signal_type.is_empty() {
        let _ = tx.send(json!({ "error": "invalid_call_signal" }).to_string());
        return;
    }

    let frame = json!({
        "type": "call_signal",
        "callId": call_id,
        "senderId": sess.public_id,
        "senderDeviceId": sess.device_id,
        "recipientId": recipient_id,
        "signalType": signal_type,
        "payloadJson": payload_json,
        "timestamp": now_unix()
    })
    .to_string();

    let delivered = match target_device_opt {
        Some(tid) => state.ws_hub.send_to_device(&recipient_id, &tid, &frame),
        None => !state
            .ws_hub
            .send_to_account_devices(&recipient_id, &frame)
            .is_empty(),
    };

    let _ = tx.send(
        json!({
            "type": "call_ack",
            "callId": call_id,
            "delivered": delivered
        })
        .to_string(),
    );
}

fn resolve_canonical_account_id(state: &AppState, raw_id: &str) -> String {
    if raw_id.is_empty() {
        return String::new();
    }
    state
        .db
        .with_conn(|conn| {
            let pid: Option<String> = conn
                .query_row(
                    "SELECT public_id FROM accounts
                     WHERE public_id = ?1 OR master_ed25519_hex = ?1
                     LIMIT 1",
                    params![raw_id],
                    |r| r.get(0),
                )
                .optional()?;
            Ok(pid.unwrap_or_else(|| raw_id.to_string()))
        })
        .unwrap_or_else(|_| raw_id.to_string())
}

fn get_account_master_vk_and_hide_ls(state: &AppState, public_id: &str) -> (String, bool) {
    state
        .db
        .with_conn(|conn| {
            let row: Option<(String, i64)> = conn
                .query_row(
                    "SELECT master_ed25519_hex, hide_last_seen FROM accounts WHERE public_id = ?1",
                    params![public_id],
                    |r| Ok((r.get(0)?, r.get(1)?)),
                )
                .optional()?;
            Ok(row.map(|(vk, h)| (vk, h != 0)).unwrap_or_default())
        })
        .unwrap_or_default()
}

#[derive(Clone, Copy)]
struct PeerAclFlags {
    allow_voice: bool,
    allow_video: bool,
    allow_calls: bool,
    allow_typing: bool,
    hide_ls: bool,
    hide_av: bool,
    hide_b: bool,
    hide_bd: bool,
    blocked: bool,
}

fn load_peer_acl_map(
    state: &AppState,
    owner_id: &str,
) -> std::collections::HashMap<String, PeerAclFlags> {
    let mut map = std::collections::HashMap::new();
    let _ = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT target_id, allow_voice, allow_video, allow_calls, allow_typing,
                    hide_last_seen, hide_avatar, hide_bio, hide_birthday, blocked
             FROM peer_acl WHERE owner_id = ?1",
        )?;
        let rows = stmt.query_map(params![owner_id], |r| {
            Ok((
                r.get::<_, String>(0)?,
                PeerAclFlags {
                    allow_voice: r.get::<_, i64>(1)? != 0,
                    allow_video: r.get::<_, i64>(2)? != 0,
                    allow_calls: r.get::<_, i64>(3)? != 0,
                    allow_typing: r.get::<_, i64>(4)? != 0,
                    hide_ls: r.get::<_, i64>(5)? != 0,
                    hide_av: r.get::<_, i64>(6)? != 0,
                    hide_b: r.get::<_, i64>(7)? != 0,
                    hide_bd: r.get::<_, i64>(8)? != 0,
                    blocked: r.get::<_, i64>(9)? != 0,
                },
            ))
        })?;
        for item in rows.flatten() {
            map.insert(item.0, item.1);
        }
        Ok(())
    });
    map
}

fn broadcast_presence_per_viewer(
    state: &AppState,
    owner_id: &str,
    exclude_conn_id: Option<u64>,
    master_vk_hex: &str,
    online: bool,
    db_hide_ls: bool,
    now: i64,
) {
    let acls = load_peer_acl_map(state, owner_id);
    for (viewer_id, tx) in state.ws_hub.list_connected_sessions(exclude_conn_id) {
        let is_self = viewer_id == owner_id;
        let hide_ls = if is_self {
            false
        } else if let Some(acl) = acls.get(&viewer_id) {
            acl.blocked || acl.hide_ls
        } else {
            db_hide_ls
        };
        let frame = json!({
            "type": "peer_presence",
            "publicId": owner_id,
            "masterVkHex": master_vk_hex,
            "online": online && !hide_ls,
            "hideLastSeen": hide_ls,
            "lastSeenSec": if hide_ls { 0 } else { now }
        })
        .to_string();
        let _ = tx.send(frame);
    }
}

pub(crate) fn broadcast_avatar_per_viewer(
    state: &AppState,
    owner_id: &str,
    master_vk_hex: &str,
    spec: &str,
    avatars_json: &str,
    db_hide_av: bool,
    updated_at: i64,
) {
    let acls = load_peer_acl_map(state, owner_id);
    for (viewer_id, tx) in state.ws_hub.list_connected_sessions(None) {
        let is_self = viewer_id == owner_id;
        let hide_av = if is_self {
            false
        } else if let Some(acl) = acls.get(&viewer_id) {
            acl.blocked || acl.hide_av
        } else {
            db_hide_av
        };
        let frame = json!({
            "type": "profile_avatar_updated",
            "publicId": owner_id,
            "masterVkHex": master_vk_hex,
            "avatarSpec": if hide_av { "" } else { spec },
            "avatarsJson": if hide_av { "[]" } else { avatars_json },
            "hideAvatar": hide_av,
            "updatedAt": updated_at
        })
        .to_string();
        let _ = tx.send(frame);
    }
}

pub(crate) fn broadcast_peer_profile_per_viewer(
    state: &AppState,
    public_id: &str,
    exclude_conn_id: Option<u64>,
    online_hint: bool,
    now: i64,
) {
    struct Row {
        master_vk_hex: String,
        display_name: String,
        bio: String,
        birthday: String,
        avatar_spec: String,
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

    let Some(row) = state
        .db
        .with_conn(|conn| {
            conn.query_row(
                "SELECT a.master_ed25519_hex, a.display_name, a.bio, a.birthday, a.avatar_spec,
                        a.hide_last_seen, a.hide_avatar, a.hide_bio, a.hide_birthday,
                        a.allow_voice, a.allow_video, a.allow_calls, a.allow_typing,
                        a.last_active_at, h.handle_display
                 FROM accounts a
                 LEFT JOIN handles h ON h.public_id = a.public_id
                 WHERE a.public_id = ?1",
                params![public_id],
                |r| {
                    Ok(Row {
                        master_vk_hex: r.get(0)?,
                        display_name: r.get(1)?,
                        bio: r.get(2)?,
                        birthday: r.get(3)?,
                        avatar_spec: r.get(4)?,
                        hide_last_seen: r.get(5)?,
                        hide_avatar: r.get(6)?,
                        hide_bio: r.get(7)?,
                        hide_birthday: r.get(8)?,
                        allow_voice: r.get(9)?,
                        allow_video: r.get(10)?,
                        allow_calls: r.get(11)?,
                        allow_typing: r.get(12)?,
                        last_active_at: r.get(13)?,
                        handle: r.get(14)?,
                    })
                },
            )
            .optional()
            .map_err(Into::into)
        })
        .ok()
        .flatten()
    else {
        return;
    };

    let acls = load_peer_acl_map(state, public_id);
    let online_account = online_hint && state.ws_hub.is_account_online(public_id);
    let handle_str = row
        .handle
        .as_deref()
        .filter(|s| !s.is_empty())
        .map(|s| if s.starts_with('@') { s.to_string() } else { format!("@{s}") })
        .unwrap_or_default();

    for (viewer_id, tx) in state.ws_hub.list_connected_sessions(exclude_conn_id) {
        let is_self = viewer_id == public_id;
        let acl_opt = if is_self { None } else { acls.get(&viewer_id) };
        let is_blocked = acl_opt.map(|a| a.blocked).unwrap_or(false);
        let hide_ls = if is_self {
            false
        } else {
            is_blocked || acl_opt.map(|a| a.hide_ls).unwrap_or(row.hide_last_seen != 0)
        };
        let hide_av = if is_self {
            false
        } else {
            is_blocked || acl_opt.map(|a| a.hide_av).unwrap_or(row.hide_avatar != 0)
        };
        let hide_b = if is_self {
            false
        } else {
            is_blocked || acl_opt.map(|a| a.hide_b).unwrap_or(row.hide_bio != 0)
        };
        let hide_bd = if is_self {
            false
        } else {
            is_blocked || acl_opt.map(|a| a.hide_bd).unwrap_or(row.hide_birthday != 0)
        };
        let allow_voice = is_self || (!is_blocked && acl_opt.map(|a| a.allow_voice).unwrap_or(row.allow_voice != 0));
        let allow_video = is_self || (!is_blocked && acl_opt.map(|a| a.allow_video).unwrap_or(row.allow_video != 0));
        let allow_calls = is_self || (!is_blocked && acl_opt.map(|a| a.allow_calls).unwrap_or(row.allow_calls != 0));
        let allow_typing = is_self || (!is_blocked && acl_opt.map(|a| a.allow_typing).unwrap_or(row.allow_typing != 0));

        let frame = json!({
            "type": "peer_profile_updated",
            "publicId": public_id,
            "masterVkHex": row.master_vk_hex,
            "displayName": if is_blocked { "" } else { row.display_name.as_str() },
            "handle": if is_blocked { "" } else { handle_str.as_str() },
            "bio": if hide_b { "" } else { row.bio.as_str() },
            "birthday": if hide_bd { "" } else { row.birthday.as_str() },
            "avatarSpec": if hide_av { "" } else { row.avatar_spec.as_str() },
            "online": !hide_ls && online_account,
            "lastSeenSec": if hide_ls { 0 } else { row.last_active_at.max(now) },
            "hideLastSeen": hide_ls,
            "hideAvatar": hide_av,
            "hideBio": hide_b,
            "hideBirthday": hide_bd,
            "allowVoice": allow_voice,
            "allowVideo": allow_video,
            "allowCalls": allow_calls,
            "allowTyping": allow_typing,
            "blocked": is_blocked,
            "updatedAt": now
        })
        .to_string();
        let _ = tx.send(frame);
    }
}

fn handle_presence_query(
    state: &AppState,
    requester_id: &str,
    val: &Value,
    tx: &mpsc::UnboundedSender<String>,
) {
    let raw_peers: Vec<String> = val
        .get("peers")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .filter_map(Value::as_str)
                .map(normalize_hex_id)
                .filter(|s| !s.is_empty())
                .take(200)
                .collect()
        })
        .unwrap_or_default();

    let mut seen = std::collections::HashSet::new();
    let mut items = Vec::new();

    for key in raw_peers {
        let row_opt = state
            .db
            .with_conn(|conn| {
                let acc = conn
                    .query_row(
                        "SELECT a.public_id, a.master_ed25519_hex, a.status, a.display_name, a.bio, a.birthday,
                                a.avatar_spec, a.hide_last_seen, a.hide_avatar, a.hide_bio, a.hide_birthday,
                                a.allow_voice, a.allow_video, a.allow_calls, a.allow_typing,
                                a.last_active_at, h.handle_display
                         FROM accounts a
                         LEFT JOIN handles h ON h.public_id = a.public_id
                         WHERE a.public_id = ?1 OR a.master_ed25519_hex = ?1
                         LIMIT 1",
                        params![key],
                        |r| {
                            Ok((
                                r.get::<_, String>(0)?,
                                r.get::<_, String>(1)?,
                                r.get::<_, String>(2)?,
                                r.get::<_, String>(3)?,
                                r.get::<_, String>(4)?,
                                r.get::<_, String>(5)?,
                                r.get::<_, String>(6)?,
                                r.get::<_, i64>(7)?,
                                r.get::<_, i64>(8)?,
                                r.get::<_, i64>(9)?,
                                r.get::<_, i64>(10)?,
                                r.get::<_, i64>(11)?,
                                r.get::<_, i64>(12)?,
                                r.get::<_, i64>(13)?,
                                r.get::<_, i64>(14)?,
                                r.get::<_, i64>(15)?,
                                r.get::<_, Option<String>>(16)?,
                            ))
                        },
                    )
                    .optional()?;
                let acl = if let Some(ref a) = acc {
                    conn.query_row(
                        "SELECT allow_voice, allow_video, allow_calls, allow_typing,
                                hide_last_seen, hide_avatar, hide_bio, hide_birthday, blocked
                         FROM peer_acl WHERE owner_id = ?1 AND target_id = ?2 LIMIT 1",
                        params![a.0, requester_id],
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
                Ok(acc.map(|a| (a, acl)))
            })
            .ok()
            .flatten();

        if let Some((
            (
                pid,
                master_vk,
                status,
                display_name,
                bio,
                birthday,
                avatar_spec,
                hide_ls_i,
                hide_av_i,
                hide_b_i,
                hide_bd_i,
                allow_voice_i,
                allow_video_i,
                allow_calls_i,
                allow_typing_i,
                last_active_at,
                handle_opt,
            ),
            acl_opt,
        )) = row_opt
        {
            if !seen.insert(pid.clone()) {
                continue;
            }
            if status == "burned" {
                items.push(json!({
                    "publicId": pid,
                    "masterVkHex": master_vk,
                    "deleted": true
                }));
                continue;
            }
            let is_blocked = acl_opt.map(|a| a.8 != 0).unwrap_or(false);
            let hide_ls = is_blocked || acl_opt.map(|a| a.4 != 0).unwrap_or(hide_ls_i != 0);
            let hide_av = is_blocked || acl_opt.map(|a| a.5 != 0).unwrap_or(hide_av_i != 0);
            let hide_b = is_blocked || acl_opt.map(|a| a.6 != 0).unwrap_or(hide_b_i != 0);
            let hide_bd = is_blocked || acl_opt.map(|a| a.7 != 0).unwrap_or(hide_bd_i != 0);
            let allow_voice = !is_blocked && acl_opt.map(|a| a.0 != 0).unwrap_or(allow_voice_i != 0);
            let allow_video = !is_blocked && acl_opt.map(|a| a.1 != 0).unwrap_or(allow_video_i != 0);
            let allow_calls = !is_blocked && acl_opt.map(|a| a.2 != 0).unwrap_or(allow_calls_i != 0);
            let allow_typing = !is_blocked && acl_opt.map(|a| a.3 != 0).unwrap_or(allow_typing_i != 0);
            let online = !hide_ls && state.ws_hub.is_account_online(&pid);
            let handle_str = handle_opt
                .as_deref()
                .filter(|s| !s.is_empty())
                .map(|s| if s.starts_with('@') { s.to_string() } else { format!("@{s}") })
                .unwrap_or_default();

            items.push(json!({
                "publicId": pid,
                "masterVkHex": master_vk,
                "online": online,
                "lastSeenSec": if hide_ls { 0 } else { last_active_at },
                "hideLastSeen": hide_ls,
                "hideAvatar": hide_av,
                "hideBio": hide_b,
                "hideBirthday": hide_bd,
                "allowVoice": allow_voice,
                "allowVideo": allow_video,
                "allowCalls": allow_calls,
                "allowTyping": allow_typing,
                "blocked": is_blocked,
                "displayName": if is_blocked { "" } else { display_name.as_str() },
                "handle": if is_blocked { "" } else { handle_str.as_str() },
                "bio": if hide_b { "" } else { bio.as_str() },
                "birthday": if hide_bd { "" } else { birthday.as_str() },
                "avatarSpec": if hide_av { "" } else { avatar_spec.as_str() }
            }));
        }
    }

    let _ = tx.send(
        json!({
            "type": "presence_snapshot",
            "items": items
        })
        .to_string(),
    );
}

fn flush_pending_read_receipts(
    state: &AppState,
    public_id: &str,
    tx: &mpsc::UnboundedSender<String>,
) {
    let rows: Vec<(String, String, String, i64)> = state
        .db
        .with_conn(|conn| {
            let mut stmt = conn.prepare(
                "SELECT from_id, from_master_vk_hex, last_read_id, read_at
                 FROM pending_read_receipts
                 WHERE target_id = ?1",
            )?;
            let mapped = stmt
                .query_map(params![public_id], |r| {
                    Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?))
                })?
                .filter_map(Result::ok)
                .collect();
            let _ = conn.execute(
                "DELETE FROM pending_read_receipts WHERE target_id = ?1",
                params![public_id],
            );
            Ok(mapped)
        })
        .unwrap_or_default();

    for (from_id, vk, last_read_id, read_at) in rows {
        let frame = json!({
            "type": "read_receipt",
            "from": from_id,
            "fromMasterVkHex": vk,
            "lastReadId": last_read_id,
            "readAt": read_at
        })
        .to_string();
        let _ = tx.send(frame);
    }
}

fn handle_peer_acl_sync(state: &AppState, owner_id: &str, val: &Value) {
    let raw_target = val
        .get("targetPublicId")
        .or_else(|| val.get("to"))
        .and_then(Value::as_str)
        .map(normalize_hex_id)
        .unwrap_or_default();
    let target_id = resolve_canonical_account_id(state, &raw_target);
    if target_id.is_empty() || target_id == owner_id {
        return;
    }
    let allow_voice = val.get("allowVoice").and_then(Value::as_bool).unwrap_or(true);
    let allow_video = val.get("allowVideo").and_then(Value::as_bool).unwrap_or(true);
    let allow_calls = val.get("allowCalls").and_then(Value::as_bool).unwrap_or(true);
    let allow_typing = val.get("allowTyping").and_then(Value::as_bool).unwrap_or(true);
    let hide_ls = val.get("hideLastSeen").and_then(Value::as_bool).unwrap_or(false);
    let hide_av = val.get("hideAvatar").and_then(Value::as_bool).unwrap_or(false);
    let hide_b = val.get("hideBio").and_then(Value::as_bool).unwrap_or(false);
    let hide_bd = val.get("hideBirthday").and_then(Value::as_bool).unwrap_or(false);
    let blocked = val.get("blocked").and_then(Value::as_bool).unwrap_or(false);
    let now = now_unix();

    let _ = state.db.with_conn(|conn| {
        conn.execute(
            "INSERT INTO peer_acl(
                owner_id, target_id, allow_voice, allow_video, allow_calls, allow_typing,
                hide_last_seen, hide_avatar, hide_bio, hide_birthday, blocked, updated_at
             ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
             ON CONFLICT(owner_id, target_id) DO UPDATE SET
                allow_voice = excluded.allow_voice,
                allow_video = excluded.allow_video,
                allow_calls = excluded.allow_calls,
                allow_typing = excluded.allow_typing,
                hide_last_seen = excluded.hide_last_seen,
                hide_avatar = excluded.hide_avatar,
                hide_bio = excluded.hide_bio,
                hide_birthday = excluded.hide_birthday,
                blocked = excluded.blocked,
                updated_at = excluded.updated_at",
            params![
                owner_id,
                target_id,
                allow_voice as i64,
                allow_video as i64,
                allow_calls as i64,
                allow_typing as i64,
                hide_ls as i64,
                hide_av as i64,
                hide_b as i64,
                hide_bd as i64,
                blocked as i64,
                now
            ],
        )?;
        Ok(())
    });

    let (master_vk_hex, _) = get_account_master_vk_and_hide_ls(state, owner_id);
    let frame = json!({
        "type": "peer_acl_updated",
        "publicId": owner_id,
        "masterVkHex": master_vk_hex,
        "allowVoice": !blocked && allow_voice,
        "allowVideo": !blocked && allow_video,
        "allowCalls": !blocked && allow_calls,
        "allowTyping": !blocked && allow_typing,
        "hideLastSeen": blocked || hide_ls,
        "hideAvatar": blocked || hide_av,
        "hideBio": blocked || hide_b,
        "hideBirthday": blocked || hide_bd,
        "blocked": blocked,
        "updatedAt": now
    })
    .to_string();
    state.ws_hub.send_to_account_devices(&target_id, &frame);
}

fn handle_profile_full_sync(
    state: &AppState,
    conn_id: u64,
    public_id: &str,
    val: &Value,
    tx: &mpsc::UnboundedSender<String>,
) {
    let now = now_unix();
    let opt_display_name = val
        .get("displayName")
        .and_then(Value::as_str)
        .map(|s| s.trim().chars().take(64).collect::<String>());
    let opt_bio = val
        .get("bio")
        .and_then(Value::as_str)
        .map(|s| s.trim().chars().take(280).collect::<String>());
    let opt_birthday = val
        .get("birthday")
        .and_then(Value::as_str)
        .map(|s| s.trim().chars().take(32).collect::<String>());
    let opt_hide_ls = val.get("hideLastSeen").and_then(Value::as_bool);
    let opt_hide_av = val.get("hideAvatar").and_then(Value::as_bool);
    let opt_hide_bio = val.get("hideBio").and_then(Value::as_bool);
    let opt_hide_bd = val.get("hideBirthday").and_then(Value::as_bool);
    let opt_allow_voice = val.get("allowVoice").and_then(Value::as_bool);
    let opt_allow_video = val.get("allowVideo").and_then(Value::as_bool);
    let opt_allow_calls = val.get("allowCalls").and_then(Value::as_bool);
    let opt_allow_typing = val.get("allowTyping").and_then(Value::as_bool);
    let online_hint = val.get("online").and_then(Value::as_bool).unwrap_or(true);
    let opt_handle_raw = val.get("handle").and_then(Value::as_str).map(str::trim);

    let mut handle_accepted = true;

    let _ = state.db.with_conn(|conn| {
        if let Some(ref dn) = opt_display_name {
            conn.execute(
                "UPDATE accounts SET display_name = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![dn, now, public_id],
            )?;
        }
        if let Some(ref b) = opt_bio {
            conn.execute(
                "UPDATE accounts SET bio = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![b, now, public_id],
            )?;
        }
        if let Some(ref bd) = opt_birthday {
            conn.execute(
                "UPDATE accounts SET birthday = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![bd, now, public_id],
            )?;
        }
        if let Some(hls) = opt_hide_ls {
            conn.execute(
                "UPDATE accounts SET hide_last_seen = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![hls as i64, now, public_id],
            )?;
        }
        if let Some(hav) = opt_hide_av {
            conn.execute(
                "UPDATE accounts SET hide_avatar = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![hav as i64, now, public_id],
            )?;
        }
        if let Some(hb) = opt_hide_bio {
            conn.execute(
                "UPDATE accounts SET hide_bio = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![hb as i64, now, public_id],
            )?;
        }
        if let Some(hbd) = opt_hide_bd {
            conn.execute(
                "UPDATE accounts SET hide_birthday = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![hbd as i64, now, public_id],
            )?;
        }
        if let Some(av) = opt_allow_voice {
            conn.execute(
                "UPDATE accounts SET allow_voice = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![av as i64, now, public_id],
            )?;
        }
        if let Some(avid) = opt_allow_video {
            conn.execute(
                "UPDATE accounts SET allow_video = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![avid as i64, now, public_id],
            )?;
        }
        if let Some(ac) = opt_allow_calls {
            conn.execute(
                "UPDATE accounts SET allow_calls = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![ac as i64, now, public_id],
            )?;
        }
        if let Some(at) = opt_allow_typing {
            conn.execute(
                "UPDATE accounts SET allow_typing = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![at as i64, now, public_id],
            )?;
        }
        conn.execute(
            "UPDATE accounts SET last_active_at = ?1 WHERE public_id = ?2",
            params![now, public_id],
        )?;

        if let Some(raw_h) = opt_handle_raw {
            let stripped = raw_h.trim_start_matches('@').trim();
            if stripped.is_empty() {
                conn.execute("DELETE FROM handles WHERE public_id = ?1", params![public_id])?;
            } else if let Ok(norm_h) = validate_and_normalize_handle(stripped) {
                let owner: Option<String> = conn
                    .query_row(
                        "SELECT public_id FROM handles WHERE handle_norm = ?1",
                        params![norm_h.norm],
                        |r| r.get(0),
                    )
                    .optional()?;
                if let Some(ref existing_owner) = owner {
                    if existing_owner != public_id {
                        handle_accepted = false;
                    }
                }
                if handle_accepted {
                    conn.execute("DELETE FROM handles WHERE public_id = ?1", params![public_id])?;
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
    });

    broadcast_peer_profile_per_viewer(state, public_id, Some(conn_id), online_hint, now);

    let _ = tx.send(
        json!({
            "type": "profile_sync_ack",
            "publicId": public_id,
            "handleAccepted": handle_accepted,
            "updatedAt": now
        })
        .to_string(),
    );
}
