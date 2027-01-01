use std::{
    collections::HashSet,
    sync::{Arc, Mutex},
    time::Duration,
};

use axum::{extract::State, Json};
use base64::{
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
    Engine,
};
use ring::{
    rand::SystemRandom,
    signature::{RsaKeyPair, RSA_PKCS1_SHA256},
};
use rusqlite::{params, OptionalExtension};
use serde::Deserialize;
use serde_json::{json, Value};

use crate::{
    crypto_auth::normalize_hex_id,
    db::{now_unix, Db},
    error::AppError,
    handlers::groups::{verify_group_actor, GroupAuthFields},
    state::AppState,
};

#[derive(Deserialize)]
pub(crate) struct DeviceFcmRequest {
    #[serde(flatten)]
    auth: GroupAuthFields,
    token: Option<String>,
    #[serde(default)]
    preview_key: String,
    #[serde(default)]
    suppression: String,
}

pub(crate) async fn register_device(
    State(state): State<AppState>,
    Json(req): Json<DeviceFcmRequest>,
) -> Result<Json<Value>, AppError> {
    let device = normalize_hex_id(&req.auth.device_id);
    let token = req.token.as_deref().unwrap_or("");
    if device.is_empty()
        || req.token.as_ref().is_some_and(|_| {
            token.is_empty()
                || token.len() > 4096
                || !token
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || matches!(b, b':' | b'_' | b'-'))
        })
    {
        return Err(AppError::BadRequest("invalid_fcm_registration".into()));
    }
    if req.preview_key.len() > 2400 || (!req.preview_key.is_empty() && token.is_empty()) {
        return Err(AppError::BadRequest("invalid_fcm_preview_key".into()));
    }
    let extra = if req.preview_key.is_empty() {
        format!("{device}:{token}")
    } else {
        format!("{device}:{token}:{}", req.preview_key)
    };
    let suppression = if req.suppression.is_empty() {
        "{}"
    } else {
        let values = if req.suppression.len() <= 64_000 {
            serde_json::from_str::<std::collections::HashMap<String, i64>>(&req.suppression).ok()
        } else {
            None
        };
        let valid = values.is_some_and(|values| {
            values.len() <= 1000
                && values.iter().all(|(key, end)| {
                    *end >= 0
                        && (key == "*"
                            || (key.len() <= 132
                                && key
                                    .strip_prefix("dm_")
                                    .unwrap_or(key)
                                    .bytes()
                                    .all(|b| b.is_ascii_hexdigit())))
                })
        });
        if !valid {
            return Err(AppError::BadRequest("invalid_fcm_suppression".into()));
        }
        req.suppression.as_str()
    };
    let extra = if req.suppression.is_empty() {
        extra
    } else {
        format!("{extra}|{suppression}")
    };
    let account = verify_group_actor(&state, &req.auth, "device_fcm_update", &extra)?;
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
                "INSERT INTO device_fcm_tokens(public_id, device_id, token, preview_key, suppression) VALUES (?1, ?2, ?3, ?4, ?5)
                 ON CONFLICT(public_id, device_id) DO UPDATE SET token = excluded.token, preview_key = excluded.preview_key,
                    suppression = CASE WHEN ?6 THEN excluded.suppression ELSE device_fcm_tokens.suppression END",
                params![account, device, token, req.preview_key, suppression, !req.suppression.is_empty()],
            )?;
        }
        tx.commit()?;
        Ok(())
    })?;
    Ok(Json(json!({"ok": true})))
}

#[derive(Deserialize)]
pub(crate) struct PreviewKeyRequest {
    #[serde(flatten)]
    auth: GroupAuthFields,
    peer: String,
}

pub(crate) async fn preview_keys(
    State(state): State<AppState>,
    Json(req): Json<PreviewKeyRequest>,
) -> Result<Json<Value>, AppError> {
    let peer = normalize_hex_id(&req.peer);
    let actor = verify_group_actor(&state, &req.auth, "device_preview_keys", &peer)?;
    state
        .rate_limiter
        .check_rate("device_preview_keys", &actor, 60, 60)?;
    let keys = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT t.device_id, t.preview_key FROM device_fcm_tokens t
             JOIN devices d USING(public_id, device_id) JOIN accounts a USING(public_id)
             WHERE t.public_id = ?1 AND t.preview_key <> '' AND a.status = 'active' AND d.revoked = 0
             AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?2)
             LIMIT 32",
        )?;
        let rows = stmt.query_map(params![peer, now_unix()], |row| {
            Ok(json!({"deviceId": row.get::<_, String>(0)?, "certificate": row.get::<_, String>(1)?}))
        })?.collect::<Result<Vec<_>, _>>()?;
        Ok(rows)
    })?;
    Ok(Json(json!({"keys": keys})))
}

pub(crate) async fn pull_previews(
    State(state): State<AppState>,
    Json(auth): Json<GroupAuthFields>,
) -> Result<Json<Value>, AppError> {
    let device = normalize_hex_id(&auth.device_id);
    let account = verify_group_actor(&state, &auth, "device_preview_pull", &device)?;
    state
        .rate_limiter
        .check_rate("device_preview_pull", &account, 60, 60)?;
    let previews = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT e.sender_id, e.client_msg_id, e.push_preview
             FROM offline_envelopes e
             JOIN device_fcm_tokens t ON t.public_id = e.recipient_id AND t.device_id = e.target_device_id
             JOIN devices d USING(public_id, device_id)
             JOIN accounts a USING(public_id)
             WHERE t.public_id = ?1 AND t.device_id = ?2 AND a.status = 'active' AND d.revoked = 0
             AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?3)
             AND t.preview_key <> '' AND e.group_id = '' AND e.push_preview <> ''
             AND e.expires_at > ?3 AND e.created_at >= ?3 - 900
             ORDER BY e.id DESC LIMIT 10",
        )?;
        let rows = stmt.query_map(params![account, device, now_unix()], |row| {
            Ok(json!({
                "sender": row.get::<_, String>(0)?,
                "messageId": row.get::<_, String>(1)?,
                "payload": row.get::<_, String>(2)?,
            }))
        })?.collect::<Result<Vec<_>, _>>()?;
        Ok(rows)
    })?;
    let pending = state.db.with_conn(|conn| {
        let mut stmt = conn.prepare(
            "SELECT e.id, e.sender_id, e.group_id, e.client_msg_id
             FROM offline_envelopes e
             JOIN devices d ON d.public_id = e.recipient_id AND d.device_id = e.target_device_id
             JOIN accounts a ON a.public_id = d.public_id
             WHERE e.recipient_id = ?1 AND e.target_device_id = ?2 AND d.revoked = 0 AND a.status = 'active'
             AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?3)
             AND e.expires_at > ?3 AND e.created_at >= ?3 - 900 AND e.sender_id <> e.recipient_id
             AND e.shield_level <> 'pq_v2_group_control' AND (e.client_msg_tag <> '' OR e.group_id <> '')
             AND (e.group_id = '' OR EXISTS (
                 SELECT 1 FROM group_members m JOIN groups g ON g.group_id = m.group_id
                 WHERE m.group_id = e.group_id AND m.public_id = e.recipient_id
                 AND e.group_epoch = g.epoch AND (g.delivery_devices <> 'MASTER_ONLY' OR d.role = 'master')
             ))
             ORDER BY e.id DESC LIMIT 20",
        )?;
        let rows = stmt.query_map(params![account, device, now_unix()], |row| {
            Ok(json!({
                "sequence": row.get::<_, i64>(0)?,
                "sender": row.get::<_, String>(1)?,
                "group": row.get::<_, String>(2)?,
                "messageId": row.get::<_, String>(3)?,
            }))
        })?.collect::<Result<Vec<_>, _>>()?;
        Ok(rows)
    })?;
    Ok(Json(json!({"previews": previews, "pending": pending})))
}

#[derive(Deserialize)]
pub(crate) struct TestDeviceRequest {
    #[serde(flatten)]
    auth: GroupAuthFields,
    #[serde(default)]
    channel: String,
}

pub(crate) async fn test_device(
    State(state): State<AppState>,
    Json(req): Json<TestDeviceRequest>,
) -> Result<Json<Value>, AppError> {
    let device = normalize_hex_id(&req.auth.device_id);
    if device.is_empty() {
        return Err(AppError::BadRequest("missing_device_id".into()));
    }
    let extra = match req.channel.as_str() {
        "" | "fcm" => device.clone(),
        "foreground" => format!("{device}:foreground"),
        _ => return Err(AppError::BadRequest("invalid_test_channel".into())),
    };
    let account = verify_group_actor(&state, &req.auth, "device_fcm_test", &extra)?;
    state
        .rate_limiter
        .check_rate("device_fcm_test", &account, 4, 60)?;
    if req.channel == "foreground" {
        let active = state.db.with_conn(|conn| {
            conn.query_row(
                "SELECT EXISTS(SELECT 1 FROM devices d JOIN accounts a USING(public_id)
                 WHERE d.public_id = ?1 AND d.device_id = ?2 AND a.status = 'active'
                 AND d.revoked = 0 AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?3))",
                params![account, device, now_unix()], |row| row.get::<_, bool>(0),
            ).map_err(Into::into)
        })?;
        if !active {
            return Err(AppError::Forbidden("device_inactive".into()));
        }
        let accepted = state.ws_hub.send_to_device(
            &account,
            &device,
            &json!({"type": "dev_foreground_notification"}).to_string(),
        );
        return Ok(Json(json!({"accepted": accepted})));
    }
    let sender = state
        .fcm
        .as_ref()
        .ok_or_else(|| AppError::Internal("fcm_unavailable".into()))?;
    let token =
        state
            .db
            .with_conn(|conn| {
                conn.query_row(
            "SELECT t.token FROM device_fcm_tokens t JOIN devices d USING(public_id, device_id)
             JOIN accounts a USING(public_id)
             WHERE t.public_id = ?1 AND t.device_id = ?2 AND a.status = 'active' AND d.revoked = 0
               AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?3)",
            params![account, device, now_unix()], |row| row.get::<_, String>(0),
        ).optional().map_err(Into::into)
            })?
            .ok_or_else(|| AppError::NotFound("fcm_device_not_registered".into()))?;
    match sender.send(&token, "dev_fcm_test").await {
        SignalResult::Accepted => Ok(Json(json!({"accepted": true}))),
        SignalResult::Unregistered => {
            remove_token(&state.db, &account, &device, &token);
            Err(AppError::NotFound("fcm_device_not_registered".into()))
        }
        _ => Err(AppError::Internal("fcm_send_failed".into())),
    }
}

#[derive(PartialEq, Eq)]
enum SignalResult {
    Accepted,
    Unregistered,
    Retry,
    Rejected,
}

fn remove_token(db: &Db, account: &str, device: &str, token: &str) {
    let _ = db.with_conn(|conn| {
        conn.execute(
            "DELETE FROM device_fcm_tokens WHERE public_id = ?1 AND device_id = ?2 AND token = ?3",
            params![account, device, token],
        )?;
        Ok(())
    });
}

const TOKEN_URL: &str = "https://oauth2.googleapis.com/token";
const MAX_PENDING: usize = 1024;

#[derive(Deserialize)]
struct ServiceAccount {
    project_id: String,
    client_email: String,
    private_key: String,
}

#[derive(Deserialize)]
struct AccessToken {
    access_token: String,
    expires_in: i64,
}

pub(crate) struct FcmSender {
    account: ServiceAccount,
    key: RsaKeyPair,
    client: reqwest::Client,
    token: tokio::sync::Mutex<Option<(String, i64)>>,
    pending: Mutex<HashSet<(String, String)>>,
}

impl FcmSender {
    pub(crate) fn configured() -> Option<Arc<Self>> {
        let filename = std::env::var_os("ANONGRAM_FCM_CREDENTIALS_FILE")?;
        let sender = std::fs::read(filename)
            .ok()
            .and_then(|data| Self::from_json(&data));
        if sender.is_none() {
            tracing::warn!("FCM credentials unavailable or invalid");
        }
        sender.map(Arc::new)
    }

    fn from_json(data: &[u8]) -> Option<Self> {
        let account: ServiceAccount = serde_json::from_slice(data).ok()?;
        if account.project_id.is_empty()
            || !account
                .project_id
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'-')
        {
            return None;
        }
        let mut key_parts = account.private_key.lines();
        if key_parts.next()? != "-----BEGIN PRIVATE KEY-----" {
            return None;
        }
        let encoded: String = key_parts
            .take_while(|line| *line != "-----END PRIVATE KEY-----")
            .collect();
        let key = RsaKeyPair::from_pkcs8(&STANDARD.decode(encoded).ok()?).ok()?;
        Some(Self {
            account,
            key,
            client: reqwest::Client::builder()
                .timeout(Duration::from_secs(8))
                .build()
                .ok()?,
            token: tokio::sync::Mutex::new(None),
            pending: Mutex::new(HashSet::new()),
        })
    }

    async fn access_token(&self) -> Option<String> {
        let mut cached = self.token.lock().await;
        let now = now_unix();
        if let Some((token, _)) = cached.as_ref().filter(|(_, expires)| *expires > now + 30) {
            return Some(token.clone());
        }
        let header = URL_SAFE_NO_PAD.encode(br#"{"alg":"RS256","typ":"JWT"}"#);
        let claims = URL_SAFE_NO_PAD.encode(
            json!({
                "iss": self.account.client_email,
                "aud": TOKEN_URL,
                "scope": "https://www.googleapis.com/auth/firebase.messaging",
                "iat": now,
                "exp": now + 3600,
            })
            .to_string(),
        );
        let assertion = format!("{header}.{claims}");
        let mut signature = vec![0; self.key.public().modulus_len()];
        self.key
            .sign(
                &RSA_PKCS1_SHA256,
                &SystemRandom::new(),
                assertion.as_bytes(),
                &mut signature,
            )
            .ok()?;
        let signature = URL_SAFE_NO_PAD.encode(signature);
        let form = format!("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion={assertion}.{signature}");
        let token = self
            .client
            .post(TOKEN_URL)
            .header(
                reqwest::header::CONTENT_TYPE,
                "application/x-www-form-urlencoded",
            )
            .body(form)
            .send()
            .await
            .ok()?
            .error_for_status()
            .ok()?
            .json::<AccessToken>()
            .await
            .ok()?;
        *cached = Some((
            token.access_token.clone(),
            now.saturating_add(token.expires_in),
        ));
        Some(token.access_token)
    }

    async fn send(&self, token: &str, event: &str) -> SignalResult {
        let Some(access_token) = self.access_token().await else {
            tracing::warn!("FCM OAuth token unavailable");
            return SignalResult::Retry;
        };
        let endpoint = format!(
            "https://fcm.googleapis.com/v1/projects/{}/messages:send",
            self.account.project_id
        );
        let response = self
            .client
            .post(endpoint)
            .bearer_auth(access_token)
            .json(&json!({
                "message": {
                    "token": token,
                    "data": {"event": event},
                    "android": {"priority": "high", "ttl": "900s", "collapse_key": event}
                }
            }))
            .send()
            .await;
        let Ok(response) = response else {
            tracing::warn!("FCM transport error");
            return SignalResult::Retry;
        };
        let status = response.status();
        if status.is_success() {
            return SignalResult::Accepted;
        }
        tracing::warn!(http_status = status.as_u16(), "FCM rejected signal");
        if status == reqwest::StatusCode::UNAUTHORIZED {
            *self.token.lock().await = None;
            return SignalResult::Retry;
        }
        if status.is_server_error() || status == reqwest::StatusCode::TOO_MANY_REQUESTS {
            return SignalResult::Retry;
        }
        if status == reqwest::StatusCode::NOT_FOUND
            && response
                .json::<Value>()
                .await
                .ok()
                .and_then(|body| {
                    body["error"]["details"].as_array().map(|details| {
                        details
                            .iter()
                            .any(|detail| detail["errorCode"] == "UNREGISTERED")
                    })
                })
                .unwrap_or(false)
        {
            return SignalResult::Unregistered;
        }
        SignalResult::Rejected
    }
}

fn pending_token(
    db: &Db,
    account: &str,
    device: &str,
    now: i64,
) -> Result<Option<String>, AppError> {
    db.with_conn(|conn| {
        conn.query_row(
            "SELECT t.token FROM device_fcm_tokens t
             JOIN devices d USING (public_id, device_id)
             JOIN accounts a USING (public_id)
             WHERE t.public_id = ?1 AND t.device_id = ?2 AND d.revoked = 0
               AND (d.role = 'master' OR d.session_expires_at = 0 OR d.session_expires_at > ?3)
               AND a.status = 'active'
               AND EXISTS (
                 SELECT 1 FROM offline_envelopes e
                 WHERE e.recipient_id = ?1 AND e.target_device_id = ?2 AND e.expires_at > ?3
                   AND e.shield_level <> 'pq_v2_group_control' AND (e.client_msg_tag <> '' OR e.group_id <> '')
                   AND e.sender_id <> e.recipient_id AND e.created_at >= ?3 - 900
                   AND NOT EXISTS(SELECT 1 FROM json_each(t.suppression) m
                     WHERE (m.key = '*' OR m.key = CASE WHEN e.group_id = '' THEN 'dm_' || e.sender_id ELSE e.group_id END)
                       AND (m.value = 0 OR m.value > ?3)))",
            params![account, device, now],
            |row| row.get(0),
        )
        .optional()
        .map_err(Into::into)
    })
}

pub(crate) fn schedule(state: &AppState, account: &str, device: &str, socket_sent: bool) {
    let Some(sender) = state.fcm.as_ref() else {
        return;
    };
    let Ok(runtime) = tokio::runtime::Handle::try_current() else {
        return;
    };
    let registered = state.db.with_conn(|conn| {
        conn.query_row(
            "SELECT EXISTS(SELECT 1 FROM device_fcm_tokens WHERE public_id = ?1 AND device_id = ?2)",
            params![account, device], |row| row.get::<_, bool>(0),
        ).map_err(Into::into)
    }).unwrap_or(false);
    if !registered {
        return;
    }

    let target = (account.to_owned(), device.to_owned());
    {
        let Ok(mut pending) = sender.pending.lock() else {
            return;
        };
        if pending.len() >= MAX_PENDING || !pending.insert(target.clone()) {
            return;
        }
    }
    let state = state.clone();
    let sender = sender.clone();
    runtime.spawn(async move {
        // Give the primary WebSocket enough time to ACK the pending messages.
        if socket_sent {
            tokio::time::sleep(Duration::from_millis(700)).await;
        }
        for attempt in 0..3 {
            let Some(token) = pending_token(&state.db, &target.0, &target.1, now_unix())
                .ok()
                .flatten()
            else {
                break;
            };
            match sender.send(&token, "inbox").await {
                SignalResult::Unregistered => {
                    remove_token(&state.db, &target.0, &target.1, &token);
                    break;
                }
                SignalResult::Retry if attempt < 2 => {
                    tokio::time::sleep(Duration::from_secs(2 << attempt)).await;
                }
                _ => break,
            }
        }
        if let Ok(mut pending) = sender.pending.lock() {
            pending.remove(&target);
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fcm_wake_requires_an_unacknowledged_message_for_the_active_device() {
        let db = Db::open_in_memory().unwrap();
        db.with_conn(|conn| {
            conn.execute_batch("
                INSERT INTO accounts(public_id, master_ed25519_hex, master_mldsa_b64, passport_version,
                    passport_blob_b64, lite_recovery_verifier, created_at, updated_at)
                    VALUES('recipient', '', '', 1, '', '', 1, 1);
                INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, added_at, last_seen_at)
                    VALUES('recipient', 'phone', '', '', 'linked', 1, 1);
                INSERT INTO device_fcm_tokens(public_id, device_id, token) VALUES('recipient', 'phone', 'fixture:token');
                INSERT INTO offline_envelopes (recipient_id, target_device_id, sender_id, sender_device_id,
                    shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at, client_msg_tag)
                    VALUES ('recipient', 'phone', 'sender', 'peer', 'dr_v1', '', '', 1, 10, 'message'),
                           ('recipient', 'phone', 'sender', 'peer', 'pq_v2_group_control', '', '', 1, 10, 'group'),
                           ('recipient', 'phone', 'recipient', 'tablet', 'dr_v1', '', '', 1, 10, 'mirror'),
                           ('recipient', 'phone', 'sender', 'peer', 'dr_v1', '', '', 1, 10, '');")?;
            Ok(())
        }).unwrap();

        let wake = |device, now| pending_token(&db, "recipient", device, now).unwrap();
        assert_eq!(wake("phone", 2).as_deref(), Some("fixture:token"));
        assert_eq!(wake("tablet", 2), None);
        assert_eq!(wake("phone", 10), None);

        db.with_conn(|conn| {
            conn.execute(
                "UPDATE devices SET session_expires_at = 2 WHERE device_id = 'phone'",
                [],
            )?;
            Ok(())
        })
        .unwrap();
        assert_eq!(wake("phone", 2), None);

        db.with_conn(|conn| {
            conn.execute(
                "UPDATE devices SET session_expires_at = 0 WHERE device_id = 'phone'",
                [],
            )?;
            conn.execute(
                "DELETE FROM offline_envelopes WHERE client_msg_tag = 'message'",
                [],
            )?;
            Ok(())
        })
        .unwrap();
        assert_eq!(wake("phone", 2), None);
    }
}
