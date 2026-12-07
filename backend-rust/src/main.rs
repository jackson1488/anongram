use std::net::SocketAddr;
use std::path::PathBuf;
use std::time::Duration;

use anongram_relay::{build_router, db::Db, revoke_expired_device_timers, run_cleanup_once, AppState};
use tracing_subscriber::EnvFilter;

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .init();

    let port: u16 = std::env::var("PORT")
        .ok()
        .and_then(|s| s.parse().ok())
        .unwrap_or(8080);
    let bind_host = std::env::var("BIND_HOST").unwrap_or_else(|_| "127.0.0.1".to_string());
    let db_path = std::env::var("DB_PATH")
        .unwrap_or_else(|_| "/var/lib/anongram/relay.db".to_string());
    let transfers_dir = std::env::var("TRANSFERS_DIR")
        .unwrap_or_else(|_| "/var/lib/anongram/transfers".to_string());

    let db = Db::open(&db_path).expect("failed to open SQLite relay database");
    let state = AppState::new(db, PathBuf::from(transfers_dir));

    let cleanup_state = state.clone();
    tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(60));
        loop {
            interval.tick().await;
            run_cleanup_once(&cleanup_state).await;
        }
    });

    // 5-секундный тикер индивидуальных таймеров отключения устройств (с мгновенным WS-пушем `device_revoked`)
    let expiry_state = state.clone();
    tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(5));
        loop {
            interval.tick().await;
            let _ = revoke_expired_device_timers(&expiry_state).await;
        }
    });

    let addr: SocketAddr = format!("{bind_host}:{port}")
        .parse()
        .expect("invalid BIND_HOST/PORT");
    tracing::info!(%addr, %db_path, "starting AnonGram Rust Relay");

    let listener = tokio::net::TcpListener::bind(addr)
        .await
        .expect("failed to bind TCP listener");
    let app = build_router(state);

    axum::serve(
        listener,
        app.into_make_service_with_connect_info::<SocketAddr>(),
    )
        .with_graceful_shutdown(shutdown_signal())
        .await
        .expect("server error");
}

async fn shutdown_signal() {
    let _ = tokio::signal::ctrl_c().await;
    tracing::info!("shutting down AnonGram Rust Relay");
}
