use axum::{
    http::StatusCode,
    response::{IntoResponse, Response},
    Json,
};
use serde_json::json;

/// Unified HTTP/relay error type converted cleanly into JSON responses.
#[derive(Debug)]
pub enum AppError {
    BadRequest(String),
    Unauthorized(String),
    Forbidden(String),
    NotFound(String),
    Conflict(String),
    Gone(String),
    PayloadTooLarge(String),
    TooManyRequests {
        message: String,
        locked_until: i64,
        retry_after_seconds: i64,
    },
    Internal(String),
}

impl AppError {
    pub fn internal<E: std::fmt::Display>(err: E) -> Self {
        tracing::error!(error = %err, "internal server error");
        Self::Internal("internal_error".to_string())
    }
}

impl IntoResponse for AppError {
    fn into_response(self) -> Response {
        match self {
            AppError::BadRequest(msg) => {
                tracing::warn!(status = 400, error = %msg, "client bad request");
                (
                    StatusCode::BAD_REQUEST,
                    Json(json!({ "error": msg, "code": 400 })),
                )
                    .into_response()
            }
            AppError::Unauthorized(msg) => {
                tracing::warn!(status = 401, error = %msg, "client unauthorized");
                (
                    StatusCode::UNAUTHORIZED,
                    Json(json!({ "error": msg, "code": 401 })),
                )
                    .into_response()
            }
            AppError::Forbidden(msg) => {
                tracing::warn!(status = 403, error = %msg, "client forbidden");
                (
                    StatusCode::FORBIDDEN,
                    Json(json!({ "error": msg, "code": 403 })),
                )
                    .into_response()
            }
            AppError::NotFound(msg) => (
                StatusCode::NOT_FOUND,
                Json(json!({ "error": msg, "code": 404 })),
            )
                .into_response(),
            AppError::Conflict(msg) => {
                tracing::warn!(status = 409, error = %msg, "client conflict");
                (
                    StatusCode::CONFLICT,
                    Json(json!({ "error": msg, "code": 409 })),
                )
                    .into_response()
            }
            AppError::Gone(msg) => (
                StatusCode::GONE,
                Json(json!({ "error": msg, "code": 410 })),
            )
                .into_response(),
            AppError::PayloadTooLarge(msg) => (
                StatusCode::PAYLOAD_TOO_LARGE,
                Json(json!({ "error": msg, "code": 413 })),
            )
                .into_response(),
            AppError::TooManyRequests {
                message,
                locked_until,
                retry_after_seconds,
            } => (
                StatusCode::TOO_MANY_REQUESTS,
                [(
                    axum::http::header::RETRY_AFTER,
                    retry_after_seconds.max(1).to_string(),
                )],
                Json(json!({
                    "error": message,
                    "code": 429,
                    "lockedUntil": locked_until,
                    "retryAfterSeconds": retry_after_seconds
                })),
            )
                .into_response(),
            AppError::Internal(msg) => (
                StatusCode::INTERNAL_SERVER_ERROR,
                Json(json!({ "error": msg, "code": 500 })),
            )
                .into_response(),
        }
    }
}

impl From<rusqlite::Error> for AppError {
    fn from(err: rusqlite::Error) -> Self {
        Self::internal(err)
    }
}
