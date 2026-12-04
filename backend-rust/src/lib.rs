pub mod crypto_auth;
pub mod db;
pub mod error;
pub mod handlers;
pub mod state;

use axum::{
    extract::DefaultBodyLimit,
    routing::{get, post},
    Router,
};
use tower_http::cors::CorsLayer;

use crate::db::now_unix;
use crate::handlers::{auth_accounts, dev_ai, device_link, media, ws};
pub use crate::state::AppState;

/// Builds the complete Axum router for both production binary and integration tests.
pub fn build_router(state: AppState) -> Router {
    Router::new()
        .route("/health", get(auth_accounts::health))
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
        // Ephemeral E2EE media relay
        .route(
            "/api/v1/media/upload",
            post(media::upload_media_blob).layer(DefaultBodyLimit::max(72 * 1024 * 1024)),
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
        .route(
            "/api/v1/device/revoke-others",
            post(device_link::revoke_other_devices),
        )
        // Dev Mode AI proxy (no keys exposed to APK)
        .route("/api/v1/dev-ai/models", get(dev_ai::list_dev_ai_models))
        .route("/api/v1/dev-ai/chat", post(dev_ai::chat_dev_ai))
        .route("/api/v1/dev-ai/chat/stream", post(dev_ai::chat_dev_ai_stream))
        .layer(CorsLayer::permissive())
        .with_state(state)
}

/// Cleans up expired challenges, expired transfer `.bin` files, and expired offline envelopes.
pub async fn run_cleanup_once(state: &AppState) {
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
