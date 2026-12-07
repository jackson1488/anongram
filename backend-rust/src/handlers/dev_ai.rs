use std::time::Duration;

use axum::{
    body::Body,
    extract::State,
    http::{header, HeaderMap, StatusCode},
    response::Response,
    Json,
};
use reqwest::Client;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

use crate::crypto_auth::verify_optional_signed_read_headers;
use crate::error::AppError;
use crate::state::AppState;

fn require_dev_ai_auth(state: &AppState, headers: &HeaderMap) -> Result<String, AppError> {
    let caller_pid = verify_optional_signed_read_headers(&state.db, headers, "dev_ai", "dev_ai")?
        .map(|(pid, _)| pid)
        .ok_or_else(|| AppError::Unauthorized("dev_ai_auth_required".to_string()))?;
    state
        .rate_limiter
        .check_rate("dev_ai_acct", &caller_pid, 15, 60)?;
    Ok(caller_pid)
}

const DEFAULT_DEV_MODELS: &[&str] = &[
    "DeepSeek-V4-Flash",
    "gpt-4o-mini",
    "qwen4-max",
    "glm-5.3",
    "deepai-gemini",
    "or-free",
    "auto",
    "qwen3.8:27b",
    "llama3.1:8b",
    "glm-4.7-flash",
];

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DevAiMessageDto {
    pub role: String,
    pub content: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DevAiChatRequest {
    pub model: Option<String>,
    pub messages: Vec<DevAiMessageDto>,
    pub temperature: Option<f32>,
    pub max_tokens: Option<u32>,
}

fn upstream_base_url() -> String {
    std::env::var("DEV_AI_UPSTREAM_URL")
        .ok()
        .map(|s| s.trim().trim_end_matches('/').to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "https://api.reformboss.com/v1".to_string())
}

fn upstream_api_key() -> Option<String> {
    std::env::var("DEV_AI_API_KEY")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

/// `GET /api/v1/dev-ai/models`
/// Returns available AI models for Dev Mode chat (requires signed active device auth).
pub async fn list_dev_ai_models(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<Value>, AppError> {
    let _caller_pid = require_dev_ai_auth(&state, &headers)?;
    let base_url = upstream_base_url();
    let api_key = upstream_api_key();

    if let Some(key) = api_key {
        let client = Client::builder()
            .timeout(Duration::from_secs(12))
            .build()
            .map_err(|e| AppError::internal(format!("reqwest_build: {e}")))?;

        let url = format!("{base_url}/models");
        if let Ok(resp) = client.get(&url).bearer_auth(&key).send().await {
            if resp.status().is_success() {
                if let Ok(body) = resp.json::<Value>().await {
                    if let Some(arr) = body.get("data").and_then(|v| v.as_array()) {
                        let ids: Vec<String> = arr
                            .iter()
                            .filter_map(|item| item.get("id").and_then(|v| v.as_str()))
                            .map(ToString::to_string)
                            .collect();
                        if !ids.is_empty() {
                            return Ok(Json(json!({
                                "configured": true,
                                "provider": "iishko",
                                "models": ids
                            })));
                        }
                    }
                }
            }
        }
    }

    Ok(Json(json!({
        "configured": upstream_api_key().is_some(),
        "provider": "iishko",
        "models": DEFAULT_DEV_MODELS
    })))
}

/// `POST /api/v1/dev-ai/chat`
/// Proxies OpenAI-compatible chat completions cleanly in Dev Mode (requires signed active device auth).
pub async fn chat_dev_ai(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<DevAiChatRequest>,
) -> Result<Json<Value>, AppError> {
    let _caller_pid = require_dev_ai_auth(&state, &headers)?;
    let api_key = upstream_api_key()
        .ok_or_else(|| AppError::BadRequest("dev_ai_not_configured_on_relay".to_string()))?;

    let model = req
        .model
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("DeepSeek-V4-Flash");

    let client = Client::builder()
        .timeout(Duration::from_secs(60))
        .build()
        .map_err(|e| AppError::internal(format!("reqwest_build: {e}")))?;

    let payload = json!({
        "model": model,
        "messages": req.messages,
        "temperature": req.temperature.unwrap_or(0.7),
        "max_tokens": req.max_tokens.unwrap_or(1024),
        "stream": false
    });

    let url = format!("{}/chat/completions", upstream_base_url());
    let resp = client
        .post(&url)
        .bearer_auth(api_key)
        .json(&payload)
        .send()
        .await
        .map_err(|e| AppError::internal(format!("dev_ai_upstream_failed: {e}")))?;

    let status = resp.status();
    let json_body: Value = resp
        .json()
        .await
        .map_err(|e| AppError::internal(format!("dev_ai_invalid_json: {e}")))?;

    if !status.is_success() {
        return Err(AppError::BadRequest(format!(
            "dev_ai_upstream_{}",
            status.as_u16()
        )));
    }

    let reply = json_body
        .get("choices")
        .and_then(|c| c.as_array())
        .and_then(|arr| arr.first())
        .and_then(|first| first.get("message"))
        .and_then(|m| m.get("content"))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_string();

    Ok(Json(json!({
        "model": model,
        "reply": reply,
        "raw": json_body
    })))
}

/// `POST /api/v1/dev-ai/chat/stream`
/// Proxies OpenAI-compatible Server-Sent Events (`stream: true`) directly to the Android client.
pub async fn chat_dev_ai_stream(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<DevAiChatRequest>,
) -> Result<Response, AppError> {
    let _caller_pid = require_dev_ai_auth(&state, &headers)?;
    let api_key = upstream_api_key()
        .ok_or_else(|| AppError::BadRequest("dev_ai_not_configured_on_relay".to_string()))?;

    let model = req
        .model
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("DeepSeek-V4-Flash");

    let client = Client::builder()
        .timeout(Duration::from_secs(120))
        .build()
        .map_err(|e| AppError::internal(format!("reqwest_build: {e}")))?;

    let payload = json!({
        "model": model,
        "messages": req.messages,
        "temperature": req.temperature.unwrap_or(0.7),
        "max_tokens": req.max_tokens.unwrap_or(1024),
        "stream": true
    });

    let url = format!("{}/chat/completions", upstream_base_url());
    let resp = client
        .post(&url)
        .bearer_auth(api_key)
        .json(&payload)
        .send()
        .await
        .map_err(|e| AppError::internal(format!("dev_ai_stream_failed: {e}")))?;

    let status = resp.status();
    if !status.is_success() {
        return Err(AppError::BadRequest(format!(
            "dev_ai_upstream_{}",
            status.as_u16()
        )));
    }

    let body = Body::from_stream(resp.bytes_stream());
    Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, "text/event-stream; charset=utf-8")
        .header(header::CACHE_CONTROL, "no-cache")
        .body(body)
        .map_err(|e| AppError::internal(format!("sse_response_build: {e}")))
}
