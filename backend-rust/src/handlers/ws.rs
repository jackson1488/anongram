use std::collections::VecDeque;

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
const WS_AUTH_TIMEOUT_SECS: i64 = 10;
const WS_MAX_FRAME_BYTES: usize = 512 * 1024;
// Group snapshots can include 100 configured greetings and a separate join snapshot.
const MAX_GROUP_COMMAND_RESPONSE_BYTES: usize = 32 * 1024 * 1024;
const WS_MAX_FRAMES_PER_10S: usize = 60;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WrapEntry {
    target_device_id: String,
    wrapped_cek_b64: String,
    #[serde(default)]
    preview: String,
}

#[derive(Debug)]
struct PendingChallenge {
    public_id: String,
    device_id: String,
    nonce: String,
    expires_at: i64,
}

#[derive(Clone, Debug)]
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
    ws.max_message_size(WS_MAX_FRAME_BYTES)
        .on_upgrade(move |socket| handle_socket(socket, state))
        .into_response()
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

    let connected_at = now_unix();
    let mut is_link_watcher = false;
    let mut frame_timestamps: VecDeque<i64> = VecDeque::with_capacity(WS_MAX_FRAMES_PER_10S);
    let mut pending: Option<PendingChallenge> = None;
    let mut authed: Option<AuthSession> = None;

    while let Ok(Some(Ok(msg))) = tokio::time::timeout(
        std::time::Duration::from_secs(if authed.is_none() && !is_link_watcher {
            WS_AUTH_TIMEOUT_SECS as u64
        } else {
            12
        }),
        ws_receiver.next(),
    )
    .await
    {
        let now_frame = now_unix();
        if authed.is_none() && !is_link_watcher && (now_frame - connected_at) > WS_AUTH_TIMEOUT_SECS {
            let _ = tx.send(json!({ "error": "ws_auth_timeout" }).to_string());
            break;
        }
        while let Some(&front) = frame_timestamps.front() {
            if now_frame - front >= 10 {
                frame_timestamps.pop_front();
            } else {
                break;
            }
        }
        if frame_timestamps.len() >= WS_MAX_FRAMES_PER_10S {
            let _ = tx.send(json!({ "error": "ws_rate_limited" }).to_string());
            break;
        }
        frame_timestamps.push_back(now_frame);

        let text = match msg {
            Message::Text(t) => {
                if t.len() > WS_MAX_FRAME_BYTES {
                    let _ = tx.send(json!({ "error": "frame_too_large" }).to_string());
                    break;
                }
                t
            }
            Message::Binary(b) => {
                if b.len() > WS_MAX_FRAME_BYTES {
                    let _ = tx.send(json!({ "error": "frame_too_large" }).to_string());
                    break;
                }
                match String::from_utf8(b) {
                    Ok(s) => s,
                    Err(_) => {
                        let _ = tx.send(json!({ "error": "invalid_utf8" }).to_string());
                        continue;
                    }
                }
            }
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
                        is_link_watcher = true;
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

                        let effective_policy: Value = state
                            .db
                            .with_conn(|conn| {
                                conn.execute(
                                    "UPDATE accounts SET last_active_at = ?1 WHERE public_id = ?2",
                                    params![now, public_id],
                                )?;
                                conn.execute(
                                    "UPDATE devices SET last_seen_at = ?1 WHERE public_id = ?2 AND device_id = ?3",
                                    params![now, public_id, device_id],
                                )?;
                                let row: Option<(String, i64, i64, i64, i64, String)> = conn
                                    .query_row(
                                        "SELECT role, can_manage_devices, accept_calls, can_send, can_delete_everyone, policy_json
                                         FROM devices WHERE public_id = ?1 AND device_id = ?2",
                                        params![public_id, device_id],
                                        |r| {
                                            Ok((
                                                r.get(0)?,
                                                r.get(1)?,
                                                r.get(2)?,
                                                r.get(3)?,
                                                r.get(4)?,
                                                r.get(5)?,
                                            ))
                                        },
                                    )
                                    .optional()?;
                                let pol = if let Some((role, manage, calls, send, del, pjson)) = row {
                                    crate::handlers::auth_accounts::build_effective_device_policy(
                                        &role,
                                        manage != 0,
                                        calls != 0,
                                        send != 0,
                                        del != 0,
                                        &pjson,
                                    )
                                } else {
                                    crate::handlers::auth_accounts::build_effective_device_policy(
                                        "master", true, true, true, true, "{}",
                                    )
                                };
                                Ok(pol)
                            })
                            .unwrap_or_else(|_| {
                                crate::handlers::auth_accounts::build_effective_device_policy(
                                    "master", true, true, true, true, "{}",
                                )
                            });

                        let _ = tx.send(
                            json!({
                                "type": "auth_ack",
                                "publicId": public_id,
                                "deviceId": device_id,
                                "policy": effective_policy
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

            "group_command" => {
                if let Some(session) = authed.clone() {
                    let command_state = state.clone();
                    let tx = tx.clone();
                    tokio::spawn(async move {
                        let reply = handle_group_command(&command_state, &session, &val).await;
                        let _ = tx.send(reply.to_string());
                    });
                }
            }

            "group_invite_contact_result" => {
                if let Some(ref session) = authed {
                    if let Some(request_id) = val.get("requestId").and_then(Value::as_str) {
                        state.ws_hub.resolve_contact_invite(
                            request_id,
                            &session.public_id,
                            &session.device_id,
                            val.get("allowed").and_then(Value::as_bool) == Some(true),
                        );
                    }
                }
            }

            "group_envelope" => {
                let Some(ref sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                handle_group_envelope(&state, sess, &val, &tx);
            }

            "ack_up_to" => {
                let Some(ref sess) = authed else {
                    continue;
                };
                let ack_seq = val.get("serverSeq").and_then(Value::as_i64).unwrap_or(0);
                if ack_seq > 0 {
                    ack_offline_envelopes_up_to(&state, &sess.public_id, &sess.device_id, ack_seq);
                }
            }

            "ack_envelopes" => {
                let Some(ref sess) = authed else {
                    continue;
                };
                let seqs: Vec<i64> = val
                    .get("seqs")
                    .and_then(Value::as_array)
                    .map(|arr| arr.iter().filter_map(Value::as_i64).filter(|&s| s > 0).collect())
                    .unwrap_or_default();
                if !seqs.is_empty() {
                    ack_offline_envelopes_by_ids(&state, &sess.public_id, &sess.device_id, &seqs);
                }
            }

            "sync_since" => {
                let Some(ref sess) = authed else {
                    let _ = tx.send(json!({ "error": "unauthenticated" }).to_string());
                    continue;
                };
                let since_seq = val.get("sinceSeq").and_then(Value::as_i64).unwrap_or(0);
                let (frames, has_more) = fetch_offline_envelopes_paged(
                    &state,
                    &sess.public_id,
                    &sess.device_id,
                    Some(since_seq),
                    None,
                    None,
                    200,
                );
                for frame in frames {
                    let _ = tx.send(frame.to_string());
                }
                let _ = tx.send(json!({
                    "type": "sync_complete",
                    "hasMore": has_more
                }).to_string());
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
                let is_typing = val.get("isTyping").and_then(Value::as_bool).unwrap_or(true);
                let activity = val.get("activity").and_then(Value::as_str).unwrap_or("");
                let (master_vk_hex, _) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
                let group_targets: Option<Vec<String>> = if !raw_target.is_empty() {
                    state.db.with_conn(|conn| {
                        let is_member: Option<String> = conn
                            .query_row(
                                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2 LIMIT 1",
                                params![raw_target, sess.public_id],
                                |r| r.get(0),
                            )
                            .optional()?;
                        if is_member.is_none() {
                            return Ok(None);
                        }
                        let mut stmt = conn.prepare(
                            "SELECT public_id FROM group_members WHERE group_id = ?1 AND public_id != ?2",
                        )?;
                        let rows = stmt
                            .query_map(params![raw_target, sess.public_id], |r| r.get::<_, String>(0))?
                            .collect::<Result<Vec<_>, _>>()?;
                        Ok(Some(rows))
                    }).ok().flatten()
                } else {
                    None
                };
                if let Some(members) = group_targets {
                    let frame = json!({
                        "type": "typing",
                        "groupId": raw_target,
                        "from": sess.public_id,
                        "fromMasterVkHex": master_vk_hex,
                        "isTyping": is_typing,
                        "activity": activity,
                        "ts": now_unix()
                    })
                    .to_string();
                    for mid in members {
                        state.ws_hub.send_to_account_devices(&mid, &frame);
                    }
                } else if !target_id.is_empty() && !is_sender_blocked_by_recipient(&state, &target_id, &sess.public_id) {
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
                    .get("groupId")
                    .or_else(|| val.get("to"))
                    .or_else(|| val.get("targetPublicId"))
                    .and_then(Value::as_str)
                    .map(normalize_hex_id)
                    .unwrap_or_default();
                let (master_vk_hex, _) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
                let last_read_id = val.get("lastReadId").and_then(Value::as_str).unwrap_or("");
                let read_ids: Vec<String> = val
                    .get("readIds")
                    .and_then(Value::as_array)
                    .map(|arr| {
                        arr.iter()
                            .filter_map(Value::as_str)
                            .map(str::trim)
                            .filter(|s| !s.is_empty())
                            .take(200)
                            .map(ToString::to_string)
                            .collect()
                    })
                    .unwrap_or_default();
                let read_at = val.get("readAt").and_then(Value::as_i64).unwrap_or_else(now_unix);

                let group_targets: Option<Vec<String>> = if !raw_target.is_empty() {
                    state.db.with_conn(|conn| {
                        let is_member: Option<String> = conn
                            .query_row(
                                "SELECT role FROM group_members WHERE group_id = ?1 AND public_id = ?2 LIMIT 1",
                                params![raw_target, sess.public_id],
                                |r| r.get(0),
                            )
                            .optional()?;
                        if is_member.is_none() {
                            return Ok(None);
                        }
                        let mut stmt = conn.prepare(
                            "SELECT public_id FROM group_members WHERE group_id = ?1 AND public_id != ?2",
                        )?;
                        let rows = stmt
                            .query_map(params![raw_target, sess.public_id], |r| r.get::<_, String>(0))?
                            .collect::<Result<Vec<_>, _>>()?;
                        Ok(Some(rows))
                    }).ok().flatten()
                } else {
                    None
                };

                if let Some(members) = group_targets {
                    let frame = json!({
                        "type": "read_receipt",
                        "groupId": raw_target,
                        "from": sess.public_id,
                        "fromMasterVkHex": master_vk_hex,
                        "lastReadId": last_read_id,
                        "readIds": read_ids,
                        "readAt": read_at
                    })
                    .to_string();
                    for member_id in members {
                        if is_sender_blocked_by_recipient(&state, &member_id, &sess.public_id) {
                            continue;
                        }
                        let delivered = state.ws_hub.send_to_account_devices(&member_id, &frame);
                        if delivered.is_empty() {
                            let _ = state.db.with_conn(|conn| {
                                let existing_json: Option<String> = conn
                                    .query_row(
                                        "SELECT read_ids_json FROM pending_group_read_receipts WHERE target_id = ?1 AND group_id = ?2 AND from_id = ?3",
                                        params![member_id, raw_target, sess.public_id],
                                        |r| r.get(0),
                                    )
                                    .optional()?;
                                let mut merged: Vec<String> = existing_json
                                    .and_then(|raw| serde_json::from_str::<Vec<String>>(&raw).ok())
                                    .unwrap_or_default();
                                for id in &read_ids {
                                    if !merged.contains(id) {
                                        merged.push(id.clone());
                                    }
                                }
                                if merged.len() > 250 {
                                    let drain_n = merged.len() - 250;
                                    merged.drain(0..drain_n);
                                }
                                let merged_json = serde_json::to_string(&merged).unwrap_or_else(|_| "[]".to_string());
                                conn.execute(
                                    "INSERT INTO pending_group_read_receipts(target_id, group_id, from_id, from_master_vk_hex, last_read_id, read_at, read_ids_json)
                                     VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)
                                     ON CONFLICT(target_id, group_id, from_id) DO UPDATE SET
                                        from_master_vk_hex = excluded.from_master_vk_hex,
                                        last_read_id = excluded.last_read_id,
                                        read_at = excluded.read_at,
                                        read_ids_json = excluded.read_ids_json",
                                    params![member_id, raw_target, sess.public_id, master_vk_hex, last_read_id, read_at, merged_json],
                                )?;
                                Ok(())
                            });
                        }
                    }
                } else {
                    let target_id = resolve_canonical_account_id(&state, &raw_target);
                    if !target_id.is_empty() && !is_sender_blocked_by_recipient(&state, &target_id, &sess.public_id) {
                        let frame = json!({
                            "type": "read_receipt",
                            "from": sess.public_id,
                            "fromMasterVkHex": master_vk_hex,
                            "lastReadId": last_read_id,
                            "readIds": read_ids,
                            "readAt": read_at
                        })
                        .to_string();
                        let delivered = state.ws_hub.send_to_account_devices(&target_id, &frame);
                        if delivered.is_empty() {
                            let _ = state.db.with_conn(|conn| {
                                let existing_json: Option<String> = conn
                                    .query_row(
                                        "SELECT read_ids_json FROM pending_read_receipts WHERE target_id = ?1 AND from_id = ?2",
                                        params![target_id, sess.public_id],
                                        |r| r.get(0),
                                    )
                                    .optional()?;
                                let mut merged: Vec<String> = existing_json
                                    .and_then(|raw| serde_json::from_str::<Vec<String>>(&raw).ok())
                                    .unwrap_or_default();
                                for id in &read_ids {
                                    if !merged.contains(id) {
                                        merged.push(id.clone());
                                    }
                                }
                                if merged.len() > 250 {
                                    let drain_n = merged.len() - 250;
                                    merged.drain(0..drain_n);
                                }
                                let merged_json = serde_json::to_string(&merged).unwrap_or_else(|_| "[]".to_string());
                                conn.execute(
                                    "INSERT INTO pending_read_receipts(target_id, from_id, from_master_vk_hex, last_read_id, read_at, read_ids_json)
                                     VALUES(?1, ?2, ?3, ?4, ?5, ?6)
                                     ON CONFLICT(target_id, from_id) DO UPDATE SET
                                        from_master_vk_hex = excluded.from_master_vk_hex,
                                        last_read_id = excluded.last_read_id,
                                        read_at = excluded.read_at,
                                        read_ids_json = excluded.read_ids_json",
                                    params![target_id, sess.public_id, master_vk_hex, last_read_id, read_at, merged_json],
                                )?;
                                Ok(())
                            });
                        }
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
                let invite_policy = normalize_invite_policy(val.get("invitePolicy").and_then(Value::as_str));
                let now = now_unix();
                let _ = state.db.with_conn(|conn| {
                    conn.execute(
                        "UPDATE accounts
                         SET hide_last_seen = ?1, hide_avatar = ?2, hide_bio = ?3, hide_birthday = ?4,
                             allow_voice = ?5, allow_video = ?6, allow_calls = ?7, allow_typing = ?8,
                             invite_policy = ?9, last_active_at = ?10, updated_at = ?10
                         WHERE public_id = ?11",
                        params![
                            hide_last_seen as i64,
                            hide_avatar as i64,
                            hide_bio as i64,
                            hide_birthday as i64,
                            allow_voice as i64,
                            allow_video as i64,
                            allow_calls as i64,
                            allow_typing as i64,
                            invite_policy,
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
                if let Some(policy_json) = val.get("policyJson").and_then(Value::as_str).map(str::trim).filter(|s| !s.is_empty()) {
                    let sync_frame = json!({
                        "type": "self_privacy_sync",
                        "publicId": sess.public_id,
                        "senderDeviceId": sess.device_id,
                        "policyJson": policy_json
                    })
                    .to_string();
                    state.ws_hub.send_to_account_devices(&sess.public_id, &sync_frame);
                }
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
                state.ws_hub.set_device_foreground(
                    &sess.public_id,
                    &sess.device_id,
                    sess.conn_id,
                    online,
                );
                let effective_online = state.ws_hub.is_account_online(&sess.public_id);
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
                    conn.execute(
                        "UPDATE devices SET last_seen_at = ?1 WHERE public_id = ?2 AND device_id = ?3",
                        params![now, sess.public_id, sess.device_id],
                    )?;
                    Ok(())
                });
                let (master_vk_hex, db_hide_ls) = get_account_master_vk_and_hide_ls(&state, &sess.public_id);
                let hide_last_seen = explicit_hide_ls.unwrap_or(db_hide_ls);
                broadcast_presence_per_viewer(
                    &state,
                    &sess.public_id,
                    Some(sess.conn_id),
                    &master_vk_hex,
                    effective_online,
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

            let dev: Option<(String, String, i64, i64)> = conn
                .query_row(
                    "SELECT device_pk_hex, role, revoked, session_expires_at
                     FROM devices WHERE public_id = ?1 AND device_id = ?2",
                    params![public_id, device_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
                )
                .optional()?;
            let Some((dpk, role, revoked, session_expires_at)) = dev else {
                return Err(AppError::NotFound("device_not_found".to_string()));
            };
            if revoked != 0 {
                return Err(AppError::Forbidden("device_revoked".to_string()));
            }
            if !role.eq_ignore_ascii_case("master") && session_expires_at > 0 && session_expires_at <= now {
                let _ = conn.execute(
                    "UPDATE devices SET revoked = 1, revoked_at = CASE WHEN revoked_at > 0 THEN revoked_at ELSE ?3 END
                     WHERE public_id = ?1 AND device_id = ?2",
                    params![public_id, device_id, now],
                );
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

pub(crate) fn ack_offline_envelopes_up_to(
    state: &AppState,
    public_id: &str,
    device_id: &str,
    ack_seq: i64,
) {
    if ack_seq <= 0 {
        return;
    }
    let _ = state.db.with_conn(|conn| {
        conn.execute(
            "DELETE FROM offline_envelopes WHERE recipient_id = ?1 AND target_device_id = ?2 AND id <= ?3",
            params![public_id, device_id, ack_seq],
        )?;
        Ok(())
    });
}

pub(crate) fn ack_offline_envelopes_by_ids(
    state: &AppState,
    public_id: &str,
    device_id: &str,
    seqs: &[i64],
) {
    if seqs.is_empty() {
        return;
    }
    let _ = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "DELETE FROM offline_envelopes WHERE recipient_id = ?1 AND target_device_id = ?2 AND id = ?3",
        )?;
        for &seq in seqs {
            if seq > 0 {
                stmt.execute(params![public_id, device_id, seq])?;
            }
        }
        Ok(())
    });
}

pub(crate) fn fetch_offline_envelopes_paged(
    state: &AppState,
    public_id: &str,
    device_id: &str,
    since_seq: Option<i64>,
    ack_up_to: Option<i64>,
    ack_seqs: Option<&[i64]>,
    limit: usize,
) -> (Vec<Value>, bool) {
    if let Some(seqs) = ack_seqs {
        ack_offline_envelopes_by_ids(state, public_id, device_id, seqs);
    }
    if let Some(ack_seq) = ack_up_to {
        ack_offline_envelopes_up_to(state, public_id, device_id, ack_seq);
    }
    let since = since_seq.unwrap_or(0);
    let safe_limit = limit.clamp(1, 500) as i64;
    let query_limit = safe_limit + 1;
    let rows = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT id, sender_id, sender_device_id, shield_level, wrapped_cek_b64, ciphertext_b64, created_at, client_msg_id, group_id, group_epoch
             FROM offline_envelopes
             WHERE recipient_id = ?1 AND target_device_id = ?2 AND id > ?3 AND expires_at > ?5
               AND (group_id = '' OR EXISTS (
                   SELECT 1 FROM group_members gm
                   JOIN groups g ON g.group_id = gm.group_id
                   JOIN devices d ON d.public_id = gm.public_id AND d.device_id = ?2
                   WHERE gm.group_id = offline_envelopes.group_id AND gm.public_id = ?1
                   AND d.revoked = 0 AND (g.delivery_devices != 'MASTER_ONLY' OR d.role = 'master')
                   AND (d.session_expires_at = 0 OR d.session_expires_at > ?5)
                   AND (NOT EXISTS (SELECT 1 FROM group_roster_checkpoints c WHERE c.group_id = g.group_id)
                   OR EXISTS (SELECT 1 FROM group_roster_devices old
                       JOIN group_roster_devices active ON active.group_id = old.group_id AND active.public_id = old.public_id
                           AND active.device_id = old.device_id AND active.device_key = old.device_key
                       WHERE old.group_id = g.group_id AND old.epoch = offline_envelopes.group_epoch AND active.epoch = g.epoch
                       AND old.public_id = ?1 AND old.device_id = ?2 AND active.device_key = lower(d.device_pk_hex)
                       AND (SELECT count(*) FROM group_roster_devices kept WHERE kept.group_id = g.group_id
                           AND kept.public_id = old.public_id AND kept.device_id = old.device_id AND kept.device_key = old.device_key
                           AND kept.epoch BETWEEN old.epoch AND g.epoch) = g.epoch - old.epoch + 1))
               ))
             ORDER BY id ASC
             LIMIT ?4",
        )?;
        let mapper = |r: &rusqlite::Row<'_>| -> rusqlite::Result<(i64, String, String, String, String, String, i64, String, String, Option<i64>)> {
            Ok((
                r.get(0)?,
                r.get(1)?,
                r.get(2)?,
                r.get(3)?,
                r.get(4)?,
                r.get(5)?,
                r.get(6)?,
                r.get::<_, Option<String>>(7)?.unwrap_or_default(),
                r.get::<_, Option<String>>(8)?.unwrap_or_default(),
                r.get(9)?,
            ))
        };
        let items: Vec<_> = stmt
            .query_map(params![public_id, device_id, since, query_limit, now_unix()], mapper)?
            .collect::<Result<Vec<_>, _>>()?;
        Ok(items)
    });

    let mut out = Vec::new();
    let mut has_more = false;
    if let Ok(mut items) = rows {
        if items.len() > safe_limit as usize {
            has_more = true;
            items.truncate(safe_limit as usize);
        }
        for (id, sender_id, sender_device_id, shield_level, wrapped_cek_b64, ciphertext_b64, created_at, client_msg_id, group_id, group_epoch) in items {
            let mut obj = json!({
                "type": "envelope",
                "serverSeq": id,
                "recipientId": public_id,
                "targetDeviceId": device_id,
                "senderId": sender_id,
                "senderDeviceId": sender_device_id,
                "shieldLevel": shield_level,
                "wrappedCekB64": wrapped_cek_b64,
                "ciphertextB64": ciphertext_b64,
                "timestamp": created_at
            });
            if !client_msg_id.is_empty() {
                if let Some(m) = obj.as_object_mut() {
                    m.insert("clientMsgId".to_string(), json!(client_msg_id));
                }
            }
            if !group_id.is_empty() {
                if let Some(m) = obj.as_object_mut() {
                    m.insert("groupId".to_string(), json!(group_id));
                    if let Some(epoch) = group_epoch {
                        m.insert("epoch".to_string(), json!(epoch));
                    }
                }
            }
            out.push(obj);
        }
    }
    (out, has_more)
}

pub(crate) fn fetch_offline_envelopes(
    state: &AppState,
    public_id: &str,
    device_id: &str,
    since_seq: Option<i64>,
    ack_up_to: Option<i64>,
) -> Vec<Value> {
    fetch_offline_envelopes_paged(state, public_id, device_id, since_seq, ack_up_to, None, 200).0
}

pub(crate) fn pop_offline_envelopes(
    state: &AppState,
    public_id: &str,
    device_id: &str,
) -> Vec<Value> {
    // Non-destructive read: envelopes remain queued until explicitly ACKed after local DB commit.
    fetch_offline_envelopes_paged(state, public_id, device_id, Some(0), None, None, 200).0
}

fn flush_offline_envelopes(
    state: &AppState,
    public_id: &str,
    device_id: &str,
    tx: &mpsc::UnboundedSender<String>,
) {
    for frame in pop_offline_envelopes(state, public_id, device_id) {
        let _ = tx.send(frame.to_string());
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

fn is_sender_blocked_by_recipient(state: &AppState, recipient_id: &str, sender_id: &str) -> bool {
    if recipient_id.is_empty() || sender_id.is_empty() || recipient_id == sender_id {
        return false;
    }
    state
        .db
        .with_conn(|conn| {
            let blocked: Option<i64> = conn
                .query_row(
                    "SELECT blocked FROM peer_acl WHERE owner_id = ?1 AND target_id = ?2 LIMIT 1",
                    params![recipient_id, sender_id],
                    |r| r.get(0),
                )
                .optional()?;
            Ok(blocked.unwrap_or(0) != 0)
        })
        .unwrap_or(false)
}

pub(crate) fn deliver_multi_envelope(
    state: &AppState,
    sender_id: &str,
    sender_device_id: &str,
    val: &Value,
) -> Result<(usize, usize), &'static str> {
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
    let wraps: Vec<WrapEntry> = serde_json::from_value(wraps_val).map_err(|_| "invalid_wraps")?;

    if recipient_id.is_empty() || ciphertext_b64.is_empty() || wraps.is_empty() {
        return Err("invalid_multi_envelope");
    }
    if !is_recipient_active(state, &recipient_id) {
        return Err("recipient_unavailable");
    }
    if is_sender_blocked_by_recipient(state, &recipient_id, sender_id) {
        // Silent drop: neither persist in offline_envelopes nor deliver to victim devices,
        // and avoid returning an error oracle to the blocked sender.
        return Ok((0, 0));
    }

    let now = now_unix();
    let expires_at = now + OFFLINE_ENVELOPE_TTL_SECS;
    let client_msg_tag = val
        .get("clientMsgTag")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_string();
    let chat_tag = val
        .get("chatTag")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_string();
    let retract_msg_tag = val
        .get("retractMsgTag")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_string();
    let retract_chat_tag = val
        .get("retractChatTag")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_string();
    let retract_before_ts = val
        .get("retractBeforeTs")
        .and_then(Value::as_i64)
        .unwrap_or(now);

    let client_msg_id = val
        .get("clientMsgId")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_string();
    let is_retract = !retract_msg_tag.is_empty() || !retract_chat_tag.is_empty();
    let master_dev_id: String = sender_id.chars().take(32).collect();
    if sender_device_id != "master" && sender_device_id != master_dev_id {
        let perm_err = state.db.with_conn(|conn| {
            let row: Option<(i64, i64, i64)> = conn
                .query_row(
                    "SELECT revoked, can_send, can_delete_everyone FROM devices WHERE public_id = ?1 AND device_id = ?2",
                    params![sender_id, sender_device_id],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                )
                .optional()?;
            Ok(row)
        });
        if let Ok(Some((revoked, can_send, can_delete_everyone))) = perm_err {
            if revoked != 0 {
                return Err("device_revoked");
            }
            if can_send == 0 {
                return Err("forbidden_device_cannot_send");
            }
            if is_retract && can_delete_everyone == 0 {
                return Err("forbidden_device_cannot_delete");
            }
        }
    }

    // A queued ratchet packet may establish the session required to open the
    // subsequent deletion. Both frames must reach the recipient in order.
    if !retract_msg_tag.is_empty() {
        let _ = state.db.with_conn(|conn| {
            conn.execute(
                "UPDATE offline_envelopes SET push_preview = '' WHERE sender_id = ?1 AND recipient_id = ?2 AND client_msg_tag = ?3 AND push_preview <> ''",
                params![sender_id, recipient_id, retract_msg_tag],
            )?;
            conn.execute(
                "DELETE FROM offline_envelopes WHERE sender_id = ?1 AND recipient_id = ?2 AND client_msg_tag = ?3 AND shield_level != 'dr_v1'",
                params![sender_id, recipient_id, retract_msg_tag],
            )?;
            Ok(())
        });
    }
    if !retract_chat_tag.is_empty() {
        let _ = state.db.with_conn(|conn| {
            conn.execute(
                "UPDATE offline_envelopes SET push_preview = '' WHERE sender_id = ?1 AND recipient_id = ?2 AND chat_tag = ?3 AND created_at <= ?4 AND push_preview <> ''",
                params![sender_id, recipient_id, retract_chat_tag, retract_before_ts],
            )?;
            conn.execute(
                "DELETE FROM offline_envelopes WHERE sender_id = ?1 AND recipient_id = ?2 AND chat_tag = ?3 AND created_at <= ?4 AND shield_level != 'dr_v1'",
                params![sender_id, recipient_id, retract_chat_tag, retract_before_ts],
            )?;
            Ok(())
        });
    }

    let is_ephemeral = val.get("ephemeral").and_then(Value::as_bool).unwrap_or(false)
        && recipient_id == sender_id;
    let mut delivered_count = 0usize;
    let mut queued_count = 0usize;

    for wrap in wraps {
        let target_device_id = normalize_hex_id(&wrap.target_device_id);
        if target_device_id.is_empty() {
            continue;
        }

        if is_ephemeral {
            let outbound = json!({
                "type": "envelope",
                "serverSeq": 0,
                "recipientId": recipient_id,
                "targetDeviceId": target_device_id,
                "senderId": sender_id,
                "senderDeviceId": sender_device_id,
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
            }
            continue;
        }

        let seq_res = state.db.with_conn(|conn| {
            if !client_msg_id.is_empty() {
                let existing: Option<i64> = conn
                    .query_row(
                        "SELECT id FROM offline_envelopes
                         WHERE sender_id = ?1 AND recipient_id = ?2 AND target_device_id = ?3 AND client_msg_id = ?4
                         LIMIT 1",
                        params![sender_id, recipient_id, target_device_id, client_msg_id],
                        |r| r.get(0),
                    )
                    .optional()?;
                if let Some(existing_id) = existing {
                    return Ok(existing_id);
                }
            }
            let preview = if shield_level == "dr_v1" && recipient_id != sender_id &&
                !client_msg_tag.is_empty() && !client_msg_id.is_empty() && wrap.preview.len() <= 4096 {
                wrap.preview.as_str()
            } else { "" };
            conn.execute(
                "INSERT INTO offline_envelopes(
                    recipient_id, target_device_id, sender_id, sender_device_id,
                    shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at,
                    client_msg_tag, chat_tag, client_msg_id, push_preview
                 ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)",
                params![
                    recipient_id,
                    target_device_id,
                    sender_id,
                    sender_device_id,
                    shield_level,
                    wrap.wrapped_cek_b64,
                    ciphertext_b64,
                    now,
                    expires_at,
                    client_msg_tag,
                    chat_tag,
                    client_msg_id,
                    preview,
                ],
            )?;
            Ok(conn.last_insert_rowid())
        });

        let Ok(server_seq) = seq_res else {
            continue;
        };

        let mut outbound_val = json!({
            "type": "envelope",
            "serverSeq": server_seq,
            "recipientId": recipient_id,
            "targetDeviceId": target_device_id,
            "senderId": sender_id,
            "senderDeviceId": sender_device_id,
            "shieldLevel": shield_level,
            "notificationHint": !client_msg_tag.is_empty() && !is_retract && recipient_id != sender_id,
            "wrappedCekB64": wrap.wrapped_cek_b64,
            "ciphertextB64": ciphertext_b64,
            "timestamp": now
        });
        if !client_msg_id.is_empty() {
            if let Some(m) = outbound_val.as_object_mut() {
                m.insert("clientMsgId".to_string(), json!(client_msg_id));
            }
        }
        let sent = state.ws_hub.send_to_device(&recipient_id, &target_device_id, &outbound_val.to_string());
        if sent {
            delivered_count += 1;
        } else {
            queued_count += 1;
        }
        if !client_msg_tag.is_empty() && !is_retract && recipient_id != sender_id {
            tracing::debug!(stage = "envelope_created", server_seq);
            crate::fcm::schedule(state, &recipient_id, &target_device_id, sent);
        }
    }

    Ok((delivered_count, queued_count))
}

async fn handle_group_command(state: &AppState, session: &AuthSession, frame: &Value) -> Value {
    let id = frame.get("requestId").and_then(Value::as_str).unwrap_or("");
    let mut response = json!({"type": "group_command_result", "requestId": id});
    let mut reply = |status: u16, body: Value| {
        response["status"] = json!(status);
        response["body"] = body;
        response.clone()
    };
    if !id.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-') || id.len() != 36 {
        return reply(400, json!({"error": "invalid_group_command_id"}));
    }
    let Some(body) = frame.get("body") else {
        return reply(400, json!({"error": "missing_group_command_body"}));
    };
    if body.get("publicId").and_then(Value::as_str).map(normalize_hex_id).as_deref() != Some(session.public_id.as_str()) ||
        body.get("deviceId").and_then(Value::as_str).map(normalize_hex_id).as_deref() != Some(session.device_id.as_str()) {
        return reply(403, json!({"error": "group_command_session_mismatch"}));
    }
    if let Err(err) = state.rate_limiter.check_rate("group_ws", &session.public_id, 60, 60) {
        let http = err.into_response();
        let status = http.status().as_u16();
        let bytes = axum::body::to_bytes(http.into_body(), WS_MAX_FRAME_BYTES).await.unwrap_or_default();
        return reply(status, serde_json::from_slice(&bytes).unwrap_or_else(|_| json!({"error": "group_command_rate_limit"})));
    }
    macro_rules! run_group {
        ($handler:ident) => {
            match serde_json::from_value(body.clone()) {
                Ok(value) => crate::handlers::groups::$handler(State(state.clone()), axum::Json(value)).await.into_response(),
                Err(_) => AppError::BadRequest("invalid_group_command_body".into()).into_response(),
            }
        };
    }
    let http = match frame.get("path").and_then(Value::as_str).unwrap_or("") {
        "/api/v1/groups/create" => run_group!(create_group),
        "/api/v1/groups/update" => run_group!(update_group),
        "/api/v1/groups/delete" => run_group!(delete_group),
        "/api/v1/groups/snapshot" => run_group!(get_group_snapshot),
        "/api/v1/groups/roster/confirm" => run_group!(confirm_roster),
        "/api/v1/groups/roster/history" => run_group!(roster_history),
        "/api/v1/groups/my" => run_group!(list_my_groups),
        "/api/v1/groups/member" => run_group!(manage_group_member),
        "/api/v1/groups/transfer-ownership" => run_group!(transfer_ownership),
        "/api/v1/groups/invite/create" => run_group!(create_invite),
        "/api/v1/groups/invite/join" => run_group!(join_by_invite),
        "/api/v1/groups/invite/revoke" => run_group!(revoke_invite),
        "/api/v1/groups/recent-actions" => run_group!(get_recent_actions),
        "/api/v1/groups/event" => run_group!(log_group_event),
        "/api/v1/groups/messages/moderate" => run_group!(moderate_group_messages),
        "/api/v1/groups/greeting" => run_group!(update_group_greeting),
        "/api/v1/groups/join-requests/decide" => run_group!(decide_join_request),
        _ => return reply(404, json!({"error": "unsupported_group_command"})),
    };
    let status = http.status().as_u16();
    let bytes = axum::body::to_bytes(http.into_body(), MAX_GROUP_COMMAND_RESPONSE_BYTES).await.unwrap_or_default();
    match serde_json::from_slice(&bytes) {
        Ok(body) => reply(status, body),
        Err(_) => reply(500, json!({"error": "invalid_group_command_response"})),
    }
}

fn handle_group_envelope(
    state: &AppState,
    sess: &AuthSession,
    val: &Value,
    tx: &mpsc::UnboundedSender<String>,
) {
    let client_msg_id = val
        .get("clientMsgId")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim();
    match deliver_group_envelope(state, &sess.public_id, &sess.device_id, val) {
        Ok((delivered_count, queued_count, already_accepted)) => {
            let mut ack = json!({
                "type": "ack",
                "alreadyAccepted": already_accepted,
                "groupId": val.get("groupId"),
                "groupControl": val.get("shieldLevel").and_then(Value::as_str) == Some("pq_v2_group_control"),
                "delivered": delivered_count > 0,
                "deliveredCount": delivered_count,
                "queuedCount": queued_count
            });
            if !client_msg_id.is_empty() {
                if let Some(m) = ack.as_object_mut() {
                    m.insert("clientMsgId".to_string(), json!(client_msg_id));
                }
            }
            let _ = tx.send(ack.to_string());
        }
        Err(err) => {
            let mut err_obj = match err {
                AppError::TooManyRequests { message, locked_until, retry_after_seconds } =>
                    json!({"error": message, "lockedUntil": locked_until, "retryAfterSeconds": retry_after_seconds}),
                AppError::BadRequest(message) | AppError::Conflict(message) | AppError::Forbidden(message) =>
                    json!({"error": message}),
                _ => json!({"error": "group_delivery_unavailable"}),
            };
            err_obj["groupId"] = val.get("groupId").cloned().unwrap_or(Value::Null);
            if !client_msg_id.is_empty() {
                if let Some(m) = err_obj.as_object_mut() {
                    m.insert("clientMsgId".to_string(), json!(client_msg_id));
                }
            }
            let _ = tx.send(err_obj.to_string());
        }
    }
}

pub(crate) fn deliver_group_envelope(
    state: &AppState,
    sender_id: &str,
    sender_device_id: &str,
    val: &Value,
) -> Result<(usize, usize, bool), AppError> {
    let group_id = val
        .get("groupId")
        .and_then(Value::as_str)
        .map(normalize_hex_id)
        .unwrap_or_default();
    let shield_level = val
        .get("shieldLevel")
        .and_then(Value::as_str)
        .unwrap_or("pq_v2_pairwise");
    let ciphertext_b64 = val
        .get("ciphertextB64")
        .and_then(Value::as_str)
        .unwrap_or("");
    let default_wrapped = val
        .get("wrappedCekB64")
        .and_then(Value::as_str)
        .unwrap_or("");
    let client_msg_id = val
        .get("clientMsgId")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim()
        .to_string();

    if group_id.is_empty() || ciphertext_b64.is_empty() || client_msg_id.is_empty()
        || client_msg_id.len() > 128
        || !matches!(shield_level, "pq_v2_pairwise" | "pq_v2_sender_key" | "pq_v2_group_control")
    {
        return Err(AppError::BadRequest("invalid_group_envelope".into()));
    }
    let is_control = shield_level == "pq_v2_group_control";
    let now = now_unix();
    let expires_at = now + OFFLINE_ENVELOPE_TTL_SECS;
    let chat_tag = format!("group:{group_id}");

    let mut per_recipient_wraps = std::collections::HashMap::<(String, String), String>::new();
    if let Some(arr) = val.get("wraps").and_then(Value::as_array) {
        for item in arr {
            let rid = item
                .get("recipientId")
                .and_then(Value::as_str)
                .map(normalize_hex_id)
                .unwrap_or_default();
            let target = item.get("targetDeviceId").and_then(Value::as_str)
                .map(normalize_hex_id).unwrap_or_default();
            let wcek = item
                .get("wrappedCekB64")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string();
            if !rid.is_empty() && !wcek.is_empty() {
                per_recipient_wraps.insert((rid, target), wcek);
            }
        }
    }

    let queued = state.db.with_conn(|connection| {
        let tx = connection.transaction()?;
        let membership: Option<(String, i64, i64, String, String)> = tx.query_row(
            "SELECT gm.role, g.epoch, g.slow_mode_seconds, g.encryption_mode, g.delivery_devices FROM group_members gm
             JOIN groups g ON g.group_id = gm.group_id WHERE gm.group_id = ?1 AND gm.public_id = ?2",
            params![group_id, sender_id],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?)),
        ).optional()?;
        let Some((role, epoch, slow_mode, mode, delivery_devices)) = membership else {
            return Err(AppError::Forbidden("not_group_member".into()));
        };
        if val.get("epoch").and_then(Value::as_i64) != Some(epoch) {
            return Err(AppError::Conflict("stale_group_epoch".into()));
        }
        let checkpoint: Option<(i64, String)> = tx.query_row(
            "SELECT epoch, digest FROM group_roster_checkpoints WHERE group_id = ?1 ORDER BY epoch DESC LIMIT 1",
            [&group_id], |row| Ok((row.get(0)?, row.get(1)?)),
        ).optional()?;
        if let Some((checkpoint_epoch, digest)) = &checkpoint {
            if *checkpoint_epoch != epoch || val.get("rosterDigest").and_then(Value::as_str) != Some(digest.as_str()) {
                return Err(AppError::Conflict("group_roster_not_confirmed".into()));
            }
            let approved: Option<String> = tx.query_row(
                "SELECT device_key FROM group_roster_devices WHERE group_id = ?1 AND epoch = ?2 AND public_id = ?3 AND device_id = ?4",
                params![group_id, epoch, sender_id, sender_device_id], |row| row.get(0),
            ).optional()?;
            let Some(key) = approved else {
                return Err(AppError::Forbidden("group_device_not_allowed".into()));
            };
            let valid_signature = (|| {
                let raw = BASE64.decode(ciphertext_b64).ok()?;
                let packet: Value = serde_json::from_slice(&raw).ok()?;
                if packet["epoch"].as_i64()? != epoch { return None; }
                let ciphertext = packet["ct"].as_str()?;
                let sig: [u8; 64] = BASE64.decode(packet["signature"].as_str()?).ok()?.try_into().ok()?;
                let key: [u8; 32] = hex::decode(key).ok()?.try_into().ok()?;
                let transcript = format!("ANONGRAM_GROUP_DEVICE_V1|{group_id}|{sender_id}|{sender_device_id}|{epoch}|{digest}|{shield_level}|{ciphertext}");
                crypto::sign::verify_ed25519_raw(&key, transcript.as_bytes(), &sig).ok()
            })();
            if valid_signature.is_none() { return Err(AppError::Forbidden("invalid_group_device_signature".into())); }
        }
        if delivery_devices != "LEGACY" {
            if (mode == "PAIRWISE" && shield_level == "pq_v2_sender_key")
                || (mode == "SENDER_KEYS" && shield_level == "pq_v2_pairwise") {
                return Err(AppError::Conflict("invalid_group_encryption_mode".into()));
            }
            let permitted: bool = tx.query_row(
                "SELECT EXISTS(SELECT 1 FROM devices
                 WHERE public_id = ?1 AND device_id = ?2 AND revoked = 0 AND (?3 != 'MASTER_ONLY' OR role = 'master')
                   AND (session_expires_at = 0 OR session_expires_at > ?4))",
                params![sender_id, sender_device_id, delivery_devices, now], |row| row.get(0)
            )?;
            if !permitted {
                return Err(AppError::Forbidden("group_device_not_allowed".into()));
            }
        }
        let last_accepted: Option<i64> = tx.query_row(
            "SELECT accepted_at FROM group_send_receipts
             WHERE group_id = ?1 AND public_id = ?2 AND client_message_id = ?3",
            params![group_id, sender_id, client_msg_id],
            |row| row.get(0),
        ).optional()?;
        if last_accepted.is_some() {
            return Ok((true, Vec::new()));
        }
        let slow_mode_applies = !is_control && slow_mode > 0 && !matches!(role.as_str(), "OWNER" | "ADMIN");
        if slow_mode_applies {
            let last: Option<i64> = tx.query_row(
                "SELECT MAX(accepted_at) FROM group_send_receipts WHERE group_id = ?1 AND public_id = ?2 AND is_control = 0",
                params![group_id, sender_id], |row| row.get(0),
            )?;
            if let Some(until) = last.map(|last| last.saturating_add(slow_mode)).filter(|until| *until > now) {
                return Err(AppError::TooManyRequests {
                    message: "group_slow_mode".into(), locked_until: until, retry_after_seconds: until - now,
                });
            }
        }
        let devices: Vec<(String, String)> = {
            let mut stmt = tx.prepare(
                "SELECT gm.public_id, d.device_id FROM group_members gm
                 JOIN devices d ON d.public_id = gm.public_id
                 WHERE gm.group_id = ?1 AND d.revoked = 0 AND (?2 != 'MASTER_ONLY' OR d.role = 'master')
                 AND (d.session_expires_at = 0 OR d.session_expires_at > ?5)
                 AND (NOT ?3 OR EXISTS (SELECT 1 FROM group_roster_devices rd WHERE rd.group_id = gm.group_id
                     AND rd.public_id = gm.public_id AND rd.device_id = d.device_id AND rd.epoch = ?4
                     AND rd.device_key = lower(d.device_pk_hex)))",
            )?;
            let rows = stmt.query_map(params![group_id, delivery_devices, checkpoint.is_some(), epoch, now], |row| Ok((row.get(0)?, row.get(1)?)))?
                .collect::<Result<Vec<_>, _>>()?;
            rows
        };
        let has_other_device = devices.iter().any(|(recipient, id)| recipient != sender_id || id != sender_device_id);
        let mut queued = Vec::new();
        for (recipient, device) in devices {
            if recipient == sender_id && device == sender_device_id {
                continue;
            }
            let wrap = if delivery_devices == "LEGACY" {
                per_recipient_wraps.get(&(recipient.clone(), String::new()))
                    .map(String::as_str).unwrap_or(default_wrapped)
            } else {
                per_recipient_wraps.get(&(recipient.clone(), device.clone())).map(String::as_str).unwrap_or("")
            };
            if wrap.is_empty() && (shield_level == "pq_v2_pairwise" || is_control) {
                continue;
            }
            tx.execute(
                "INSERT INTO offline_envelopes(
                    recipient_id, target_device_id, sender_id, sender_device_id, shield_level,
                    wrapped_cek_b64, ciphertext_b64, created_at, expires_at, client_msg_tag,
                    chat_tag, client_msg_id, group_id, group_epoch
                 ) VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, '', ?10, ?11, ?12, ?13)",
                params![recipient, device, sender_id, sender_device_id, shield_level, wrap,
                    ciphertext_b64, now, expires_at, chat_tag, client_msg_id, group_id, epoch],
            )?;
            queued.push((tx.last_insert_rowid(), recipient, device, wrap.to_string()));
        }
        if delivery_devices != "LEGACY" && has_other_device && queued.is_empty() {
            return Err(AppError::BadRequest("group_device_wraps_required".into()));
        }
        if !queued.is_empty() {
            tx.execute(
                "INSERT INTO group_send_receipts(group_id, public_id, client_message_id, accepted_at, is_control)
                 VALUES(?1, ?2, ?3, ?4, ?5)",
                params![group_id, sender_id, client_msg_id, now, is_control],
            )?;
        }
        tx.commit()?;
        Ok((false, queued))
    })?;
    let (already_accepted, frames) = queued;
    if already_accepted {
        return Ok((0, 0, true));
    }
    let queued_count = frames.len();
    let mut delivered_count = 0;
    for (seq, recipient_id, target_device_id, wrapped_cek) in frames {
        let mut outbound = json!({
            "type": "envelope",
            "serverSeq": seq,
            "recipientId": recipient_id,
            "targetDeviceId": target_device_id,
            "senderId": sender_id,
            "senderDeviceId": sender_device_id,
            "shieldLevel": shield_level,
            "wrappedCekB64": wrapped_cek,
            "ciphertextB64": ciphertext_b64,
            "groupId": group_id,
            "notificationHint": !is_control && recipient_id != sender_id,
            "epoch": val.get("epoch"),
            "timestamp": now
        });
        if !client_msg_id.is_empty() {
            if let Some(m) = outbound.as_object_mut() {
                m.insert("clientMsgId".to_string(), json!(client_msg_id));
            }
        }
        let delivered = state.db.with_conn(|conn| {
            // A membership or device revocation may have deleted the queued copy after commit.
            let eligible: bool = conn.query_row(
                "SELECT EXISTS(SELECT 1 FROM offline_envelopes WHERE id = ?1)",
                params![seq], |row| row.get(0),
            )?;
            Ok(eligible && state.ws_hub.send_to_device(&recipient_id, &target_device_id, &outbound.to_string()))
        })?;
        if delivered {
            delivered_count += 1;
        }
        if !is_control && recipient_id != sender_id {
            tracing::debug!(stage = "envelope_created", server_seq = seq);
            crate::fcm::schedule(state, &recipient_id, &target_device_id, delivered);
        }
    }

    Ok((delivered_count, queued_count, false))
}

fn handle_multi_envelope(
    state: &AppState,
    sess: &AuthSession,
    val: &Value,
    tx: &mpsc::UnboundedSender<String>,
) {
    let client_msg_id = val
        .get("clientMsgId")
        .and_then(Value::as_str)
        .unwrap_or("")
        .trim();
    match deliver_multi_envelope(state, &sess.public_id, &sess.device_id, val) {
        Ok((delivered_count, queued_count)) => {
            let mut ack = json!({
                "type": "ack",
                "delivered": delivered_count > 0,
                "deliveredCount": delivered_count,
                "queuedCount": queued_count
            });
            if !client_msg_id.is_empty() {
                if let Some(m) = ack.as_object_mut() {
                    m.insert("clientMsgId".to_string(), json!(client_msg_id));
                }
            }
            let _ = tx.send(ack.to_string());
        }
        Err(err) => {
            let mut err_obj = json!({ "error": err });
            if !client_msg_id.is_empty() {
                if let Some(m) = err_obj.as_object_mut() {
                    m.insert("clientMsgId".to_string(), json!(client_msg_id));
                }
            }
            let _ = tx.send(err_obj.to_string());
        }
    }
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
    if is_sender_blocked_by_recipient(state, &recipient_id, &sess.public_id) {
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
            db_hide_av
        } else if let Some(acl) = acls.get(&viewer_id) {
            acl.blocked || acl.hide_av
        } else {
            db_hide_av
        };
        let mask_av = !is_self && hide_av;
        let frame = json!({
            "type": "profile_avatar_updated",
            "publicId": owner_id,
            "masterVkHex": master_vk_hex,
            "avatarSpec": if mask_av { "" } else { spec },
            "avatarsJson": if mask_av { "[]" } else { avatars_json },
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
        invite_policy: String,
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
                        a.invite_policy, a.last_active_at, h.handle_display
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
                        invite_policy: r.get(13)?,
                        last_active_at: r.get(14)?,
                        handle: r.get(15)?,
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
            row.hide_last_seen != 0
        } else {
            is_blocked || acl_opt.map(|a| a.hide_ls).unwrap_or(row.hide_last_seen != 0)
        };
        let hide_av = if is_self {
            row.hide_avatar != 0
        } else {
            is_blocked || acl_opt.map(|a| a.hide_av).unwrap_or(row.hide_avatar != 0)
        };
        let hide_b = if is_self {
            row.hide_bio != 0
        } else {
            is_blocked || acl_opt.map(|a| a.hide_b).unwrap_or(row.hide_bio != 0)
        };
        let hide_bd = if is_self {
            row.hide_birthday != 0
        } else {
            is_blocked || acl_opt.map(|a| a.hide_bd).unwrap_or(row.hide_birthday != 0)
        };
        let allow_voice = if is_self {
            row.allow_voice != 0
        } else {
            !is_blocked && acl_opt.map(|a| a.allow_voice).unwrap_or(row.allow_voice != 0)
        };
        let allow_video = if is_self {
            row.allow_video != 0
        } else {
            !is_blocked && acl_opt.map(|a| a.allow_video).unwrap_or(row.allow_video != 0)
        };
        let allow_calls = if is_self {
            row.allow_calls != 0
        } else {
            !is_blocked && acl_opt.map(|a| a.allow_calls).unwrap_or(row.allow_calls != 0)
        };
        let allow_typing = if is_self {
            row.allow_typing != 0
        } else {
            !is_blocked && acl_opt.map(|a| a.allow_typing).unwrap_or(row.allow_typing != 0)
        };
        let mask_ls = !is_self && hide_ls;
        let mask_av = !is_self && hide_av;
        let mask_b = !is_self && hide_b;
        let mask_bd = !is_self && hide_bd;

        let frame = json!({
            "type": "peer_profile_updated",
            "publicId": public_id,
            "masterVkHex": row.master_vk_hex,
            "displayName": if is_blocked { "" } else { row.display_name.as_str() },
            "handle": if is_blocked { "" } else { handle_str.as_str() },
            "bio": if mask_b { "" } else { row.bio.as_str() },
            "birthday": if mask_bd { "" } else { row.birthday.as_str() },
            "avatarSpec": if mask_av { "" } else { row.avatar_spec.as_str() },
            "online": !mask_ls && online_account,
            "lastSeenSec": if mask_ls { 0 } else { row.last_active_at.max(now) },
            "hideLastSeen": hide_ls,
            "hideAvatar": hide_av,
            "hideBio": hide_b,
            "hideBirthday": hide_bd,
            "allowVoice": allow_voice,
            "allowVideo": allow_video,
            "allowCalls": allow_calls,
            "allowTyping": allow_typing,
            "invitePolicy": if is_blocked { "NOBODY" } else { row.invite_policy.as_str() },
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
                                a.last_active_at, h.handle_display, a.invite_policy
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
                                r.get::<_, String>(17)?,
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
                invite_policy,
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
                "invitePolicy": if is_blocked { "NOBODY" } else { invite_policy.as_str() },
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
    let rows: Vec<(String, String, String, String, i64, String)> = state
        .db
        .with_conn(|conn| {
            let mut out: Vec<(String, String, String, String, i64, String)> = Vec::new();
            let mut stmt = conn.prepare(
                "SELECT from_id, from_master_vk_hex, last_read_id, read_at, read_ids_json
                 FROM pending_read_receipts
                 WHERE target_id = ?1",
            )?;
            for r in stmt
                .query_map(params![public_id], |r| {
                    Ok((
                        String::new(),
                        r.get(0)?,
                        r.get(1)?,
                        r.get(2)?,
                        r.get(3)?,
                        r.get::<_, Option<String>>(4)?.unwrap_or_else(|| "[]".to_string()),
                    ))
                })?
                .filter_map(Result::ok)
            {
                out.push(r);
            }
            let mut g_stmt = conn.prepare(
                "SELECT group_id, from_id, from_master_vk_hex, last_read_id, read_at, read_ids_json
                 FROM pending_group_read_receipts
                 WHERE target_id = ?1",
            )?;
            for r in g_stmt
                .query_map(params![public_id], |r| {
                    Ok((
                        r.get(0)?,
                        r.get(1)?,
                        r.get(2)?,
                        r.get(3)?,
                        r.get(4)?,
                        r.get::<_, Option<String>>(5)?.unwrap_or_else(|| "[]".to_string()),
                    ))
                })?
                .filter_map(Result::ok)
            {
                out.push(r);
            }
            let _ = conn.execute(
                "DELETE FROM pending_read_receipts WHERE target_id = ?1",
                params![public_id],
            );
            let _ = conn.execute(
                "DELETE FROM pending_group_read_receipts WHERE target_id = ?1",
                params![public_id],
            );
            Ok(out)
        })
        .unwrap_or_default();

    for (group_id, from_id, vk, last_read_id, read_at, read_ids_json) in rows {
        let read_ids: Vec<String> = serde_json::from_str(&read_ids_json).unwrap_or_default();
        let mut frame = json!({
            "type": "read_receipt",
            "from": from_id,
            "fromMasterVkHex": vk,
            "lastReadId": last_read_id,
            "readIds": read_ids,
            "readAt": read_at
        });
        if !group_id.is_empty() {
            frame["groupId"] = Value::String(group_id);
        }
        let _ = tx.send(frame.to_string());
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
    let opt_invite_policy = val.get("invitePolicy").and_then(Value::as_str).map(|s| normalize_invite_policy(Some(s)));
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
        if let Some(ref ip) = opt_invite_policy {
            conn.execute(
                "UPDATE accounts SET invite_policy = ?1, updated_at = ?2 WHERE public_id = ?3",
                params![ip, now, public_id],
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

fn normalize_invite_policy(raw: Option<&str>) -> &'static str {
    match raw.unwrap_or("").trim().to_ascii_uppercase().as_str() {
        "NOBODY" => "NOBODY",
        "CONTACTS" => "CONTACTS",
        _ => "EVERYBODY",
    }
}
