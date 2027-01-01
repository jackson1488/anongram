pub mod crypto_auth;
pub mod db;
pub mod error;
mod fcm;
pub mod handlers;
pub mod rate_limit;
pub mod state;

use axum::{
    extract::{DefaultBodyLimit, Request, State},
    http::{header, HeaderName, HeaderValue, Method},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post, put},
    Router,
};
use tower_http::cors::{AllowOrigin, CorsLayer};

use crate::db::now_unix;
use crate::handlers::{auth_accounts, dev_ai, device_link, groups, media, ws};
pub use crate::state::AppState;

fn build_cors_layer() -> CorsLayer {
    let extra_origins: Vec<String> = std::env::var("CORS_ALLOWED_ORIGINS")
        .ok()
        .map(|raw| {
            raw.split(',')
                .map(|s| s.trim().trim_end_matches('/').to_ascii_lowercase())
                .filter(|s| !s.is_empty())
                .collect()
        })
        .unwrap_or_default();

    let allow_origin = AllowOrigin::predicate(move |origin: &HeaderValue, _parts| {
        let Ok(raw) = origin.to_str() else {
            return false;
        };
        let norm = raw.trim().trim_end_matches('/').to_ascii_lowercase();
        norm == "https://jackson1488.github.io"
            || norm == "https://anongram.kairat.engineer"
            || norm == "https://api.anongram.kairat.engineer"
            || norm == "http://localhost"
            || norm.starts_with("http://localhost:")
            || norm == "http://127.0.0.1"
            || norm.starts_with("http://127.0.0.1:")
            || extra_origins.iter().any(|allowed| allowed == &norm)
    });

    CorsLayer::new()
        .allow_origin(allow_origin)
        .allow_methods([Method::GET, Method::POST, Method::OPTIONS])
        .allow_headers([
            header::CONTENT_TYPE,
            header::AUTHORIZATION,
            header::RANGE,
            HeaderName::from_static("x-anongram-publicid"),
            HeaderName::from_static("x-anongram-deviceid"),
            HeaderName::from_static("x-anongram-nonce"),
            HeaderName::from_static("x-anongram-signature"),
            HeaderName::from_static("x-anongram-expected-acks"),
            HeaderName::from_static("x-anongram-ts"),
            HeaderName::from_static("x-anongram-sig"),
        ])
}

async fn rate_limit_middleware(
    State(state): State<AppState>,
    req: Request,
    next: Next,
) -> Response {
    let path = req.uri().path();
    if path == "/health" || path == "/.well-known/assetlinks.json" || req.method() == Method::OPTIONS {
        return next.run(req).await;
    }

    let ip_hash = state.rate_limiter.hash_request_ip(&req);

    // HTTP Range video/audio streaming performs frequent partial requests; isolate its budget
    // so scrubbing through long videos never exhausts the regular chat/auth rate limit.
    if path.starts_with("/api/v1/media/") && req.method() == Method::GET {
        if let Err(err) = state
            .rate_limiter
            .check_rate("media_get_ip", &ip_hash, 1800, 60)
        {
            return err.into_response();
        }
        return next.run(req).await;
    }

    // 1. Global per-IP sliding window: 120 requests / 60s
    if let Err(err) = state.rate_limiter.check_rate("global_ip", &ip_hash, 120, 60) {
        return err.into_response();
    }

    // 2. Endpoint-specific anti-abuse windows
    let specific_check = match path {
        "/api/v1/auth/challenge" => state.rate_limiter.check_rate("challenge", &ip_hash, 30, 60),
        "/api/v1/account/register" | "/api/v1/account/recover-lite" | "/api/v1/account/burn" => {
            state.rate_limiter.check_rate("auth_mut", &ip_hash, 10, 60)
        }
        "/api/v1/device-link/init" => state.rate_limiter.check_rate("link_init", &ip_hash, 5, 60),
        "/api/v1/relay/send" | "/api/v1/relay/pull" => {
            state.rate_limiter.check_rate("relay_ip", &ip_hash, 100, 60)
        }
        "/api/v1/media/upload" => state.rate_limiter.check_rate("media_up_ip", &ip_hash, 60, 60),
        p if p.starts_with("/api/v1/dev-ai/") => {
            state.rate_limiter.check_rate("dev_ai_ip", &ip_hash, 15, 60)
        }
        p if p.starts_with("/api/v1/media/") && p.ends_with("/ack") => {
            state.rate_limiter.check_rate("media_ack_ip", &ip_hash, 30, 60)
        }
        _ => Ok(()),
    };
    if let Err(err) = specific_check {
        return err.into_response();
    }

    next.run(req).await
}

/// Builds the complete Axum router for both production binary and integration tests.
pub fn build_router(state: AppState) -> Router {
    Router::new()
        .route("/health", get(auth_accounts::health))
        .route("/.well-known/assetlinks.json", get(auth_accounts::android_assetlinks))
        .route("/q/:kind", get(auth_accounts::qr_deep_link_trampoline))
        .route("/ws", get(ws::ws_handler))
        // Auth, identity directory, handles & passports
        .route("/api/v1/auth/challenge", get(auth_accounts::get_auth_challenge))
        .route("/api/v1/handle/check", get(auth_accounts::check_handle))
        .route("/api/v1/search", get(auth_accounts::search_directory))
        .route("/api/v1/account/resolve-key", get(auth_accounts::resolve_key))
        .route("/api/v1/account/register", post(auth_accounts::register_account))
        .route("/api/v1/account/recover-lite", post(auth_accounts::recover_lite))
        .route("/api/v1/account/burn", post(auth_accounts::burn_account))
        .route("/api/v1/passport", post(auth_accounts::update_passport))
        .route("/api/v1/passport/:publicId", get(auth_accounts::get_passport))
        .route("/api/v1/turn", get(auth_accounts::turn_credentials))
        .route("/api/v1/linked-prekeys", post(auth_accounts::publish_linked_key))
        .route("/api/v1/linked-prekeys/:publicId/:deviceId", get(auth_accounts::linked_key))
        .route("/api/v1/prekeys", post(auth_accounts::upload_prekeys))
        .route("/api/v1/prekeys/:publicId", get(auth_accounts::get_prekeys))
        .route("/api/v1/push/register", post(auth_accounts::register_push_token))
        .route("/api/v1/server-config", get(auth_accounts::get_server_config))
        .route(
            "/api/v1/account/avatar",
            post(auth_accounts::set_account_avatar).layer(DefaultBodyLimit::max(6 * 1024 * 1024)),
        )
        .route("/api/v1/account/:publicId/avatar", get(auth_accounts::get_account_avatar))
        .route("/api/v1/account/:publicId/key-proof", get(auth_accounts::get_key_proof))
        .route("/api/v1/account/inactivity-ttl", post(auth_accounts::set_inactivity_ttl))
        .route("/api/v1/account/appearance", post(auth_accounts::set_account_appearance))
        .route("/api/v1/account/profile", post(auth_accounts::update_account_profile))
        .route("/api/v1/relay/send", post(auth_accounts::relay_send_http))
        .route("/api/v1/relay/pull", post(auth_accounts::relay_pull_http))
        .route("/api/v1/devices/permissions", post(auth_accounts::set_device_permissions))
        .route(
            "/api/v1/devices/activate-offline-cert",
            post(device_link::activate_offline_cert),
        )
        // Ephemeral E2EE media relay (single-shot up to 1 GiB + resumable 4 MB chunks)
        .route(
            "/api/v1/media/upload",
            post(media::upload_media_blob).layer(DefaultBodyLimit::max(1040 * 1024 * 1024)),
        )
        .route(
            "/api/v1/media/upload/init",
            post(media::init_resumable_upload),
        )
        .route(
            "/api/v1/media/upload/:uploadId/status",
            get(media::resumable_upload_status),
        )
        .route(
            "/api/v1/media/upload/:uploadId/chunk",
            put(media::upload_resumable_chunk).layer(DefaultBodyLimit::max(8 * 1024 * 1024)),
        )
        .route(
            "/api/v1/media/upload/:uploadId/finish",
            post(media::finish_resumable_upload),
        )
        .route("/api/v1/media/:blobId", get(media::download_media_blob))
        .route("/api/v1/media/:blobId/ack", post(media::ack_media_blob))
        // Device link & revocation
        .route("/api/v1/device-link/init", post(device_link::init_device_link))
        .route(
            "/api/v1/device-link/session/:sessionId",
            get(device_link::get_device_link_session),
        )
        .route(
            "/api/v1/device-link/approve",
            post(device_link::approve_device_link)
                .layer(DefaultBodyLimit::max(32 * 1024 * 1024)),
        )
        .route(
            "/api/v1/device-link/poll/:sessionId",
            get(device_link::poll_device_link),
        )
        .route(
            "/api/v1/device-link/chunk/:sessionId",
            post(device_link::upload_transfer_chunk)
                .layer(DefaultBodyLimit::max(8 * 1024 * 1024)),
        )
        .route(
            "/api/v1/device-link/chunks/:sessionId",
            get(device_link::fetch_transfer_chunks),
        )
        .route(
            "/api/v1/device-link/chunk-ack",
            post(device_link::ack_transfer_chunks),
        )
        .route("/api/v1/device-link/ack", post(device_link::ack_device_link))
        .route(
            "/api/v1/device-link/reject",
            post(device_link::reject_device_link),
        )
        .route(
            "/api/v1/account/:publicId/devices",
            get(device_link::get_account_devices),
        )
        .route(
            "/api/v1/account/session-ttl",
            post(device_link::update_session_ttl),
        )
        .route(
            "/api/v1/device/capabilities",
            post(device_link::update_device_capabilities),
        )
        .route("/api/v1/device/revoke", post(device_link::revoke_device))
        .route("/api/v1/device/self-logout", post(device_link::device_self_logout))
        .route(
            "/api/v1/device/revoke-others",
            post(device_link::revoke_other_devices),
        )
        .route(
            "/api/v1/device/history/delete",
            post(device_link::delete_session_history),
        )
        // Dev Mode AI proxy (requires signed active device auth + rate limit)
        .route("/api/v1/dev-ai/models", get(dev_ai::list_dev_ai_models))
        .route("/api/v1/dev-ai/chat", post(dev_ai::chat_dev_ai))
        .route("/api/v1/dev-ai/chat/stream", post(dev_ai::chat_dev_ai_stream))
        // Zero-Knowledge Groups & Invite Links
        .route("/api/v1/push/fcm", post(fcm::register_device))
        .route("/api/v1/push/test", post(fcm::test_device))
        .route("/api/v1/push/preview-keys", post(fcm::preview_keys))
        .route("/api/v1/push/previews", post(fcm::pull_previews))
        .route("/api/v1/groups/create", post(groups::create_group))
        .route("/api/v1/groups/update", post(groups::update_group))
        .route("/api/v1/groups/delete", post(groups::delete_group))
        .route("/api/v1/groups/snapshot", post(groups::get_group_snapshot))
        .route("/api/v1/groups/roster/confirm", post(groups::confirm_roster))
        .route("/api/v1/groups/roster/history", post(groups::roster_history))
        .route("/api/v1/groups/my", post(groups::list_my_groups))
        .route("/api/v1/groups/member", post(groups::manage_group_member))
        .route("/api/v1/groups/transfer-ownership", post(groups::transfer_ownership))
        .route("/api/v1/groups/invite/create", post(groups::create_invite))
        .route("/api/v1/groups/invite/join", post(groups::join_by_invite))
        .route("/api/v1/groups/invite/revoke", post(groups::revoke_invite))
        .route("/api/v1/groups/invite/:code", get(groups::preview_invite))
        .route("/api/v1/groups/check-username", get(groups::check_group_username))
        .route("/api/v1/groups/search", get(groups::search_public_groups))
        .route("/api/v1/groups/recent-actions", post(groups::get_recent_actions))
        .route("/api/v1/groups/event", post(groups::log_group_event))
        .route("/api/v1/groups/messages/moderate", post(groups::moderate_group_messages))
        .route("/api/v1/groups/greeting", post(groups::update_group_greeting))
        .route("/api/v1/groups/join-requests/decide", post(groups::decide_join_request))
        .layer(middleware::from_fn_with_state(
            state.clone(),
            rate_limit_middleware,
        ))
        .layer(build_cors_layer())
        .with_state(state)
}

/// Automatically revokes linked devices whose custom per-device `session_expires_at` timer elapsed
/// and immediately pushes `device_revoked` over WebSocket.
pub async fn revoke_expired_device_timers(state: &AppState) -> usize {
    let now = now_unix();
    let expired: Vec<(String, String)> = state
        .db
        .with_conn(|conn| {
            let mut stmt = conn.prepare(
                "SELECT public_id, device_id
                 FROM devices
                 WHERE revoked = 0 AND LOWER(role) != 'master' AND session_expires_at > 0 AND session_expires_at <= ?1",
            )?;
            let rows = stmt
                .query_map(rusqlite::params![now], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?
                .collect::<Result<Vec<_>, _>>()?;
            for (pub_id, dev_id) in &rows {
                let _ = conn.execute(
                    "UPDATE devices SET revoked = 1, revoked_at = ?3, session_expires_at = 0
                     WHERE public_id = ?1 AND device_id = ?2",
                    rusqlite::params![pub_id, dev_id, now],
                );
                let _ = conn.execute(
                    "DELETE FROM offline_envelopes WHERE recipient_id = ?1 AND target_device_id = ?2",
                    rusqlite::params![pub_id, dev_id],
                );
            }
            Ok(rows)
        })
        .unwrap_or_default();

    for (pub_id, dev_id) in &expired {
        let notice = serde_json::json!({
            "type": "device_revoked",
            "publicId": pub_id,
            "deviceId": dev_id,
            "reason": "session_timer_expired"
        })
        .to_string();
        state.ws_hub.send_to_device(pub_id, dev_id, &notice);
    }
    expired.len()
}

/// Cleans up expired challenges, expired transfer `.bin` files, expired offline envelopes, and stale rate-limit buckets.
pub async fn run_cleanup_once(state: &AppState) {
    state.rate_limiter.prune_stale();
    let _ = revoke_expired_device_timers(state).await;
    let now = now_unix();
    if let Ok((challenges, paths, envelopes)) = state.db.cleanup_expired(now) {
        for p in paths {
            let _ = tokio::fs::remove_file(&p).await;
        }
        if challenges > 0 || envelopes > 0 {
            tracing::debug!(challenges, envelopes, "cleaned expired relay records");
        }
    }

    // Sweep orphaned .bin files in transfers_dir older than 1 hour
    if let Ok(mut entries) = tokio::fs::read_dir(&state.transfers_dir).await {
        while let Ok(Some(entry)) = entries.next_entry().await {
            let path = entry.path();
            let ext = path.extension().and_then(|e| e.to_str());
            if ext != Some("bin") && ext != Some("chk") {
                continue;
            }
            if let Ok(meta) = entry.metadata().await {
                if let Ok(modified) = meta.modified() {
                    if let Ok(age) = std::time::SystemTime::now().duration_since(modified) {
                        if age.as_secs() > 3600 {
                            let _ = tokio::fs::remove_file(&path).await;
                        }
                    }
                }
            }
        }
    }
}
