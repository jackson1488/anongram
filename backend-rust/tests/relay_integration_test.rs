use std::net::SocketAddr;
use std::time::Duration;

use anongram_relay::{build_router, crypto_auth::build_auth_message, db::Db, AppState};
use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use crypto::kem::generate_keypair;
use crypto::sign::HybridSigningKey;
use futures_util::{SinkExt, StreamExt};
use identity::passport::{DeviceEntry, Passport, PassportBody};
use identity::seed::MasterSeed;
use reqwest::Client;
use serde_json::{json, Value};
use tempfile::TempDir;
use tokio_tungstenite::{connect_async, tungstenite::Message as WsMsg};

struct TestServer {
    base_url: String,
    ws_url: String,
    transfers_dir: std::path::PathBuf,
    db: Db,
    _temp_dir: TempDir,
}

async fn spawn_test_server() -> TestServer {
    let temp_dir = TempDir::new().unwrap();
    let transfers_dir = temp_dir.path().join("transfers");
    let db = Db::open_in_memory().unwrap();
    let state = AppState::new(db.clone(), &transfers_dir);
    let router = build_router(state);

    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr: SocketAddr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        axum::serve(listener, router).await.unwrap();
    });

    TestServer {
        base_url: format!("http://{addr}"),
        ws_url: format!("ws://{addr}/ws"),
        transfers_dir,
        db,
        _temp_dir: temp_dir,
    }
}

fn make_signed_passport(
    seed: &MasterSeed,
    version: u64,
    devices: Vec<DeviceEntry>,
) -> (Passport, String) {
    let master_sk = seed.master_signing_key();
    let prekey = generate_keypair();
    let profile_key = seed.profile_key();
    let encrypted_profile =
        PassportBody::seal_profile(master_sk.verifying_key(), version, &profile_key, b"{}")
            .unwrap();
    let body = PassportBody {
        version,
        created_at: 1_700_000_000,
        master: master_sk.verifying_key().clone(),
        devices,
        prekey: prekey.public_key().clone(),
        encrypted_profile,
    };
    let passport = Passport::sign(body, &master_sk).unwrap();
    let b64 = BASE64.encode(passport.to_bytes());
    (passport, b64)
}

async fn fetch_challenge(client: &Client, base: &str, public_id: &str, action: &str) -> String {
    let resp = client
        .get(format!("{base}/api/v1/auth/challenge"))
        .query(&[("publicId", public_id), ("action", action)])
        .send()
        .await
        .unwrap();
    assert_eq!(resp.status().as_u16(), 200);
    let body: Value = resp.json().await.unwrap();
    body["nonce"].as_str().unwrap().to_string()
}

fn sign_auth(
    sk: &HybridSigningKey,
    action: &str,
    public_id: &str,
    nonce: &str,
    extra: &str,
) -> Value {
    let msg = build_auth_message(action, public_id, nonce, extra);
    let sig = sk.sign(msg.as_bytes());
    json!({
        "ed25519Hex": hex::encode(sig.ed25519),
        "mldsaBase64": BASE64.encode(&sig.mldsa)
    })
}

async fn register_identity(
    client: &Client,
    base: &str,
    handle: Option<&str>,
    lite_token: &str,
) -> (MasterSeed, HybridSigningKey, [u8; 16], String, Passport, String) {
    let (_phrase, seed) = MasterSeed::generate(24).unwrap();
    let master_sk = seed.master_signing_key();
    let device_sk = HybridSigningKey::generate();
    let device_id = [0x11u8; 16];
    let device_entry = DeviceEntry {
        device_id,
        key: device_sk.verifying_key().clone(),
        added_at: 1_700_000_001,
        revoked: false,
    };
    let (passport, passport_b64) = make_signed_passport(&seed, 1, vec![device_entry]);
    let public_id = passport.public_id();

    let nonce = fetch_challenge(client, base, &public_id, "register").await;
    let handle_norm = match handle {
        Some(h) => {
            let chk: Value = client
                .get(format!("{base}/api/v1/handle/check"))
                .query(&[("handle", h)])
                .send()
                .await
                .unwrap()
                .json()
                .await
                .unwrap();
            chk["normalized"].as_str().unwrap().to_string()
        }
        None => String::new(),
    };
    let extra = format!("{handle_norm}|{}", passport.version());
    let sig = sign_auth(&master_sk, "register", &public_id, &nonce, &extra);

    let resp = client
        .post(format!("{base}/api/v1/account/register"))
        .json(&json!({
            "publicId": public_id,
            "passportBlobBase64": passport_b64,
            "nonce": nonce,
            "signature": sig,
            "handle": handle,
            "liteAuthTokenHex": lite_token,
            "deviceIdHex": hex::encode(device_id),
            "deviceName": "Master Phone"
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(resp.status().as_u16(), 200);

    (seed, device_sk, device_id, public_id, passport, passport_b64)
}

fn signed_read(sk:&HybridSigningKey,device:[u8;16],id:&str,action:&str,target:&str)-> reqwest::header::HeaderMap {
    let ts = anongram_relay::db::now_unix().to_string();
    let sig = sk.sign(build_auth_message(action,id,&ts,target).as_bytes());
    let mut headers = reqwest::header::HeaderMap::new();
    headers.insert("x-anongram-publicid",id.parse().unwrap());
    headers.insert("x-anongram-deviceid",hex::encode(device).parse().unwrap());
    headers.insert("x-anongram-ts",ts.parse().unwrap());
    headers.insert("x-anongram-sig",hex::encode(sig.ed25519).parse().unwrap());
    headers
}

async fn ws_connect_and_auth(
    ws_url: &str,
    public_id: &str,
    device_id_hex: &str,
    device_sk: &HybridSigningKey,
    send_mldsa: bool,
) -> (
    futures_util::stream::SplitSink<
        tokio_tungstenite::WebSocketStream<
            tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>,
        >,
        WsMsg,
    >,
    futures_util::stream::SplitStream<
        tokio_tungstenite::WebSocketStream<
            tokio_tungstenite::MaybeTlsStream<tokio::net::TcpStream>,
        >,
    >,
) {
    let (stream, _) = connect_async(ws_url).await.unwrap();
    let (mut sink, mut source) = stream.split();

    sink.send(WsMsg::Text(
        json!({
            "type": "auth_init",
            "publicId": public_id,
            "deviceId": device_id_hex
        })
        .to_string(),
    ))
    .await
    .unwrap();

    let chal_frame: Value = match source.next().await.unwrap().unwrap() {
        WsMsg::Text(t) => serde_json::from_str(&t).unwrap(),
        other => panic!("unexpected ws frame: {other:?}"),
    };
    assert_eq!(chal_frame["type"], "auth_challenge");
    let nonce = chal_frame["nonce"].as_str().unwrap();

    let msg = build_auth_message("ws_auth", public_id, nonce, device_id_hex);
    let sig = device_sk.sign(msg.as_bytes());
    let mldsa_b64 = if send_mldsa {
        BASE64.encode(&sig.mldsa)
    } else {
        String::new()
    };

    sink.send(WsMsg::Text(
        json!({
            "type": "auth_verify",
            "publicId": public_id,
            "deviceId": device_id_hex,
            "ed25519Hex": hex::encode(sig.ed25519),
            "mldsaBase64": mldsa_b64
        })
        .to_string(),
    ))
    .await
    .unwrap();

    let ack_frame: Value = match source.next().await.unwrap().unwrap() {
        WsMsg::Text(t) => serde_json::from_str(&t).unwrap(),
        other => panic!("unexpected ws frame: {other:?}"),
    };
    assert_eq!(ack_frame["type"], "auth_ack", "auth failed: {ack_frame}");

    (sink, source)
}

#[tokio::test]
async fn test_unicode_handles_registration_search_and_burn() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    // 1. Health check
    let health: Value = client
        .get(format!("{}/health", srv.base_url))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(health["status"], "ok");
    assert_eq!(health["protocol"], 2);

    // 2. Unicode handle validation checks
    for (raw, expected_valid, expected_norm) in [
        ("АкЖол_өүң", true, "акжол_өүң"),
        ("@АкЖол_өүң", true, "акжол_өүң"),
        ("匿名者", true, "匿名者"),
        ("alice bob", false, ""),
        (" alice", false, ""),
        ("a\u{200B}b", false, ""),
        ("a\u{202E}b", false, ""),
        ("\u{FEFF}ab", false, ""),
        ("a", false, ""),
    ] {
        let res: Value = client
            .get(format!("{}/api/v1/handle/check", srv.base_url))
            .query(&[("handle", raw)])
            .send()
            .await
            .unwrap()
            .json()
            .await
            .unwrap();
        assert_eq!(res["valid"], expected_valid, "handle={raw:?}");
        if expected_valid {
            assert_eq!(res["available"], true);
            assert_eq!(res["normalized"], expected_norm);
        }
    }

    // 3. Register Alice (Kyrgyz handle) & Bob (Chinese handle)
    let (alice_seed, alice_dev_sk, alice_dev_id, alice_id, _alice_p, _alice_b64) =
        register_identity(&client, &srv.base_url, Some("@АкЖол_өүң"), "deadbeef01").await;
    let (_bob_seed, _bob_dev_sk, _bob_dev_id, bob_id, _bob_p, _bob_b64) =
        register_identity(&client, &srv.base_url, Some("匿名者"), "cafebabe02").await;

    // Taken handle check
    let taken_chk: Value = client
        .get(format!("{}/api/v1/handle/check", srv.base_url))
        .query(&[("handle", "акжол_өүң")])
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(taken_chk["valid"], true);
    assert_eq!(taken_chk["available"], false);

    // 4. Search directory by Unicode handle & publicId prefix
    let search_kyrgyz: Value = client
        .get(format!("{}/api/v1/search", srv.base_url))
        .query(&[("q", "АкЖол")])
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(search_kyrgyz["results"].as_array().unwrap().len(), 1);
    assert_eq!(search_kyrgyz["results"][0]["publicId"], alice_id);
    assert_eq!(search_kyrgyz["results"][0]["handle"], "АкЖол_өүң");

    let search_zh: Value = client
        .get(format!("{}/api/v1/search", srv.base_url))
        .query(&[("q", "匿名者")])
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(search_zh["results"].as_array().unwrap().len(), 1);
    assert_eq!(search_zh["results"][0]["publicId"], bob_id);

    let prefix = &alice_id[..8];
    let search_hex: Value = client
        .get(format!("{}/api/v1/search", srv.base_url))
        .query(&[("q", prefix)])
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert!(search_hex["results"]
        .as_array()
        .unwrap()
        .iter()
        .any(|r| r["publicId"] == alice_id));

    // Resolve-key by publicId & masterEd25519Hex
    let resolve: Value = client
        .get(format!("{}/api/v1/account/resolve-key", srv.base_url))
        .query(&[(
            "key",
            hex::encode(alice_seed.master_signing_key().verifying_key().ed25519),
        )])
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(resolve["publicId"], alice_id);
    assert_eq!(resolve["exists"], true);

    // 5. Connect Alice on WS, then test non-master cannot burn, then Master burns account
    let (_ws_tx, mut ws_rx) = ws_connect_and_auth(
        &srv.ws_url,
        &alice_id,
        &hex::encode(alice_dev_id),
        &alice_dev_sk,
        true,
    )
    .await;

    // Non-master (device key) MUST NOT burn account
    let bad_burn_nonce = fetch_challenge(&client, &srv.base_url, &alice_id, "burn_account").await;
    let bad_burn_sig = sign_auth(
        &alice_dev_sk,
        "burn_account",
        &alice_id,
        &bad_burn_nonce,
        "BURN_FOREVER",
    );
    let bad_burn_resp = client
        .post(format!("{}/api/v1/account/burn", srv.base_url))
        .json(&json!({
            "publicId": alice_id,
            "nonce": bad_burn_nonce,
            "signature": bad_burn_sig
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(bad_burn_resp.status().as_u16(), 401);

    // Master burns account forever
    let burn_nonce = fetch_challenge(&client, &srv.base_url, &alice_id, "burn_account").await;
    let burn_sig = sign_auth(
        &alice_seed.master_signing_key(),
        "burn_account",
        &alice_id,
        &burn_nonce,
        "BURN_FOREVER",
    );
    let burn_resp = client
        .post(format!("{}/api/v1/account/burn", srv.base_url))
        .json(&json!({
            "publicId": alice_id,
            "nonce": burn_nonce,
            "signature": burn_sig
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(burn_resp.status().as_u16(), 200);
    let burn_json: Value = burn_resp.json().await.unwrap();
    assert_eq!(burn_json["status"], "burned_forever");

    // WS session should receive burn notice and close
    let ws_notice = tokio::time::timeout(Duration::from_secs(2), ws_rx.next())
        .await
        .unwrap();
    if let Some(Ok(WsMsg::Text(txt))) = ws_notice {
        let v: Value = serde_json::from_str(&txt).unwrap();
        assert_eq!(v["type"], "account_burned");
    }

    // Endpoints return 410 Gone for burned account
    let gone_passport = client
        .get(format!("{}/api/v1/passport/{}", srv.base_url, alice_id))
        .send()
        .await
        .unwrap();
    assert_eq!(gone_passport.status().as_u16(), 410);

    let gone_resolve = client
        .get(format!("{}/api/v1/account/resolve-key", srv.base_url))
        .query(&[("key", &alice_id)])
        .send()
        .await
        .unwrap();
    assert_eq!(gone_resolve.status().as_u16(), 410);

    // Handle is freed after burn
    let freed_chk: Value = client
        .get(format!("{}/api/v1/handle/check", srv.base_url))
        .query(&[("handle", "АкЖол_өүң")])
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(freed_chk["available"], true);
}

#[tokio::test]
async fn test_recover_lite_and_lockout() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    let (_seed, _dev_sk, _dev_id, alice_id, _p, _b64) =
        register_identity(&client, &srv.base_url, Some("lite_tester"), "secret_lite_token_99")
            .await;

    let new_dev_sk = HybridSigningKey::generate();
    let new_dev_id = hex::encode([0x22u8; 16]);
    let new_dev_pk = hex::encode(new_dev_sk.verifying_key().ed25519);

    // 5 failed attempts -> 401
    for i in 0..5 {
        let resp = client
            .post(format!("{}/api/v1/account/recover-lite", srv.base_url))
            .json(&json!({
                "publicId": alice_id,
                "liteAuthTokenHex": format!("wrong_token_{i}"),
                "newDeviceIdHex": new_dev_id,
                "newDevicePkHex": new_dev_pk
            }))
            .send()
            .await
            .unwrap();
        assert_eq!(resp.status().as_u16(), 401);
    }

    // 6th attempt even with right token -> 429 lockout
    let locked_resp = client
        .post(format!("{}/api/v1/account/recover-lite", srv.base_url))
        .json(&json!({
            "publicId": alice_id,
            "liteAuthTokenHex": "secret_lite_token_99",
            "newDeviceIdHex": new_dev_id,
            "newDevicePkHex": new_dev_pk
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(locked_resp.status().as_u16(), 429);

    // On a fresh account: valid recover-lite succeeds & allows Ed25519 WS auth
    let (_b_seed, _b_sk, _b_id, bob_id, _bp, _bb64) =
        register_identity(&client, &srv.base_url, Some("bob_lite"), "bob_token_777").await;
    let bob_lite_sk = HybridSigningKey::generate();
    let bob_lite_dev_id = hex::encode([0x33u8; 16]);
    let bob_lite_pk = hex::encode(bob_lite_sk.verifying_key().ed25519);

    let ok_resp = client
        .post(format!("{}/api/v1/account/recover-lite", srv.base_url))
        .json(&json!({
            "publicId": bob_id,
            "liteAuthTokenHex": "bob_token_777",
            "newDeviceIdHex": bob_lite_dev_id,
            "newDevicePkHex": bob_lite_pk,
            "newDeviceName": "Tablet Lite"
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(ok_resp.status().as_u16(), 200);
    let ok_json: Value = ok_resp.json().await.unwrap();
    assert_eq!(ok_json["status"], "recovered_lite");
    assert_eq!(ok_json["role"], "linked");
    assert_eq!(ok_json["emptyAccount"], true);
    assert_eq!(ok_json["handle"], "bob_lite");

    // Connect recovered lite device via Ed25519-only WS auth (empty mldsaBase64)
    let (_ws_tx, _ws_rx) =
        ws_connect_and_auth(&srv.ws_url, &bob_id, &bob_lite_dev_id, &bob_lite_sk, false).await;

}

#[tokio::test]
async fn recover_without_password_is_disabled() {
    // A fresh server isolates this assertion from the lockout test's per-IP rate limit.
    let srv = spawn_test_server().await;
    let client = Client::new();
    let bob_lite_dev_id = hex::encode([2u8;16]);
    let bob_lite_pk = hex::encode(HybridSigningKey::generate().verifying_key().ed25519);

    let no_pw_seed = MasterSeed::generate_24(identity::seed::SeedLanguage::English).unwrap().1;
    let no_pw_sk = no_pw_seed.master_signing_key();
    let no_pw_vk = no_pw_sk.verifying_key().clone();
    let no_pw_pid = identity::passport::public_id_of(&no_pw_vk);
    let no_pw_dev_id = hex::encode(no_pw_seed.master_device_id());
    let no_pw_body = PassportBody {
        version: 1,
        created_at: 1_700_000_000,
        master: no_pw_vk.clone(),
        devices: vec![DeviceEntry {
            device_id: no_pw_seed.master_device_id(),
            key: no_pw_vk,
            added_at: 1_700_000_000,
            revoked: false,
        }],
        prekey: generate_keypair().public_key().clone(),
        encrypted_profile: vec![],
    };
    let no_pw_passport = Passport::sign(no_pw_body, &no_pw_sk).unwrap();
    let no_pw_b64 = BASE64.encode(no_pw_passport.to_bytes());
    let no_pw_nonce = fetch_challenge(&client, &srv.base_url, &no_pw_pid, "register").await;
    let no_pw_sig = sign_auth(&no_pw_sk, "register", &no_pw_pid, &no_pw_nonce, "|1");
    let reg_no_pw = client
        .post(format!("{}/api/v1/account/register", srv.base_url))
        .json(&json!({
            "publicId": no_pw_pid,
            "passportBlobBase64": no_pw_b64,
            "nonce": no_pw_nonce,
            "signature": no_pw_sig,
            "deviceIdHex": no_pw_dev_id
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(reg_no_pw.status().as_u16(), 200);

    let recover_no_pw = client
        .post(format!("{}/api/v1/account/recover-lite", srv.base_url))
        .json(&json!({
            "publicId": no_pw_pid,
            "liteAuthTokenHex": "any",
            "newDeviceIdHex": bob_lite_dev_id,
            "newDevicePkHex": bob_lite_pk
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(recover_no_pw.status().as_u16(), 400);
}

#[tokio::test]
async fn test_device_link_qr_ack_deletes_bin_and_revoke_blocks_non_master() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    let (alice_seed, alice_dev1_sk, alice_dev1_id, alice_id, alice_p1, _b64) =
        register_identity(&client, &srv.base_url, Some("qr_master"), "qr_token").await;

    // 1. New device initiates QR device-link
    let eph_kem = generate_keypair();
    let eph_kem_b64 = BASE64.encode(&eph_kem.public_key().mlkem);
    let init_resp: Value = client
        .post(format!("{}/api/v1/device-link/init", srv.base_url))
        .json(&json!({
            "ephemeralKemPkB64": eph_kem_b64,
            "deviceName": "Laptop"
        }))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    let sid = init_resp["sessionId"].as_str().unwrap().to_string();
    assert!(init_resp["qrUri"]
        .as_str()
        .unwrap()
        .starts_with(&format!("anongram://link?sid={sid}&fp=")));

    // 2. Master fetches session
    let sess_resp: Value = client
        .get(format!("{}/api/v1/device-link/session/{}", srv.base_url, sid))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(sess_resp["status"], "pending");
    assert_eq!(sess_resp["ephemeralKemPkB64"], eph_kem_b64);

    // 3. Master approves with Passport v2 + encrypted archive
    let alice_dev2_sk = HybridSigningKey::from_seeds(&[71;32], &[72;32]);
    let alice_dev2_id = [0x44u8; 16];
    let alice_dev2_id_hex = hex::encode(alice_dev2_id);
    let mut devices_v2 = alice_p1.body().devices.clone();
    devices_v2.push(DeviceEntry {
        device_id: alice_dev2_id,
        key: alice_dev2_sk.verifying_key().clone(),
        added_at: 1_700_000_050,
        revoked: false,
    });
    let (_p2, p2_b64) = make_signed_passport(&alice_seed, 2, devices_v2.clone());

    let approve_nonce =
        fetch_challenge(&client, &srv.base_url, &alice_id, "update_passport").await;
    let approve_sig = sign_auth(
        &alice_seed.master_signing_key(),
        "update_passport",
        &alice_id,
        &approve_nonce,
        "2",
    );
    let archive_bytes = b"encrypted_history_archive_payload_12345";
    let archive_b64 = BASE64.encode(archive_bytes);

    let approve_resp = client
        .post(format!("{}/api/v1/device-link/approve", srv.base_url))
        .json(&json!({
            "sessionId": sid,
            "publicId": alice_id,
            "nonce": approve_nonce,
            "signature": approve_sig,
            "passportBlobBase64": p2_b64,
            "newDeviceIdHex": alice_dev2_id_hex,
            "newDevicePkHex": hex::encode(alice_dev2_sk.verifying_key().ed25519),
            "newDeviceName": "Laptop",
            "encryptedArchiveB64": archive_b64
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(approve_resp.status().as_u16(), 200);

    let pk = BASE64.encode(generate_keypair().public_key().to_bytes());
    let expiry = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_secs()+3600;
    let transcript = format!("ANONGRAM_LINKED_KEM_V1|{alice_id}|{alice_dev2_id_hex}|{expiry}|{pk}");
    for valid in [false,true] {
        let nonce = fetch_challenge(&client,&srv.base_url,&alice_id,"update_prekeys").await;
        let auth = format!("ANONGRAM_AUTH_V1|update_prekeys|{alice_id}|{nonce}|{transcript}");
        let proof_seed = if valid { [71;32] } else { [73;32] };
        let r = client.post(format!("{}/api/v1/linked-prekeys",srv.base_url)).json(&json!({
            "publicId":alice_id,"deviceId":alice_dev2_id_hex,"pk":pk,"expiresAt":expiry,"nonce":nonce,
            "proof":hex::encode(crypto::sign::sign_ed25519_raw(&proof_seed,transcript.as_bytes())),
            "auth":hex::encode(crypto::sign::sign_ed25519_raw(&[71;32],auth.as_bytes()))
        })).send().await.unwrap();
        assert_eq!(r.status().is_success(),valid);
    }
    let key:Value=client.get(format!("{}/api/v1/linked-prekeys/{alice_id}/{alice_dev2_id_hex}",srv.base_url))
        .send().await.unwrap().json().await.unwrap();
    assert_eq!(key["pk"],pk);

    let bin_path = srv.transfers_dir.join(format!("{sid}.bin"));
    assert!(bin_path.exists(), "transfer .bin file must exist before ack");

    // 4. New device polls and retrieves encrypted archive
    let poll_resp: Value = client
        .get(format!("{}/api/v1/device-link/poll/{}", srv.base_url, sid))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(poll_resp["status"], "approved");
    assert_eq!(poll_resp["publicId"], alice_id);
    assert_eq!(poll_resp["deviceIdHex"], alice_dev2_id_hex);
    assert_eq!(poll_resp["encryptedArchiveB64"], archive_b64);

    // 5. New device acks -> temp .bin file must be deleted immediately
    let ack_resp = client
        .post(format!("{}/api/v1/device-link/ack", srv.base_url))
        .json(&json!({ "sessionId": sid }))
        .send()
        .await
        .unwrap();
    assert_eq!(ack_resp.status().as_u16(), 200);
    assert!(!bin_path.exists(), "transfer .bin file must be deleted on ack");

    // 6. Connect new linked device over WS
    let (_d2_tx, mut d2_rx) = ws_connect_and_auth(
        &srv.ws_url,
        &alice_id,
        &alice_dev2_id_hex,
        &alice_dev2_sk,
        true,
    )
    .await;

    // 7. Non-master (linked device) MUST NOT be able to revoke a device
    let mut devices_v3 = devices_v2.clone();
    devices_v3[1].revoked = true;
    let (_p3, p3_b64) = make_signed_passport(&alice_seed, 3, devices_v3);

    let bad_rev_nonce =
        fetch_challenge(&client, &srv.base_url, &alice_id, "device_revoke").await;
    let bad_rev_sig = sign_auth(
        &alice_dev2_sk,
        "device_revoke",
        &alice_id,
        &bad_rev_nonce,
        &alice_dev2_id_hex,
    );
    let bad_rev_resp = client
        .post(format!("{}/api/v1/device/revoke", srv.base_url))
        .json(&json!({
            "publicId": alice_id,
            "revokedDeviceIdHex": alice_dev2_id_hex,
            "nonce": bad_rev_nonce,
            "signature": bad_rev_sig,
            "passportBlobBase64": p3_b64
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(bad_rev_resp.status().as_u16(), 401);

    // 8. Master revokes linked device
    let rev_nonce = fetch_challenge(&client, &srv.base_url, &alice_id, "device_revoke").await;
    let rev_sig = sign_auth(
        &alice_seed.master_signing_key(),
        "device_revoke",
        &alice_id,
        &rev_nonce,
        &alice_dev2_id_hex,
    );
    let rev_resp = client
        .post(format!("{}/api/v1/device/revoke", srv.base_url))
        .json(&json!({
            "publicId": alice_id,
            "revokedDeviceIdHex": alice_dev2_id_hex,
            "nonce": rev_nonce,
            "signature": rev_sig,
            "passportBlobBase64": p3_b64
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(rev_resp.status().as_u16(), 200);

    // Linked device WS receives device_revoked and cannot reconnect
    let rev_notice = tokio::time::timeout(Duration::from_secs(2), d2_rx.next())
        .await
        .unwrap();
    if let Some(Ok(WsMsg::Text(txt))) = rev_notice {
        let v: Value = serde_json::from_str(&txt).unwrap();
        assert_eq!(v["type"], "device_revoked");
    }

    let (re_stream, _) = connect_async(&srv.ws_url).await.unwrap();
    let (mut re_sink, mut re_src) = re_stream.split();
    re_sink
        .send(WsMsg::Text(
            json!({
                "type": "auth_init",
                "publicId": alice_id,
                "deviceId": alice_dev2_id_hex
            })
            .to_string(),
        ))
        .await
        .unwrap();
    let err_frame: Value = match re_src.next().await.unwrap().unwrap() {
        WsMsg::Text(t) => serde_json::from_str(&t).unwrap(),
        other => panic!("unexpected ws frame: {other:?}"),
    };
    assert_eq!(err_frame["type"], "auth_error");
    assert_eq!(err_frame["error"], "device_revoked");

    // Master device can still connect cleanly
    let _ = ws_connect_and_auth(
        &srv.ws_url,
        &alice_id,
        &hex::encode(alice_dev1_id),
        &alice_dev1_sk,
        true,
    )
    .await;
}

#[tokio::test]
async fn test_multi_envelope_live_delivery_and_offline_flush() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    // Register Alice (sender) and Bob (recipient with 2 devices)
    let (_a_seed, a_dev_sk, a_dev_id, alice_id, _ap, _ab64) =
        register_identity(&client, &srv.base_url, Some("sender_a"), "tok_a").await;
    let (_b_seed, b_dev1_sk, b_dev1_id, bob_id, _bp, _bb64) =
        register_identity(&client, &srv.base_url, Some("recip_b"), "tok_b").await;

    // Add second linked device for Bob via recover-lite
    let b_dev2_sk = HybridSigningKey::generate();
    let b_dev2_id_hex = hex::encode([0x55u8; 16]);
    let rec_resp = client
        .post(format!("{}/api/v1/account/recover-lite", srv.base_url))
        .json(&json!({
            "publicId": bob_id,
            "liteAuthTokenHex": "tok_b",
            "newDeviceIdHex": b_dev2_id_hex,
            "newDevicePkHex": hex::encode(b_dev2_sk.verifying_key().ed25519)
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(rec_resp.status().as_u16(), 200);

    // Connect Alice & Bob Device 1 (Bob Device 2 stays offline)
    let (mut a_tx, mut a_rx) = ws_connect_and_auth(
        &srv.ws_url,
        &alice_id,
        &hex::encode(a_dev_id),
        &a_dev_sk,
        true,
    )
    .await;
    let b_dev1_id_hex = hex::encode(b_dev1_id);
    let (_b1_tx, mut b1_rx) =
        ws_connect_and_auth(&srv.ws_url, &bob_id, &b_dev1_id_hex, &b_dev1_sk, true).await;

    // Alice sends multi_envelope for both Bob devices
    let cipher_b64 = BASE64.encode(b"super_secret_pq_ciphertext");
    let wrap1_b64 = BASE64.encode(b"cek_for_dev1");
    let wrap2_b64 = BASE64.encode(b"cek_for_dev2");
    a_tx.send(WsMsg::Text(
        json!({
            "type": "multi_envelope",
            "recipientId": bob_id,
            "wraps": [
                { "targetDeviceId": b_dev1_id_hex, "wrappedCekB64": wrap1_b64 },
                { "targetDeviceId": b_dev2_id_hex, "wrappedCekB64": wrap2_b64 }
            ],
            "shieldLevel": "dr_v1",
            "clientMsgTag": "queued-message-tag",
            "ciphertextB64": cipher_b64
        })
        .to_string(),
    ))
    .await
    .unwrap();

    // Sender receives ack (1 delivered, 1 queued)
    let ack: Value = match tokio::time::timeout(Duration::from_secs(2), a_rx.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap()
    {
        WsMsg::Text(t) => serde_json::from_str(&t).unwrap(),
        other => panic!("unexpected: {other:?}"),
    };
    assert_eq!(ack["type"], "ack");
    assert_eq!(ack["delivered"], true);
    assert_eq!(ack["deliveredCount"], 1);
    assert_eq!(ack["queuedCount"], 1);

    // Bob Device 1 receives live envelope immediately
    let b1_env: Value = match tokio::time::timeout(Duration::from_secs(2), b1_rx.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap()
    {
        WsMsg::Text(t) => serde_json::from_str(&t).unwrap(),
        other => panic!("unexpected: {other:?}"),
    };
    assert_eq!(b1_env["type"], "envelope");
    assert_eq!(b1_env["senderId"], alice_id);
    assert_eq!(b1_env["wrappedCekB64"], wrap1_b64);
    assert_eq!(b1_env["ciphertextB64"], cipher_b64);

    // Route a deletion through HTTP while the linked device is still offline.
    // The recipient needs the original ratchet packet and the deletion in order.
    let deletion_cipher = BASE64.encode(b"encrypted deletion");
    let nonce = fetch_challenge(&client, &srv.base_url, &alice_id, "relay_send").await;
    let actor = hex::encode(a_dev_id);
    let master = _a_seed.master_signing_key();
    let response = client.post(format!("{}/api/v1/relay/send", srv.base_url))
        .json(&json!({
            "publicId": alice_id,
            "deviceIdHex": actor,
            "nonce": nonce,
            "signature": sign_auth(&master, "relay_send", &alice_id, &nonce, &actor),
            "envelope": {
                "type": "multi_envelope",
                "recipientId": bob_id,
                "retractMsgTag": "queued-message-tag",
                "wraps": [
                    {"targetDeviceId": b_dev1_id_hex, "wrappedCekB64": wrap1_b64},
                    {"targetDeviceId": b_dev2_id_hex, "wrappedCekB64": wrap2_b64}
                ],
                "shieldLevel": "dr_v1",
                "ciphertextB64": deletion_cipher
            }
        }))
        .send().await.unwrap();
    assert_eq!(response.status().as_u16(), 200);
    let ack: Value = response.json().await.unwrap();
    assert_eq!(ack["deliveredCount"], 1);
    assert_eq!(ack["queuedCount"], 1);
    // Bob Device 2 connects later -> receives queued offline envelope right after auth_ack
    let (_b2_tx, mut b2_rx) =
        ws_connect_and_auth(&srv.ws_url, &bob_id, &b_dev2_id_hex, &b_dev2_sk, false).await;
    let b2_env: Value = match tokio::time::timeout(Duration::from_secs(2), b2_rx.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap()
    {
        WsMsg::Text(t) => serde_json::from_str(&t).unwrap(),
        other => panic!("unexpected: {other:?}"),
    };
    assert_eq!(b2_env["type"], "envelope");
    assert_eq!(b2_env["targetDeviceId"], b_dev2_id_hex);
    assert_eq!(b2_env["wrappedCekB64"], wrap2_b64);
    assert_eq!(b2_env["ciphertextB64"], cipher_b64);
    let delete_frame = tokio::time::timeout(Duration::from_secs(2), b2_rx.next())
        .await.unwrap().unwrap().unwrap().into_text().unwrap();
    let delete_frame: Value = serde_json::from_str(&delete_frame).unwrap();
    assert_eq!(delete_frame["targetDeviceId"], b_dev2_id_hex);
    assert_eq!(delete_frame["ciphertextB64"], deletion_cipher);
    assert!(delete_frame["serverSeq"].as_i64() > b2_env["serverSeq"].as_i64());

}

#[tokio::test]
async fn test_device_capabilities_reject_session_ttl_and_dev_ai_models() {
    let srv = spawn_test_server().await;
    let client = reqwest::Client::new();
    let (seed, master_dev_sk, master_dev_id, public_id, _passport, _blob) =
        register_identity(&client, &srv.base_url, Some("devices_owner"), "tok_dev").await;

    // 1. Dev AI models endpoint is available cleanly without exposing keys
    let models_resp = client
        .get(format!("{}/api/v1/dev-ai/models", srv.base_url))
        .headers(signed_read(&master_dev_sk,master_dev_id,&public_id,"dev_ai","dev_ai"))
        .send()
        .await
        .unwrap();
    assert_eq!(models_resp.status().as_u16(), 200);
    let models_json: Value = models_resp.json().await.unwrap();
    assert!(!models_json["models"].as_array().unwrap().is_empty());

    // 2. Link init with platform metadata + reject immediately deletes session
    let init_reject = client
        .post(format!("{}/api/v1/device-link/init", srv.base_url))
        .json(&json!({
            "ephemeralKemPkB64": BASE64.encode(b"eph_reject_pk"),
            "deviceName": "Firefox 160 Web",
            "platform": "firefox",
            "appVersion": "AnonGram Web 2.3"
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(init_reject.status().as_u16(), 200);
    let init_rej_json: Value = init_reject.json().await.unwrap();
    let rej_sid = init_rej_json["sessionId"].as_str().unwrap().to_string();
    assert_eq!(init_rej_json["platform"], "firefox");

    let sess_resp = client
        .get(format!("{}/api/v1/device-link/session/{rej_sid}", srv.base_url))
        .send()
        .await
        .unwrap();
    assert_eq!(sess_resp.status().as_u16(), 200);
    let sess_json: Value = sess_resp.json().await.unwrap();
    assert_eq!(sess_json["platform"], "firefox");
    assert_eq!(sess_json["appVersion"], "AnonGram Web 2.3");

    let reject_resp = client
        .post(format!("{}/api/v1/device-link/reject", srv.base_url))
        .json(&json!({ "sessionId": rej_sid }))
        .send()
        .await
        .unwrap();
    assert_eq!(reject_resp.status().as_u16(), 200);

    let after_reject = client
        .get(format!("{}/api/v1/device-link/session/{rej_sid}", srv.base_url))
        .send()
        .await
        .unwrap();
    assert_eq!(after_reject.status().as_u16(), 404);

    // 3. Link second device via recover-lite, update capabilities & session TTL
    let linked_sk = HybridSigningKey::generate();
    let linked_id_hex = hex::encode([0x77u8; 16]);
    let rec_resp = client
        .post(format!("{}/api/v1/account/recover-lite", srv.base_url))
        .json(&json!({
            "publicId": public_id,
            "liteAuthTokenHex": "tok_dev",
            "newDeviceIdHex": linked_id_hex,
            "newDevicePkHex": hex::encode(linked_sk.verifying_key().ed25519)
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(rec_resp.status().as_u16(), 200);

    // Update capabilities on linked device
    let nonce_cap = fetch_challenge(&client, &srv.base_url, &public_id, "device_cap").await;
    let master_sk = seed.master_signing_key();
    let cap_extra = format!("{linked_id_hex}:0:1");
    let cap_sig_json = sign_auth(&master_sk, "device_cap", &public_id, &nonce_cap, &cap_extra);
    let cap_resp = client
        .post(format!("{}/api/v1/device/capabilities", srv.base_url))
        .json(&json!({
            "publicId": public_id,
            "deviceIdHex": linked_id_hex,
            "acceptSecretChats": false,
            "acceptCalls": true,
            "nonce": nonce_cap,
            "signature": cap_sig_json
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(cap_resp.status().as_u16(), 200);

    // Update session auto-terminate TTL (365 days = 1 год ровно)
    let nonce_ttl = fetch_challenge(&client, &srv.base_url, &public_id, "session_ttl").await;
    let ttl_secs = 365i64 * 86400i64;
    let ttl_sig_json = sign_auth(&master_sk, "session_ttl", &public_id, &nonce_ttl, &ttl_secs.to_string());
    let ttl_resp = client
        .post(format!("{}/api/v1/account/session-ttl", srv.base_url))
        .json(&json!({
            "publicId": public_id,
            "ttlSecs": ttl_secs,
            "nonce": nonce_ttl,
            "signature": ttl_sig_json
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(ttl_resp.status().as_u16(), 200);

    // Verify GET /api/v1/account/:id/devices returns updated TTL & capabilities
    let devs_json: Value = client
        .get(format!("{}/api/v1/account/{public_id}/devices", srv.base_url))
        .headers(signed_read(&master_dev_sk,master_dev_id,&public_id,"devices_list",&public_id))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(devs_json["sessionAutoTerminateSecs"].as_i64(), Some(ttl_secs));
    let devs = devs_json["devices"].as_array().unwrap();
    let linked_entry = devs
        .iter()
        .find(|d| d["deviceIdHex"].as_str() == Some(linked_id_hex.as_str()))
        .unwrap();
    assert_eq!(linked_entry["acceptSecretChats"].as_bool(), Some(false));
    assert_eq!(linked_entry["acceptCalls"].as_bool(), Some(true));
    let _ = (master_dev_sk, master_dev_id);
}

#[tokio::test]
async fn test_streamed_transfer_chunks_upload_fetch_and_ack() {
    let srv = spawn_test_server().await;
    let client = Client::new();
    let (seed, _master_sk, _master_id, public_id, _p1, _p1_b64) =
        register_identity(&client, &srv.base_url, Some("stream_owner"), "tok_stream").await;

    // 1. Init link session
    let init_resp: Value = client
        .post(format!("{}/api/v1/device-link/init", srv.base_url))
        .json(&json!({
            "ephemeralKemPkB64": BASE64.encode(b"eph_stream_pk"),
            "deviceName": "Stream Target",
            "platform": "android",
            "appVersion": "1.2.0"
        }))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    let sid = init_resp["sessionId"].as_str().unwrap().to_string();

    // 2. Approve session
    let dev2_sk = HybridSigningKey::generate();
    let dev2_id = [0x88u8; 16];
    let dev2_id_hex = hex::encode(dev2_id);
    let (_p2, p2_b64) = make_signed_passport(
        &seed,
        2,
        vec![DeviceEntry {
            device_id: dev2_id,
            key: dev2_sk.verifying_key().clone(),
            added_at: 1_700_000_100,
            revoked: false,
        }],
    );
    let nonce = fetch_challenge(&client, &srv.base_url, &public_id, "update_passport").await;
    let sig = sign_auth(&seed.master_signing_key(), "update_passport", &public_id, &nonce, "2");
    let app_resp = client
        .post(format!("{}/api/v1/device-link/approve", srv.base_url))
        .json(&json!({
            "sessionId": sid,
            "publicId": public_id,
            "nonce": nonce,
            "signature": sig,
            "passportBlobBase64": p2_b64,
            "newDeviceIdHex": dev2_id_hex,
            "newDevicePkHex": hex::encode(dev2_sk.verifying_key().ed25519),
            "newDeviceName": "Stream Target",
            "encryptedArchiveB64": BASE64.encode(b"bootstrap_manifest_stub")
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(app_resp.status().as_u16(), 200);

    // 3. Upload 3 encrypted chunks (seq 0..=2)
    for (seq, kind, is_final, bytes) in [
        (0i64, "CHAT_BATCH", false, b"enc_chat_0".as_slice()),
        (1i64, "CHAT_BATCH", false, b"enc_chat_1".as_slice()),
        (2i64, "MEDIA_PART", true, b"enc_media_2".as_slice()),
    ] {
        let up = client
            .post(format!("{}/api/v1/device-link/chunk/{sid}", srv.base_url))
            .json(&json!({
                "publicId": public_id,
                "seq": seq,
                "kind": kind,
                "isFinal": is_final,
                "encryptedChunkB64": BASE64.encode(bytes)
            }))
            .send()
            .await
            .unwrap();
        assert_eq!(up.status().as_u16(), 200);
    }

    assert!(srv.transfers_dir.join(format!("{sid}_0.chk")).exists());
    assert!(srv.transfers_dir.join(format!("{sid}_2.chk")).exists());

    // 4. Receiver fetches first 2 chunks & acks up to seq=1
    let page1: Value = client
        .get(format!("{}/api/v1/device-link/chunks/{sid}?afterSeq=-1&limit=2", srv.base_url))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    let arr1 = page1["chunks"].as_array().unwrap();
    assert_eq!(arr1.len(), 2);
    assert_eq!(arr1[0]["seq"], 0);
    assert_eq!(arr1[1]["seq"], 1);
    assert_eq!(arr1[1]["isFinal"], false);

    let ack_c = client
        .post(format!("{}/api/v1/device-link/chunk-ack", srv.base_url))
        .json(&json!({ "sessionId": sid, "upToSeq": 1 }))
        .send()
        .await
        .unwrap();
    assert_eq!(ack_c.status().as_u16(), 200);
    assert!(!srv.transfers_dir.join(format!("{sid}_0.chk")).exists());
    assert!(!srv.transfers_dir.join(format!("{sid}_1.chk")).exists());
    assert!(srv.transfers_dir.join(format!("{sid}_2.chk")).exists());

    // 5. Receiver fetches final chunk seq=2 and sends final device-link/ack
    let page2: Value = client
        .get(format!("{}/api/v1/device-link/chunks/{sid}?afterSeq=1&limit=4", srv.base_url))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    let arr2 = page2["chunks"].as_array().unwrap();
    assert_eq!(arr2.len(), 1);
    assert_eq!(arr2[0]["seq"], 2);
    assert_eq!(arr2[0]["isFinal"], true);

    let ack_fin = client
        .post(format!("{}/api/v1/device-link/ack", srv.base_url))
        .json(&json!({ "sessionId": sid }))
        .send()
        .await
        .unwrap();
    assert_eq!(ack_fin.status().as_u16(), 200);
    assert!(!srv.transfers_dir.join(format!("{sid}_2.chk")).exists());
    assert!(!srv.transfers_dir.join(format!("{sid}.bin")).exists());
}

#[tokio::test]
async fn test_session_auto_terminate_6_months_and_1_year_enforced() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    let (seed, master_dev_sk, master_dev_id, public_id, _passport, _b64) =
        register_identity(&client, &srv.base_url, None, "ttl_token").await;
    let master_sk = seed.master_signing_key();

    let linked_dev_id_bytes = [0xdd; 16];
    let linked_dev_id = hex::encode(linked_dev_id_bytes);
    let linked_sk = HybridSigningKey::generate();
    let linked_pk = hex::encode(linked_sk.verifying_key().ed25519);

    // Link via QR & approve so linked device exists in devices table
    let init_res: Value = client
        .post(format!("{}/api/v1/device-link/init", srv.base_url))
        .json(&json!({
            "ephemeralKemPkB64": BASE64.encode(&generate_keypair().public_key().mlkem),
            "deviceName": "Test Tablet"
        }))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    let sid = init_res["sessionId"].as_str().unwrap().to_string();

    let (_, updated_b64) = make_signed_passport(
        &seed,
        2,
        vec![
            DeviceEntry {
                device_id: master_dev_id,
                added_at: 1_700_000_000,
                key: master_dev_sk.verifying_key().clone(),
                revoked: false,
            },
            DeviceEntry {
                device_id: linked_dev_id_bytes,
                added_at: 1_700_000_010,
                key: linked_sk.verifying_key().clone(),
                revoked: false,
            },
        ],
    );

    let approve_nonce =
        fetch_challenge(&client, &srv.base_url, &public_id, "update_passport").await;
    let approve_sig = sign_auth(&master_sk, "update_passport", &public_id, &approve_nonce, "2");
    let approve_resp = client
        .post(format!("{}/api/v1/device-link/approve", srv.base_url))
        .json(&json!({
            "sessionId": sid,
            "publicId": public_id,
            "nonce": approve_nonce,
            "signature": approve_sig,
            "passportBlobBase64": updated_b64,
            "newDeviceIdHex": linked_dev_id,
            "newDevicePkHex": linked_pk,
            "newDeviceName": "Test Tablet",
            "encryptedArchiveB64": BASE64.encode(b"archive")
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(approve_resp.status().as_u16(), 200);

    // Set 6 months (180 days) via /api/v1/account/session-ttl and verify
    let six_months_secs = 180 * 86_400i64;
    let ttl_nonce_6m = fetch_challenge(&client, &srv.base_url, &public_id, "session_ttl").await;
    let ttl_sig_6m = sign_auth(
        &master_sk,
        "session_ttl",
        &public_id,
        &ttl_nonce_6m,
        &six_months_secs.to_string(),
    );
    let set_6m = client
        .post(format!("{}/api/v1/account/session-ttl", srv.base_url))
        .json(&json!({
            "publicId": public_id,
            "ttlSecs": six_months_secs,
            "nonce": ttl_nonce_6m,
            "signature": ttl_sig_6m
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(set_6m.status().as_u16(), 200);

    let snap_6m: Value = client
        .get(format!("{}/api/v1/account/{public_id}/devices", srv.base_url))
        .headers(signed_read(&master_dev_sk,master_dev_id,&public_id,"devices_list",&public_id))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(snap_6m["sessionAutoTerminateSecs"], six_months_secs);

    // Update to 1 year exact (365 days) and verify server stores 31_536_000 secs
    let one_year_secs = 365 * 86_400i64;
    let ttl_nonce_1y = fetch_challenge(&client, &srv.base_url, &public_id, "session_ttl").await;
    let ttl_sig_1y = sign_auth(
        &master_sk,
        "session_ttl",
        &public_id,
        &ttl_nonce_1y,
        &one_year_secs.to_string(),
    );
    let set_1y = client
        .post(format!("{}/api/v1/account/session-ttl", srv.base_url))
        .json(&json!({
            "publicId": public_id,
            "ttlSecs": one_year_secs,
            "nonce": ttl_nonce_1y,
            "signature": ttl_sig_1y
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(set_1y.status().as_u16(), 200);

    let snap_1y: Value = client
        .get(format!("{}/api/v1/account/{public_id}/devices", srv.base_url))
        .headers(signed_read(&master_dev_sk,master_dev_id,&public_id,"devices_list",&public_id))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(snap_1y["sessionAutoTerminateSecs"], one_year_secs);
    assert_eq!(snap_1y["devices"].as_array().unwrap().len(), 2);

    // Direct Db::cleanup_expired enforcement for 6 months (180d) vs 1 year (365d)
    let db = Db::open_in_memory().unwrap();
    let now = 2_000_000_000i64;
    db.with_conn(|c| {
        c.execute(
            "INSERT INTO accounts(public_id, master_ed25519_hex, master_mldsa_b64, passport_version, passport_blob_b64, lite_recovery_verifier, status, session_auto_terminate_secs, created_at, updated_at)
             VALUES('acct6m', 'ed', 'ml', 1, 'blob', 'verif1', 'active', ?1, ?2, ?2)",
            [six_months_secs, now],
        )?;
        c.execute(
            "INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, added_at, last_seen_at)
             VALUES('acct6m', 'master_dev', 'pk1', 'Master', 'master', ?1, ?2)",
            [now - 400 * 86_400, now - 400 * 86_400],
        )?;
        c.execute(
            "INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, added_at, last_seen_at)
             VALUES('acct6m', 'stale_linked', 'pk2', 'Linked Old', 'linked', ?1, ?2)",
            [now - 200 * 86_400, now - 181 * 86_400],
        )?;
        c.execute(
            "INSERT INTO accounts(public_id, master_ed25519_hex, master_mldsa_b64, passport_version, passport_blob_b64, lite_recovery_verifier, status, session_auto_terminate_secs, created_at, updated_at)
             VALUES('acct1y', 'ed', 'ml', 1, 'blob', 'verif2', 'active', ?1, ?2, ?2)",
            [one_year_secs, now],
        )?;
        c.execute(
            "INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, added_at, last_seen_at)
             VALUES('acct1y', 'still_ok_linked', 'pk3', 'Linked 200d', 'linked', ?1, ?2)",
            [now - 200 * 86_400, now - 200 * 86_400],
        )?;
        c.execute(
            "INSERT INTO devices(public_id, device_id, device_pk_hex, device_name, role, added_at, last_seen_at)
             VALUES('acct1y', 'expired_1y_linked', 'pk4', 'Linked 366d', 'linked', ?1, ?2)",
            [now - 366 * 86_400, now - 366 * 86_400],
        )?;
        Ok(())
    }).unwrap();

    db.cleanup_expired(now).unwrap();

    let (rev_master, rev_stale_6m, rev_ok_1y, rev_exp_1y): (i64, i64, i64, i64) = db
        .with_conn(|c| {
            let m: i64 = c.query_row("SELECT revoked FROM devices WHERE device_id = 'master_dev'", [], |r| r.get(0))?;
            let s6: i64 = c.query_row("SELECT revoked FROM devices WHERE device_id = 'stale_linked'", [], |r| r.get(0))?;
            let ok1: i64 = c.query_row("SELECT revoked FROM devices WHERE device_id = 'still_ok_linked'", [], |r| r.get(0))?;
            let e1: i64 = c.query_row("SELECT revoked FROM devices WHERE device_id = 'expired_1y_linked'", [], |r| r.get(0))?;
            Ok((m, s6, ok1, e1))
        })
        .unwrap();

    assert_eq!(rev_master, 0, "Master device must never auto-terminate");
    assert_eq!(rev_stale_6m, 1, "181d inactive linked device must revoke under 6-month TTL");
    assert_eq!(rev_ok_1y, 0, "200d inactive linked device must stay active under 1-year TTL");
    assert_eq!(rev_exp_1y, 1, "366d inactive linked device must revoke under 1-year TTL");
}

#[tokio::test]
async fn test_avatar_realtime_ws_and_ephemeral_media_ack_delete() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    let (a_seed, a_dev_sk, a_dev_id, a_pid, _ap, _ab64) =
        register_identity(&client, &srv.base_url, Some("av_alice"), "tok_ava").await;
    let (_b_seed, b_dev_sk, b_dev_id, b_pid, _bp, _bb64) =
        register_identity(&client, &srv.base_url, Some("av_bob"), "tok_avb").await;

    // Bob connects on WS so he receives real-time profile_avatar_updated
    let (_b_sink, mut b_source) = ws_connect_and_auth(
        &srv.ws_url,
        &b_pid,
        &hex::encode(b_dev_id),
        &b_dev_sk,
        false,
    )
    .await;

    let avatar_spec = "img|dGVzdF9hdmF0YXJfcHJldmlldw==";
    let av_nonce = fetch_challenge(&client, &srv.base_url, &a_pid, "set_avatar").await;
    let master_sk = a_seed.master_signing_key();
    let av_sig = sign_auth(
        &master_sk,
        "set_avatar",
        &a_pid,
        &av_nonce,
        &format!("master:{}", avatar_spec.len()),
    );
    let set_resp = client
        .post(format!("{}/api/v1/account/avatar", srv.base_url))
        .json(&json!({
            "publicId": a_pid,
            "avatarSpec": avatar_spec,
            "nonce": av_nonce,
            "signature": av_sig
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(set_resp.status().as_u16(), 200);

    // Bob gets real-time push over WS
    let ws_ev: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "profile_avatar_updated" {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting profile_avatar_updated");
    assert_eq!(ws_ev["publicId"], a_pid);
    assert_eq!(ws_ev["avatarSpec"], avatar_spec);

    // Search & avatar endpoint also return avatarSpec
    let fetched_av: Value = client
        .get(format!("{}/api/v1/account/{a_pid}/avatar", srv.base_url))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(fetched_av["avatarSpec"], avatar_spec);

    let search_res: Value = client
        .get(format!("{}/api/v1/search", srv.base_url))
        .query(&[("q", "av_alice")])
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(search_res["results"][0]["avatarSpec"], avatar_spec);

    // Ephemeral E2EE media upload -> GET -> ack -> immediate delete
    let cipher_bytes = b"opaque_aes256gcm_media_ciphertext_payload";
    let up_nonce = fetch_challenge(&client, &srv.base_url, &a_pid, "media_upload").await;
    let a_dev_id_hex = hex::encode(a_dev_id);
    let msg = build_auth_message(
        "media_upload",
        &a_pid,
        &up_nonce,
        &format!("{}:1", cipher_bytes.len()),
    );
    let sig = a_dev_sk.sign(msg.as_bytes());
    let up_resp = client
        .post(format!("{}/api/v1/media/upload", srv.base_url))
        .header("X-AnonGram-PublicId", &a_pid)
        .header("X-AnonGram-DeviceId", &a_dev_id_hex)
        .header("X-AnonGram-Nonce", &up_nonce)
        .header("X-AnonGram-Signature", hex::encode(sig.ed25519))
        .header("X-AnonGram-Expected-Acks", "1")
        .body(cipher_bytes.to_vec())
        .send()
        .await
        .unwrap();
    assert_eq!(up_resp.status().as_u16(), 200);
    let up_json: Value = up_resp.json().await.unwrap();
    let blob_id = up_json["blobId"].as_str().unwrap().to_string();

    let dl_resp = client
        .get(format!("{}/api/v1/media/{blob_id}", srv.base_url))
        .send()
        .await
        .unwrap();
    assert_eq!(dl_resp.status().as_u16(), 200);
    assert_eq!(dl_resp.bytes().await.unwrap().as_ref(), cipher_bytes);

    // HTTP Range partial-content streaming check (206 Partial Content)
    let range_resp = client
        .get(format!("{}/api/v1/media/{blob_id}", srv.base_url))
        .header("Range", "bytes=7-19")
        .send()
        .await
        .unwrap();
    assert_eq!(range_resp.status().as_u16(), 206);
    assert_eq!(
        range_resp.headers().get("content-range").unwrap().to_str().unwrap(),
        format!("bytes 7-19/{}", cipher_bytes.len())
    );
    assert_eq!(range_resp.bytes().await.unwrap().as_ref(), &cipher_bytes[7..=19]);

    let ack_resp = client
        .post(format!("{}/api/v1/media/{blob_id}/ack", srv.base_url))
        .json(&json!({ "publicId": b_pid }))
        .send()
        .await
        .unwrap();
    assert_eq!(ack_resp.status().as_u16(), 200);
    let ack_json: Value = ack_resp.json().await.unwrap();
    assert_eq!(ack_json["status"], "deleted");

    let gone_resp = client
        .get(format!("{}/api/v1/media/{blob_id}", srv.base_url))
        .send()
        .await
        .unwrap();
    assert_eq!(gone_resp.status().as_u16(), 404);

    // Profile appearance real-time WS update
    let app_json = r#"{"colorPresetId":"grad_orchid","backgroundEmoji":"🔥","nameColorPresetId":"solid_violet"}"#;
    let app_nonce = fetch_challenge(&client, &srv.base_url, &a_pid, "set_appearance").await;
    let app_sig = sign_auth(
        &master_sk,
        "set_appearance",
        &a_pid,
        &app_nonce,
        &format!("master:{}", app_json.len()),
    );
    let app_resp = client
        .post(format!("{}/api/v1/account/appearance", srv.base_url))
        .json(&json!({
            "publicId": a_pid,
            "profileAppearanceJson": app_json,
            "nonce": app_nonce,
            "signature": app_sig
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(app_resp.status().as_u16(), 200);

    let ws_app: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "profile_appearance_updated" {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting profile_appearance_updated");
    assert_eq!(ws_app["publicId"], a_pid);
    assert_eq!(ws_app["profileAppearanceJson"], app_json);

    // 3. Key proof endpoint must return exact 64-char masterVkHex and proofHashHex
    let kp_resp = client
        .get(format!("{}/api/v1/account/{}/key-proof", srv.base_url, a_pid))
        .send()
        .await
        .unwrap();
    assert_eq!(kp_resp.status().as_u16(), 200);
    let kp_json: Value = kp_resp.json().await.unwrap();
    assert_eq!(kp_json["publicId"], a_pid);
    assert_eq!(kp_json["status"], "active");
    assert_eq!(kp_json["masterVkHex"].as_str().unwrap().len(), 64);
    assert_eq!(kp_json["proofHashHex"].as_str().unwrap().len(), 64);

    // 4. Real WS typing & read_receipt relay from A -> B
    let (mut a_sink, _a_source) = ws_connect_and_auth(
        &srv.ws_url,
        &a_pid,
        &hex::encode(a_dev_id),
        &a_dev_sk,
        false,
    )
    .await;

    a_sink
        .send(WsMsg::Text(
            json!({
                "type": "typing",
                "to": b_pid,
                "isTyping": true,
                "activity": "typing"
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let ws_typing: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "typing" {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting typing event");
    assert_eq!(ws_typing["from"], a_pid);
    assert_eq!(ws_typing["isTyping"], true);

    a_sink
        .send(WsMsg::Text(
            json!({
                "type": "read_receipt",
                "to": b_pid,
                "lastReadId": "msg_999"
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let ws_read: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "read_receipt" {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting read_receipt event");
    assert_eq!(ws_read["from"], a_pid);
    assert_eq!(ws_read["lastReadId"], "msg_999");
}

#[tokio::test]
async fn test_live_presence_profile_privacy_and_master_vk_routing() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    let (a_seed, a_dev_sk, a_dev_id, a_pid, _ap, _ab64) =
        register_identity(&client, &srv.base_url, Some("alice_init"), "tok_live_a").await;
    let (b_seed, b_dev_sk, b_dev_id, b_pid, _bp, _bb64) =
        register_identity(&client, &srv.base_url, Some("bob_init"), "tok_live_b").await;

    let a_master_vk = hex::encode(a_seed.master_signing_key().verifying_key().ed25519);
    let b_master_vk = hex::encode(b_seed.master_signing_key().verifying_key().ed25519);

    // 1. Account registered without explicit displayName seeds displayName from handle without '@'
    let init_meta: Value = client
        .get(format!("{}/api/v1/account/{a_master_vk}/avatar", srv.base_url))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(init_meta["publicId"], a_pid);
    assert_eq!(init_meta["masterVkHex"], a_master_vk);
    assert_eq!(init_meta["displayName"], "alice_init");

    // 2. Connect Alice & Bob over WS
    let (mut a_sink, mut a_source) = ws_connect_and_auth(
        &srv.ws_url,
        &a_pid,
        &hex::encode(a_dev_id),
        &a_dev_sk,
        false,
    )
    .await;
    let (mut b_sink, mut b_source) = ws_connect_and_auth(
        &srv.ws_url,
        &b_pid,
        &hex::encode(b_dev_id),
        &b_dev_sk,
        false,
    )
    .await;

    // 3. Alice sends presence_ping(online=true) -> Bob receives peer_presence with publicId + masterVkHex
    a_sink
        .send(WsMsg::Text(
            json!({
                "type": "presence_ping",
                "online": true,
                "hideLastSeen": false
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let pres_ev: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "peer_presence" && v["publicId"] == a_pid {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting peer_presence");
    assert_eq!(pres_ev["masterVkHex"], a_master_vk);
    assert_eq!(pres_ev["online"], true);

    // 4. Bob queries presence using Alice's masterVkHex -> gets live snapshot
    b_sink
        .send(WsMsg::Text(
            json!({
                "type": "presence_query",
                "peers": [a_master_vk]
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let snap_ev: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "presence_snapshot" {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting presence_snapshot");
    assert_eq!(snap_ev["items"][0]["publicId"], a_pid);
    assert_eq!(snap_ev["items"][0]["online"], true);
    assert_eq!(snap_ev["items"][0]["displayName"], "alice_init");

    // 5. Alice syncs full profile (separate displayName + Unicode handle + bio + birthday)
    a_sink
        .send(WsMsg::Text(
            json!({
                "type": "profile_full_sync",
                "displayName": "Алиса К.",
                "handle": "АкЖол_777",
                "bio": "Живу в Алматы",
                "birthday": "12.05.2001",
                "hideLastSeen": false,
                "hideAvatar": false,
                "hideBio": false,
                "hideBirthday": false
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let prof_ev: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "peer_profile_updated" && v["publicId"] == a_pid {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting peer_profile_updated");
    assert_eq!(prof_ev["displayName"], "Алиса К.");
    assert_eq!(prof_ev["handle"], "@АкЖол_777");
    assert_eq!(prof_ev["bio"], "Живу в Алматы");
    assert_eq!(prof_ev["birthday"], "12.05.2001");

    // 6. Alice hides bio, birthday, avatar, and lastSeen -> Bob immediately receives empty masked fields
    a_sink
        .send(WsMsg::Text(
            json!({
                "type": "privacy_sync",
                "hideLastSeen": true,
                "hideAvatar": true,
                "hideBio": true,
                "hideBirthday": true
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let masked_ev: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "peer_profile_updated" && v["publicId"] == a_pid {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting masked peer_profile_updated");
    assert_eq!(masked_ev["bio"], "");
    assert_eq!(masked_ev["birthday"], "");
    assert_eq!(masked_ev["online"], false);
    assert_eq!(masked_ev["lastSeenSec"], 0);
    assert_eq!(masked_ev["hideLastSeen"], true);

    // 7. Bob sends typing addressed to Alice's masterVkHex -> routed to Alice with Bob's publicId + masterVkHex
    b_sink
        .send(WsMsg::Text(
            json!({
                "type": "typing",
                "to": a_master_vk,
                "isTyping": true,
                "activity": "typing"
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let a_typing: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match a_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "typing" {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting typing routed via masterVkHex");
    assert_eq!(a_typing["from"], b_pid);
    assert_eq!(a_typing["fromMasterVkHex"], b_master_vk);

    // 8. Alice restores LAST_SEEN = EVERYBODY and disconnects -> Bob receives automatic offline peer_presence
    a_sink
        .send(WsMsg::Text(
            json!({
                "type": "privacy_sync",
                "hideLastSeen": false,
                "hideAvatar": false,
                "hideBio": false,
                "hideBirthday": false
            })
            .to_string(),
        ))
        .await
        .unwrap();

    drop(a_sink);
    drop(a_source);

    let off_ev: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_source.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "peer_presence" && v["publicId"] == a_pid && v["online"] == false {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting disconnect peer_presence(online=false)");
    assert_eq!(off_ev["masterVkHex"], a_master_vk);
    assert!(off_ev["lastSeenSec"].as_i64().unwrap_or(0) > 0);
}

#[tokio::test]
async fn test_peer_acl_sync_voice_video_calls_block_and_handle_removal() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    let (_a_seed, a_dev_sk, a_dev_id, a_pid, _ap, _ab64) =
        register_identity(&client, &srv.base_url, Some("acl_alice"), "tok_acl_a").await;
    let (_b_seed, b_dev_sk, b_dev_id, b_pid, _bp, _bb64) =
        register_identity(&client, &srv.base_url, Some("acl_bob"), "tok_acl_b").await;

    let (mut a_sink, _a_src) = ws_connect_and_auth(
        &srv.ws_url,
        &a_pid,
        &hex::encode(a_dev_id),
        &a_dev_sk,
        false,
    )
    .await;
    let (_b_sink, mut b_src) = ws_connect_and_auth(
        &srv.ws_url,
        &b_pid,
        &hex::encode(b_dev_id),
        &b_dev_sk,
        false,
    )
    .await;

    // 1. Alice sends peer_acl_sync restricting video & calls specifically for Bob
    a_sink
        .send(WsMsg::Text(
            json!({
                "type": "peer_acl_sync",
                "targetPublicId": b_pid,
                "allowVoice": true,
                "allowVideo": false,
                "allowCalls": false,
                "allowTyping": true,
                "hideLastSeen": false,
                "hideAvatar": false,
                "hideBio": false,
                "hideBirthday": false,
                "blocked": false
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let acl_ev: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_src.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "peer_acl_updated" && v["publicId"] == a_pid {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting peer_acl_updated");
    assert_eq!(acl_ev["allowVoice"], true);
    assert_eq!(acl_ev["allowVideo"], false);
    assert_eq!(acl_ev["allowCalls"], false);

    // 2. GET /avatar?viewer=b_pid reflects Bob's personalized ACL
    let meta: Value = client
        .get(format!("{}/api/v1/account/{a_pid}/avatar?viewer={b_pid}", srv.base_url))
        .headers(signed_read(&b_dev_sk,b_dev_id,&b_pid,"profile_view",&a_pid))
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(meta["allowVideo"], false);
    assert_eq!(meta["allowCalls"], false);
    assert_eq!(meta["allowVoice"], true);

    // 3. Alice removes her @username via profile_handle_sync(handle="") -> Bob gets empty handle
    a_sink
        .send(WsMsg::Text(
            json!({
                "type": "profile_handle_sync",
                "handle": ""
            })
            .to_string(),
        ))
        .await
        .unwrap();

    let handle_ev: Value = tokio::time::timeout(Duration::from_secs(3), async {
        loop {
            match b_src.next().await.unwrap().unwrap() {
                WsMsg::Text(t) => {
                    let v: Value = serde_json::from_str(&t).unwrap();
                    if v["type"] == "peer_handle_updated" && v["publicId"] == a_pid {
                        return v;
                    }
                }
                _ => continue,
            }
        }
    })
    .await
    .expect("timeout waiting handle removal");
    assert_eq!(handle_ev["handle"], "");
}

#[tokio::test]
async fn test_streaming_media_upload_burst_range_seek_and_multi_ack_lifecycle() {
    let srv = spawn_test_server().await;
    let client = Client::new();

    let (_seed, dev_sk, dev_id, pid, _passport, _tok) =
        register_identity(&client, &srv.base_url, Some("alice_media"), "11".repeat(16).as_str()).await;
    let dev_id_hex = hex::encode(dev_id);

    // 1. Multi-megabyte streaming upload (2.5 MB) with expected_acks = 3
    let payload: Vec<u8> = (0..(2 * 1024 * 1024 + 512 * 1024))
        .map(|i| ((i * 17 + 3) & 0xFF) as u8)
        .collect();
    let up_nonce = fetch_challenge(&client, &srv.base_url, &pid, "media_upload").await;
    let msg = build_auth_message("media_upload", &pid, &up_nonce, &format!("{}:3", payload.len()));
    let sig = dev_sk.sign(msg.as_bytes());
    let up_resp = client
        .post(format!("{}/api/v1/media/upload", srv.base_url))
        .header("X-AnonGram-PublicId", &pid)
        .header("X-AnonGram-DeviceId", &dev_id_hex)
        .header("X-AnonGram-Nonce", &up_nonce)
        .header("X-AnonGram-Signature", hex::encode(sig.ed25519))
        .header("X-AnonGram-Expected-Acks", "3")
        .body(payload.clone())
        .send()
        .await
        .unwrap();
    assert_eq!(up_resp.status().as_u16(), 200);
    let up_json: Value = up_resp.json().await.unwrap();
    let blob_id = up_json["blobId"].as_str().unwrap().to_string();

    // 2. Random tail Range seek (simulating seek from minute 5 to minute 20)
    let tail_start = payload.len() - 65536;
    let tail_end = payload.len() - 1;
    let range_resp = client
        .get(format!("{}/api/v1/media/{blob_id}", srv.base_url))
        .header("Range", format!("bytes={tail_start}-{tail_end}"))
        .send()
        .await
        .unwrap();
    assert_eq!(range_resp.status().as_u16(), 206);
    assert_eq!(
        range_resp.bytes().await.unwrap().as_ref(),
        &payload[tail_start..=tail_end]
    );

    // 3. Full GET matches byte-for-byte
    let full_resp = client
        .get(format!("{}/api/v1/media/{blob_id}", srv.base_url))
        .send()
        .await
        .unwrap();
    assert_eq!(full_resp.status().as_u16(), 200);
    assert_eq!(full_resp.bytes().await.unwrap().as_ref(), payload.as_slice());

    // 4. Ack lifecycle: duplicate actor ack -> "already_acked"; 3 distinct actors -> acked -> acked -> deleted (404)
    let actors = [
        ("actor_1", "acked"),
        ("actor_1", "already_acked"),
        ("actor_2", "acked"),
        ("actor_3", "deleted"),
    ];
    for (actor, expected_status) in actors {
        let ack = client
            .post(format!("{}/api/v1/media/{blob_id}/ack", srv.base_url))
            .json(&json!({ "publicId": actor }))
            .send()
            .await
            .unwrap();
        assert_eq!(ack.status().as_u16(), 200);
        let j: Value = ack.json().await.unwrap();
        assert_eq!(j["status"], expected_status);
    }
    let after = client
        .get(format!("{}/api/v1/media/{blob_id}", srv.base_url))
        .send()
        .await
        .unwrap();
    assert_eq!(after.status().as_u16(), 404);

    // 5. Burst of 12 uploads in a row (album > 10 items) must NOT be 429 rate-limited
    for idx in 0..12 {
        let mini = vec![(idx as u8) ^ 0x5A; 4096];
        let n = fetch_challenge(&client, &srv.base_url, &pid, "media_upload").await;
        let m = build_auth_message("media_upload", &pid, &n, &format!("{}:1", mini.len()));
        let s = dev_sk.sign(m.as_bytes());
        let r = client
            .post(format!("{}/api/v1/media/upload", srv.base_url))
            .header("X-AnonGram-PublicId", &pid)
            .header("X-AnonGram-DeviceId", &dev_id_hex)
            .header("X-AnonGram-Nonce", &n)
            .header("X-AnonGram-Signature", hex::encode(s.ed25519))
            .header("X-AnonGram-Expected-Acks", "1")
            .body(mini)
            .send()
            .await
            .unwrap();
        assert_eq!(r.status().as_u16(), 200, "burst upload #{idx} failed");
    }
}

#[tokio::test]
async fn test_resumable_chunked_media_upload_status_resume_and_finish() {
    let srv = spawn_test_server().await;
    let client = reqwest::Client::new();
    let (_seed, dev_sk, dev_id, pid, _passport, _tok) =
        register_identity(&client, &srv.base_url, Some("alice_resume"), "22".repeat(16).as_str()).await;
    let dev_id_hex = hex::encode(dev_id);

    let payload: Vec<u8> = (0..(900 * 1024)).map(|i| (i % 251) as u8).collect();
    let nonce = fetch_challenge(&client, &srv.base_url, &pid, "media_upload_init").await;
    let auth_msg = build_auth_message(
        "media_upload_init",
        &pid,
        &nonce,
        &format!("{}:1", payload.len()),
    );
    let sig = dev_sk.sign(auth_msg.as_bytes());
    let init_resp = client
        .post(format!("{}/api/v1/media/upload/init", srv.base_url))
        .header("X-AnonGram-PublicId", &pid)
        .header("X-AnonGram-DeviceId", &dev_id_hex)
        .header("X-AnonGram-Nonce", &nonce)
        .header("X-AnonGram-Signature", hex::encode(sig.ed25519))
        .header("X-AnonGram-Total-Size", payload.len().to_string())
        .header("X-AnonGram-Expected-Acks", "1")
        .send()
        .await
        .unwrap();
    assert_eq!(init_resp.status().as_u16(), 200);
    let init_json: Value = init_resp.json().await.unwrap();
    let upload_id = init_json["uploadId"].as_str().unwrap().to_string();
    let upload_token = init_json["uploadToken"].as_str().unwrap().to_string();

    let mid = 400 * 1024;
    let c1 = client
        .put(format!("{}/api/v1/media/upload/{upload_id}/chunk", srv.base_url))
        .header("X-AnonGram-Upload-Token", &upload_token)
        .header("X-AnonGram-Offset", "0")
        .body(payload[..mid].to_vec())
        .send()
        .await
        .unwrap();
    assert_eq!(c1.status().as_u16(), 200);
    let c1_json: Value = c1.json().await.unwrap();
    assert_eq!(c1_json["uploadedBytes"].as_u64().unwrap(), mid as u64);

    // Offset mismatch (> current uploadedBytes) returns 409 Conflict with exact uploadedBytes
    let bad = client
        .put(format!("{}/api/v1/media/upload/{upload_id}/chunk", srv.base_url))
        .header("X-AnonGram-Upload-Token", &upload_token)
        .header("X-AnonGram-Offset", (mid + 128).to_string())
        .body(vec![1u8; 32])
        .send()
        .await
        .unwrap();
    assert_eq!(bad.status().as_u16(), 409);

    // Query status to simulate resume after network drop
    let st = client
        .get(format!("{}/api/v1/media/upload/{upload_id}/status", srv.base_url))
        .header("X-AnonGram-Upload-Token", &upload_token)
        .send()
        .await
        .unwrap();
    assert_eq!(st.status().as_u16(), 200);
    let st_json: Value = st.json().await.unwrap();
    let resume_offset = st_json["uploadedBytes"].as_u64().unwrap() as usize;
    assert_eq!(resume_offset, mid);

    // Upload remaining slice and finalize
    let c2 = client
        .put(format!("{}/api/v1/media/upload/{upload_id}/chunk", srv.base_url))
        .header("X-AnonGram-Upload-Token", &upload_token)
        .header("X-AnonGram-Offset", resume_offset.to_string())
        .body(payload[resume_offset..].to_vec())
        .send()
        .await
        .unwrap();
    assert_eq!(c2.status().as_u16(), 200);

    let fin = client
        .post(format!("{}/api/v1/media/upload/{upload_id}/finish", srv.base_url))
        .header("X-AnonGram-Upload-Token", &upload_token)
        .send()
        .await
        .unwrap();
    assert_eq!(fin.status().as_u16(), 200);
    let fin_json: Value = fin.json().await.unwrap();
    let blob_id = fin_json["blobId"].as_str().unwrap();

    let dl = client
        .get(format!("{}/api/v1/media/{blob_id}", srv.base_url))
        .send()
        .await
        .unwrap();
    assert_eq!(dl.status().as_u16(), 200);
    assert_eq!(dl.bytes().await.unwrap().as_ref(), payload.as_slice());
}

#[tokio::test]
async fn groups_lifecycle_adaptive_threshold_and_ownership_transfer() {
    let temp_dir = TempDir::new().unwrap();
    let transfers_dir = temp_dir.path().join("transfers");
    let db = Db::open_in_memory().unwrap();
    let state = AppState::new(db.clone(), &transfers_dir);
    let router = build_router(state);
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr: SocketAddr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        axum::serve(listener, router).await.unwrap();
    });
    let base_url = format!("http://{addr}");
    let client = Client::new();

    // Register owner, member1, member2 via HTTP, and seed 18 additional active accounts in DB
    let mut accounts = Vec::new();
    for _ in 0..3 {
        let (seed, _dev_sk, _dev_id, pub_id, _p, _p_b64) =
            register_identity(&client, &base_url, None, "0123456789abcdef0123456789abcdef").await;
        let sk = seed.master_signing_key();
        accounts.push((pub_id, Some(sk)));
    }
    for i in 3..21usize {
        let fake_id = format!("{:064x}", i + 1000);
        db.with_conn(|conn| {
            conn.execute(
                "INSERT INTO accounts(public_id, master_ed25519_hex, master_mldsa_b64, passport_version, passport_blob_b64, lite_recovery_verifier, status, created_at, updated_at)
                 VALUES(?1, ?1, 'mldsa', 1, 'blob', 'ver', 'active', 1700000000, 1700000000)",
                rusqlite::params![fake_id],
            )?;
            Ok(())
        })
        .unwrap();
        accounts.push((fake_id, None));
    }

    let owner_id = &accounts[0].0;
    let owner_sk = accounts[0].1.as_ref().unwrap();
    let member1_id = &accounts[1].0;

    // Create group with 20 members -> PAIRWISE mode
    let initial_members: Vec<String> = accounts[1..20].iter().map(|(id, _)| id.clone()).collect();
    let nonce = fetch_challenge(&client, &base_url, owner_id, "group_create").await;
    let sig = sign_auth(owner_sk, "group_create", owner_id, &nonce, "Secret Squad");
    let create_resp = client
        .post(format!("{base_url}/api/v1/groups/create"))
        .json(&json!({
            "publicId": owner_id,
            "nonce": nonce,
            "signature": sig,
            "title": "Secret Squad",
            "memberIds": initial_members
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(create_resp.status().as_u16(), 200);
    let created: Value = create_resp.json().await.unwrap();
    let group_id = created["group"]["groupId"].as_str().unwrap().to_string();
    assert_eq!(created["group"]["memberCount"].as_u64().unwrap(), 20);
    assert_eq!(created["group"]["encryptionMode"].as_str().unwrap(), "PAIRWISE");
    assert_eq!(created["group"]["epoch"].as_i64().unwrap(), 1);
    let invite_code = created["group"]["invites"].as_array().unwrap().iter()
        .find(|item| item["isPrimary"] == true).unwrap()["code"].as_str().unwrap();
    let preview = client.get(format!("{base_url}/api/v1/groups/invite/{invite_code}"))
        .send().await.unwrap();
    assert_eq!(preview.status().as_u16(), 200);
    let preview: Value = preview.json().await.unwrap();
    assert_eq!(preview["groupId"], group_id);
    assert_eq!(preview["title"], "Secret Squad");
    let invalid = client.get(format!("{base_url}/api/v1/groups/invite/not-an-invite"))
        .send().await.unwrap();
    assert_eq!(invalid.status().as_u16(), 404);

    // Add 21st member -> auto-upgrade to SENDER_KEYS, epoch 2
    let member21_id = &accounts[20].0;
    let nonce = fetch_challenge(&client, &base_url, owner_id, "group_member").await;
    let sig = sign_auth(owner_sk, "group_member", owner_id, &nonce, &format!("{group_id}:add"));
    let add_resp = client
        .post(format!("{base_url}/api/v1/groups/member"))
        .json(&json!({
            "publicId": owner_id,
            "nonce": nonce,
            "signature": sig,
            "groupId": group_id,
            "action": "add",
            "targetPublicId": member21_id
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(add_resp.status().as_u16(), 200);
    let added: Value = add_resp.json().await.unwrap();
    assert_eq!(added["group"]["memberCount"].as_u64().unwrap(), 21);
    assert_eq!(added["group"]["encryptionMode"].as_str().unwrap(), "SENDER_KEYS");
    assert_eq!(added["group"]["epoch"].as_i64().unwrap(), 2);

    let nonce = fetch_challenge(&client, &base_url, owner_id, "group_update").await;
    let cannot_switch = client.post(format!("{base_url}/api/v1/groups/update"))
        .json(&json!({
            "publicId": owner_id, "groupId": group_id, "nonce": nonce,
            "signature": sign_auth(owner_sk, "group_update", owner_id, &nonce, &group_id),
            "encryptionMode": "PAIRWISE", "deliveryDevices": "MASTER_ONLY"
        }))
        .send().await.unwrap();
    assert_eq!(cannot_switch.status().as_u16(), 409);
    let rejected: Value = cannot_switch.json().await.unwrap();
    assert_eq!(rejected["error"], "group_pairwise_limit");

    // Remove 21st member -> stays SENDER_KEYS (no downgrade), epoch increments to 3
    let nonce = fetch_challenge(&client, &base_url, owner_id, "group_member").await;
    let sig = sign_auth(owner_sk, "group_member", owner_id, &nonce, &format!("{group_id}:remove"));
    let rem_resp = client
        .post(format!("{base_url}/api/v1/groups/member"))
        .json(&json!({
            "publicId": owner_id,
            "nonce": nonce,
            "signature": sig,
            "groupId": group_id,
            "action": "remove",
            "targetPublicId": member21_id
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(rem_resp.status().as_u16(), 200);
    let removed: Value = rem_resp.json().await.unwrap();
    assert_eq!(removed["group"]["memberCount"].as_u64().unwrap(), 20);
    assert_eq!(removed["group"]["encryptionMode"].as_str().unwrap(), "SENDER_KEYS");
    assert_eq!(removed["group"]["epoch"].as_i64().unwrap(), 3);

    // Transfer ownership to member1 -> owner becomes ADMIN, member1 becomes OWNER
    let nonce = fetch_challenge(&client, &base_url, owner_id, "group_transfer_ownership").await;
    let sig = sign_auth(
        owner_sk,
        "group_transfer_ownership",
        owner_id,
        &nonce,
        &format!("{group_id}:{member1_id}"),
    );
    let tr_resp = client
        .post(format!("{base_url}/api/v1/groups/transfer-ownership"))
        .json(&json!({
            "publicId": owner_id,
            "nonce": nonce,
            "signature": sig,
            "groupId": group_id,
            "newOwnerId": member1_id
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(tr_resp.status().as_u16(), 200);
    let transferred: Value = tr_resp.json().await.unwrap();
    assert_eq!(transferred["group"]["ownerId"].as_str().unwrap(), member1_id);

    // Recent Actions visibility toggle: normal member forbidden initially, then allowed when recentActionsPublic = true
    let member2_id = &accounts[2].0;
    let member2_sk = accounts[2].1.as_ref().unwrap();
    let member1_sk = accounts[1].1.as_ref().unwrap();

    let nonce = fetch_challenge(&client, &base_url, member2_id, "groups_recent_actions").await;
    let sig = sign_auth(member2_sk, "groups_recent_actions", member2_id, &nonce, &group_id);
    let ra_denied = client
        .post(format!("{base_url}/api/v1/groups/recent-actions"))
        .json(&json!({
            "publicId": member2_id,
            "nonce": nonce,
            "signature": sig,
            "groupId": group_id
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(ra_denied.status().as_u16(), 403);

    let nonce = fetch_challenge(&client, &base_url, member1_id, "group_update").await;
    let sig = sign_auth(member1_sk, "group_update", member1_id, &nonce, &group_id);
    let upd_resp = client
        .post(format!("{base_url}/api/v1/groups/update"))
        .json(&json!({
            "publicId": member1_id,
            "nonce": nonce,
            "signature": sig,
            "groupId": group_id,
            "recentActionsPublic": true,
            "protectContent": true
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(upd_resp.status().as_u16(), 200);
    let upd_val: Value = upd_resp.json().await.unwrap();
    assert_eq!(upd_val["group"]["recentActionsPublic"].as_bool().unwrap(), true);
    assert_eq!(upd_val["group"]["protectContent"].as_bool().unwrap(), true);

    let nonce = fetch_challenge(&client, &base_url, member2_id, "groups_recent_actions").await;
    let sig = sign_auth(member2_sk, "groups_recent_actions", member2_id, &nonce, &group_id);
    let ra_ok = client
        .post(format!("{base_url}/api/v1/groups/recent-actions"))
        .json(&json!({
            "publicId": member2_id,
            "nonce": nonce,
            "signature": sig,
            "groupId": group_id
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(ra_ok.status().as_u16(), 200);
    let ra_body: Value = ra_ok.json().await.unwrap();
    assert!(!ra_body["events"].as_array().unwrap().is_empty());

    // Physical delete by OWNER -> removes group completely from DB & /groups/my
    let nonce = fetch_challenge(&client, &base_url, member1_id, "group_delete").await;
    let sig = sign_auth(member1_sk, "group_delete", member1_id, &nonce, &group_id);
    let del_resp = client
        .post(format!("{base_url}/api/v1/groups/delete"))
        .json(&json!({
            "publicId": member1_id,
            "nonce": nonce,
            "signature": sig,
            "groupId": group_id
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(del_resp.status().as_u16(), 200);
    let del_val: Value = del_resp.json().await.unwrap();
    assert_eq!(del_val["status"].as_str().unwrap(), "deleted");

    let nonce = fetch_challenge(&client, &base_url, owner_id, "group_list").await;
    let sig = sign_auth(owner_sk, "group_list", owner_id, &nonce, "");
    let my_resp = client
        .post(format!("{base_url}/api/v1/groups/my"))
        .json(&json!({
            "publicId": owner_id,
            "nonce": nonce,
            "signature": sig
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(my_resp.status().as_u16(), 200);
    let my_val: Value = my_resp.json().await.unwrap();
    assert!(my_val["groups"].as_array().unwrap().is_empty());
}

#[tokio::test]
async fn prekey_auth_and_public_attestation_are_separate() {
    let srv = spawn_test_server().await;
    let client = Client::new();
    let (seed,_,_,id,_,_) = register_identity(&client,&srv.base_url,None,"test").await;
    let sk = seed.master_signing_key();
    let kem = generate_keypair();
    let x = hex::encode(kem.public_key().x25519);
    let ml = BASE64.encode(&kem.public_key().mlkem);
    let expiry = anongram_relay::db::now_unix()+3600;
    let url = format!("{}/api/v1/prekeys",srv.base_url);
    let lookup = format!("{url}/{id}");
    assert_eq!(client.get(&lookup).send().await.unwrap().status(),404);
    let signed = sk.sign(identity::prekey::transcript(&id,&x,&ml,expiry).as_bytes());
    let proof = json!({"ed25519Hex":hex::encode(signed.ed25519),"mldsaBase64":BASE64.encode(signed.mldsa)});
    for valid in [false,true] {
        let nonce = fetch_challenge(&client,&srv.base_url,&id,"update_prekeys").await;
        let auth = sign_auth(&sk,"update_prekeys",&id,&nonce,&format!("{x}:{ml}:{expiry}"));
        let result = client.post(&url).json(&json!({
            "publicId":id, "nonce":nonce, "signature":auth, "x25519Hex":x, "mlkemBase64":ml,
            "expiresAt":expiry, "prekeySignature":if valid {&proof} else {&auth}
        })).send().await.unwrap();
        assert_eq!(result.status().as_u16(),if valid {200} else {401});
    }
    let record:Value=client.get(lookup).send().await.unwrap().json().await.unwrap();
    assert_eq!(record["signature"],proof);
    assert_eq!(record["expiresAt"],expiry);
    assert_eq!(record["masterEd25519Hex"],hex::encode(sk.verifying_key().ed25519));
}

#[tokio::test]
async fn test_more_than_six_websockets_on_shared_ip() {
    let srv = spawn_test_server().await;
    let mut sockets = Vec::new();
    for _ in 0..12 {
        let (socket, _) = connect_async(&srv.ws_url).await.expect("shared IP connection must succeed");
        sockets.push(socket);
    }
    assert_eq!(sockets.len(), 12);
}

#[tokio::test]
async fn test_six_device_delivery_shared_ip_all_online() {
    let srv = spawn_test_server().await;
    let client = Client::new();
    let (_, alice_sk, alice_dev, alice_id, _, _) =
        register_identity(&client, &srv.base_url, Some("six_sender"), "six_a").await;
    let (_, bob_sk, bob_dev, bob_id, _, _) =
        register_identity(&client, &srv.base_url, Some("six_recipient"), "six_b").await;
    let mut devices = vec![(hex::encode(bob_dev), bob_sk)];
    for n in 1..6u8 {
        let sk = HybridSigningKey::generate();
        let id = hex::encode([n; 16]);
        let response = client.post(format!("{}/api/v1/account/recover-lite", srv.base_url))
            .json(&json!({"publicId": bob_id, "liteAuthTokenHex": "six_b", "newDeviceIdHex": id,
                "newDevicePkHex": hex::encode(sk.verifying_key().ed25519)}))
            .send().await.unwrap();
        assert_eq!(response.status().as_u16(), 200, "link device {n}");
        devices.push((id, sk));
    }
    let (mut sender, mut sender_rx) = ws_connect_and_auth(&srv.ws_url, &alice_id, &hex::encode(alice_dev), &alice_sk, true).await;
    let mut active = Vec::new();
    for (index, (id, sk)) in devices.iter().enumerate() {
        active.push(ws_connect_and_auth(&srv.ws_url, &bob_id, id, sk, index == 0).await);
    }
    let wraps: Vec<Value> = devices.iter().map(|(id, _)| json!({"targetDeviceId": id, "wrappedCekB64": BASE64.encode(id.as_bytes())})).collect();
    sender.send(WsMsg::Text(json!({"type":"multi_envelope", "recipientId":bob_id, "wraps":wraps,
        "shieldLevel":"pq_hybrid", "ciphertextB64":BASE64.encode(b"test ciphertext")}).to_string())).await.unwrap();
    let ack = tokio::time::timeout(Duration::from_secs(4), sender_rx.next()).await.unwrap().unwrap().unwrap().into_text().unwrap();
    let ack: Value = serde_json::from_str(&ack).unwrap();
    assert_eq!(ack["deliveredCount"], 6);
    assert_eq!(ack["queuedCount"], 0);
    for (index, (_, rx)) in active.iter_mut().enumerate() {
        let frame = tokio::time::timeout(Duration::from_secs(4), rx.next()).await.unwrap().unwrap().unwrap().into_text().unwrap();
        let frame: Value = serde_json::from_str(&frame).unwrap();
        assert_eq!(frame["targetDeviceId"], devices[index].0);
    }
}

#[tokio::test]
async fn limited_invite_approval_and_group_slow_mode() {
    let srv = spawn_test_server().await;
    let client = Client::new();
    let (owner, owner_device_key, owner_device, owner_id, _, _) =
        register_identity(&client, &srv.base_url, None, "invite_owner").await;
    let owner_key = owner.master_signing_key();
    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_create").await;
    let created = client
        .post(format!("{}/api/v1/groups/create", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "title": "One-use approval",
            "nonce": nonce, "signature": sign_auth(&owner_key, "group_create", &owner_id, &nonce, "One-use approval")
        }))
        .send().await.unwrap().error_for_status().unwrap().json::<Value>().await.unwrap();
    let group_id = created["group"]["groupId"].as_str().unwrap();
    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_invite_create").await;
    let owner_device_id = hex::encode(owner_device);
    let (mut ws, mut ws_rx) = ws_connect_and_auth(
        &srv.ws_url, &owner_id, &owner_device_id, &owner_device_key, true,
    ).await;
    let request_id = "52dbcbf2-d579-4985-bc27-53afff183609";
    let payload = json!({
        "publicId": owner_id, "deviceId": owner_device_id, "groupId": group_id,
        "requiresApproval": true, "maxUses": 1, "nonce": nonce,
        "signature": sign_auth(&owner_key, "group_invite_create", &owner_id, &nonce, group_id)
    });
    ws.send(WsMsg::Text(json!({
        "type": "group_command", "requestId": request_id,
        "path": "/api/v1/groups/invite/create", "body": payload
    }).to_string())).await.unwrap();
    let invite: Value = tokio::time::timeout(Duration::from_secs(4), async {
        loop {
            let frame: Value = serde_json::from_str(
                &ws_rx.next().await.unwrap().unwrap().into_text().unwrap()
            ).unwrap();
            if frame["type"] == "group_command_result" {
                assert_eq!(frame["requestId"], request_id);
                assert_eq!(frame["status"], 200);
                break frame["body"].clone();
            }
        }
    }).await.unwrap();
    let duplicate = client.post(format!("{}/api/v1/groups/invite/create", srv.base_url))
        .json(&payload).send().await.unwrap();
    assert!(!duplicate.status().is_success(), "HTTP fallback must not consume the nonce twice");
    let code = invite["inviteUrl"].as_str().unwrap().rsplit_once("/+").unwrap().1;
    let mut applicants = Vec::new();
    for _ in 0..2 {
        let (seed, _, device, id, _, _) = register_identity(&client, &srv.base_url, None, "invite_applicant").await;
        let key = seed.master_signing_key();
        let nonce = fetch_challenge(&client, &srv.base_url, &id, "group_invite_join").await;
        let response = client
            .post(format!("{}/api/v1/groups/invite/join", srv.base_url))
            .json(&json!({
                "publicId": id, "code": code, "nonce": nonce,
                "signature": sign_auth(&key, "group_invite_join", &id, &nonce, code)
            }))
            .send().await.unwrap().error_for_status().unwrap().json::<Value>().await.unwrap();
        assert_eq!(response["status"], "pending_approval");
        applicants.push((id, key, hex::encode(device)));
    }
    let mut group_epoch = 0;
    for (index, (id, _, _)) in applicants.iter().enumerate() {
        let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "groups_join_decide").await;
        let response = client
            .post(format!("{}/api/v1/groups/join-requests/decide", srv.base_url))
            .json(&json!({
                "publicId": owner_id, "groupId": group_id, "targetPublicId": id,
                "approve": true, "nonce": nonce,
                "signature": sign_auth(&owner_key, "groups_join_decide", &owner_id, &nonce, &format!("{group_id}:{id}"))
            }))
            .send().await.unwrap();
        if index == 0 {
            let result: Value = response.error_for_status().unwrap().json().await.unwrap();
            assert_eq!(result["group"]["memberCount"], 2);
            group_epoch = result["group"]["epoch"].as_i64().unwrap();
            assert!(result["group"]["recentActionsRevision"].as_i64().unwrap()
                > created["group"]["recentActionsRevision"].as_i64().unwrap());
        } else {
            assert_eq!(response.status().as_u16(), 410);
            let result: Value = response.json().await.unwrap();
            assert_eq!(result["error"], "invite_limit_reached");
        }
    }
    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_update").await;
    client.post(format!("{}/api/v1/groups/update", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "groupId": group_id, "slowModeSeconds": 30, "nonce": nonce,
            "signature": sign_auth(&owner_key, "group_update", &owner_id, &nonce, group_id)
        }))
        .send().await.unwrap().error_for_status().unwrap();

    let (member_id, member_key, member_device) = &applicants[0];
    let appearance = json!({
        "chatTheme": "anon_violet_dark",
        "wallpaperId": "photo:d86338ff6a608ebeeb261986ded12c2f7cdaacb83a3d8560c8c4a857bb3bb4f0",
        "wallpaperPhotoSpec": "img|AAAA",
        "wallpaperBlur": true,
        "wallpaperDim": 37,
        "wallpaperMotion": true,
    }).to_string();
    let nonce = fetch_challenge(&client, &srv.base_url, member_id, "group_update").await;
    let denied = client.post(format!("{}/api/v1/groups/update", srv.base_url))
        .json(&json!({
            "publicId": member_id, "groupId": group_id, "nonce": nonce,
            "signature": sign_auth(member_key, "group_update", member_id, &nonce, group_id),
            "appearanceJson": appearance,
        }))
        .send().await.unwrap();
    assert_eq!(denied.status().as_u16(), 403);

    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_update").await;
    client.post(format!("{}/api/v1/groups/update", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "groupId": group_id, "nonce": nonce,
            "signature": sign_auth(&owner_key, "group_update", &owner_id, &nonce, group_id),
            "appearanceJson": appearance,
        }))
        .send().await.unwrap().error_for_status().unwrap();

    tokio::time::timeout(Duration::from_secs(4), async {
        loop {
            let frame: Value = serde_json::from_str(
                &ws_rx.next().await.unwrap().unwrap().into_text().unwrap()
            ).unwrap();
            if frame["type"] == "group_updated" && frame["group"]["appearanceJson"] == appearance {
                assert_eq!(frame["group"]["epoch"], group_epoch);
                break;
            }
        }
    }).await.unwrap();

    let nonce = fetch_challenge(&client, &srv.base_url, member_id, "group_snapshot").await;
    let member_snapshot: Value = client.post(format!("{}/api/v1/groups/snapshot", srv.base_url))
        .json(&json!({
            "publicId": member_id, "groupId": group_id, "nonce": nonce,
            "signature": sign_auth(member_key, "group_snapshot", member_id, &nonce, group_id),
        }))
        .send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
    assert_eq!(member_snapshot["group"]["appearanceJson"], appearance);
    let (outside_id, outside_key, _) = &applicants[1];
    let nonce = fetch_challenge(&client, &srv.base_url, outside_id, "group_snapshot").await;
    let outsider = client.post(format!("{}/api/v1/groups/snapshot", srv.base_url))
        .json(&json!({
            "publicId": outside_id, "groupId": group_id, "nonce": nonce,
            "signature": sign_auth(outside_key, "group_snapshot", outside_id, &nonce, group_id),
        })).send().await.unwrap();
    assert_eq!(outsider.status().as_u16(), 403);

    for (id, level, expected) in [
        ("message-one", "pq_v2_pairwise", 200),
        ("message-one", "pq_v2_pairwise", 200),
        ("key-envelope", "pq_v2_group_control", 200),
        ("message-two", "pq_v2_pairwise", 429),
    ] {
        let nonce = fetch_challenge(&client, &srv.base_url, member_id, "relay_send").await;
        let response = client.post(format!("{}/api/v1/relay/send", srv.base_url))
            .json(&json!({
                "publicId": member_id, "nonce": nonce,
                "signature": sign_auth(member_key, "relay_send", member_id, &nonce, "master"),
                "envelope": {
                    "type": "group_envelope", "groupId": group_id, "epoch": group_epoch,
                    "clientMsgId": id, "shieldLevel": level,
                    "ciphertextB64": BASE64.encode(b"test envelope"),
                    "wraps": [{"recipientId": owner_id, "wrappedCekB64": BASE64.encode(b"test wrap")}]
                }
            })).send().await.unwrap();
        assert_eq!(response.status().as_u16(), expected, "{id}");
        let result: Value = response.json().await.unwrap();
        if expected == 429 {
            assert_eq!(result["error"], "group_slow_mode");
            assert!((1..=30).contains(&result["retryAfterSeconds"].as_i64().unwrap()));
        }
    }

    let nonce = fetch_challenge(&client, &srv.base_url, member_id, "group_update").await;
    let denied = client.post(format!("{}/api/v1/groups/update", srv.base_url))
        .json(&json!({
            "publicId": member_id, "groupId": group_id, "nonce": nonce,
            "signature": sign_auth(member_key, "group_update", member_id, &nonce, group_id),
            "encryptionMode": "SENDER_KEYS", "deliveryDevices": "MASTER_ONLY"
        }))
        .send().await.unwrap();
    assert_eq!(denied.status().as_u16(), 403);
    let linked_device = HybridSigningKey::generate();
    client.post(format!("{}/api/v1/account/recover-lite", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "liteAuthTokenHex": "invite_owner",
            "newDeviceIdHex": hex::encode([0x9bu8; 16]),
            "newDevicePkHex": hex::encode(linked_device.verifying_key().ed25519)
        }))
        .send().await.unwrap().error_for_status().unwrap();
    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_update").await;
    let switched: Value = client.post(format!("{}/api/v1/groups/update", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "groupId": group_id, "nonce": nonce,
            "signature": sign_auth(&owner_key, "group_update", &owner_id, &nonce, group_id),
            "encryptionMode": "SENDER_KEYS", "deliveryDevices": "MASTER_ONLY"
        }))
        .send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
    assert_eq!(switched["group"]["epoch"], group_epoch + 1);
    assert_eq!(switched["group"]["deliveryDevices"], "MASTER_ONLY");
    assert_eq!(switched["group"]["encryptionMode"], "SENDER_KEYS");

    for (policy, count) in [("MASTER_ONLY", 1), ("ALL", 2)] {
        let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_update").await;
        let policy_snapshot: Value = client.post(format!("{}/api/v1/groups/update", srv.base_url))
            .json(&json!({
                "publicId": owner_id, "groupId": group_id, "nonce": nonce,
                "signature": sign_auth(&owner_key, "group_update", &owner_id, &nonce, group_id),
                "encryptionMode": "SENDER_KEYS", "deliveryDevices": policy, "slowModeSeconds": 0
            }))
            .send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
        let epoch = policy_snapshot["group"]["epoch"].as_i64().unwrap();
        let nonce = fetch_challenge(&client, &srv.base_url, member_id, "relay_send").await;
        let routed: Value = client.post(format!("{}/api/v1/relay/send", srv.base_url))
            .json(&json!({
                "publicId": member_id, "deviceIdHex": member_device, "nonce": nonce,
                "signature": sign_auth(member_key, "relay_send", member_id, &nonce, member_device),
                "envelope": {
                    "type": "group_envelope", "groupId": group_id, "epoch": epoch,
                    "clientMsgId": format!("device-policy-{policy}"), "shieldLevel": "pq_v2_sender_key",
                    "ciphertextB64": BASE64.encode(b"test ciphertext")
                }
            }))
            .send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
        assert_eq!(routed["queuedCount"], count, "{policy}");
    }

}


#[tokio::test]
async fn group_audit_access_and_delegated_moderation() {
    let srv = spawn_test_server().await;
    let client = Client::new();
    let (owner, owner_device_key, owner_device, owner_id, _, _) =
        register_identity(&client, &srv.base_url, None, "audit_owner").await;
    let (member, member_device_key, member_device, member_id, _, _) =
        register_identity(&client, &srv.base_url, None, "audit_member").await;
    let owner_key = owner.master_signing_key();
    let member_key = member.master_signing_key();
    let member_device = hex::encode(member_device);
    let (member_id, member_key, member_device) = (&member_id, &member_key, &member_device);
    let title = "Group audit and moderation";
    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_create").await;
    let created: Value = client.post(format!("{}/api/v1/groups/create", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "title": title, "memberIds": [member_id], "nonce": nonce,
            "signature": sign_auth(&owner_key, "group_create", &owner_id, &nonce, title),
        })).send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
    assert_eq!(created["group"]["memberCount"], 2);
    let group_id = created["group"]["groupId"].as_str().unwrap();

    let audit_state = |enabled: bool| json!({
        "protectContent": enabled,
        "recentActionsPublic": enabled,
    });
    for enabled in [true, false] {
        let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_update").await;
        let mut request = audit_state(enabled);
        request["publicId"] = json!(owner_id);
        request["groupId"] = json!(group_id);
        request["nonce"] = json!(nonce);
        request["signature"] = sign_auth(&owner_key, "group_update", &owner_id, &nonce, group_id);
        client.post(format!("{}/api/v1/groups/update", srv.base_url)).json(&request)
            .send().await.unwrap().error_for_status().unwrap();

        let nonce = fetch_challenge(&client, &srv.base_url, member_id, "groups_recent_actions").await;
        let response = client.post(format!("{}/api/v1/groups/recent-actions", srv.base_url))
            .json(&json!({
                "publicId": member_id, "groupId": group_id, "nonce": nonce,
                "signature": sign_auth(member_key, "groups_recent_actions", member_id, &nonce, group_id),
            })).send().await.unwrap();
        if enabled {
            let journal: Value = response.error_for_status().unwrap().json().await.unwrap();
            assert!(journal["events"].as_array().unwrap().iter().any(|e| e["summary"] == "screenshots_blocked"));
        } else {
            assert_eq!(response.status().as_u16(), 403);
        }
    }

    let extra = format!("{group_id}:message-one");
    for grant in [false, true] {
        if grant {
            let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_member").await;
            client.post(format!("{}/api/v1/groups/member", srv.base_url))
                .json(&json!({
                    "publicId": owner_id, "groupId": group_id, "targetPublicId": member_id,
                    "action": "promote", "adminRightsJson": r#"{"moderateMessages":true}"#, "nonce": nonce,
                    "signature": sign_auth(&owner_key, "group_member", &owner_id, &nonce, &format!("{group_id}:promote")),
                })).send().await.unwrap().error_for_status().unwrap();
        }
        let nonce = fetch_challenge(&client, &srv.base_url, member_id, "groups_moderate").await;
        let result = client.post(format!("{}/api/v1/groups/messages/moderate", srv.base_url))
            .json(&json!({
                "publicId": member_id, "deviceId": member_device, "groupId": group_id,
                "messageIds": ["message-one"], "nonce": nonce,
                "signature": sign_auth(member_key, "groups_moderate", member_id, &nonce, &extra),
            })).send().await.unwrap();
        if grant {
            let snapshot: Value = result.error_for_status().unwrap().json().await.unwrap();
            assert_eq!(snapshot["group"]["moderatedMessageIds"], json!(["message-one"]));
        } else {
            assert_eq!(result.status().as_u16(), 403);
        }
    }
    let (_owner_ws, mut owner_rx) = ws_connect_and_auth(
        &srv.ws_url, &owner_id, &hex::encode(owner_device), &owner_device_key, true,
    ).await;
    let (mut admin_ws, mut admin_rx) =
        ws_connect_and_auth(&srv.ws_url, member_id, member_device, &member_device_key, true).await;
    let nonce = fetch_challenge(&client, &srv.base_url, member_id, "groups_moderate").await;
    admin_ws.send(WsMsg::Text(json!({
        "type": "group_command", "requestId": "37a739a5-7492-4cc0-93d7-47c8604d4271",
        "path": "/api/v1/groups/messages/moderate",
        "body": {
            "publicId": member_id, "deviceId": member_device, "groupId": group_id,
            "messageIds": ["message-two"], "nonce": nonce,
            "signature": sign_auth(member_key, "groups_moderate", member_id, &nonce, &format!("{group_id}:message-two")),
        }
    }).to_string())).await.unwrap();
    tokio::time::timeout(Duration::from_secs(4), async {
        loop {
            let frame: Value = serde_json::from_str(
                &admin_rx.next().await.unwrap().unwrap().into_text().unwrap()
            ).unwrap();
            if frame["type"] == "group_command_result" {
                assert_eq!(frame["status"], 200);
                break;
            }
        }
    }).await.unwrap();
    tokio::time::timeout(Duration::from_secs(4), async {
        loop {
            let frame: Value = serde_json::from_str(
                &owner_rx.next().await.unwrap().unwrap().into_text().unwrap()
            ).unwrap();
            if frame["type"] == "group_updated" {
                assert_eq!(frame["group"]["moderatedMessageIds"], json!(["message-two", "message-one"]));
                break;
            }
        }
    }).await.unwrap();
    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_member").await;
    client.post(format!("{}/api/v1/groups/member", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "groupId": group_id, "targetPublicId": member_id,
            "action": "demote", "nonce": nonce,
            "signature": sign_auth(&owner_key, "group_member", &owner_id, &nonce, &format!("{group_id}:demote")),
        })).send().await.unwrap().error_for_status().unwrap();

}

#[tokio::test]
async fn group_greetings_and_chat_event_visibility() {
    let srv = spawn_test_server().await;
    let client = Client::new();
    let (owner, owner_device_key, owner_device, owner_id, _, _) =
        register_identity(&client, &srv.base_url, None, "greeting_owner").await;
    let (editor, _, _, editor_id, _, _) =
        register_identity(&client, &srv.base_url, None, "greeting_editor").await;
    let (newcomer, _, _, newcomer_id, _, _) =
        register_identity(&client, &srv.base_url, None, "greeting_newcomer").await;
    let owner_key = owner.master_signing_key();
    let editor_key = editor.master_signing_key();
    let newcomer_key = newcomer.master_signing_key();
    let title = "Greeting fixture";

    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_create").await;
    let created: Value = client.post(format!("{}/api/v1/groups/create", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "title": title, "memberIds": [editor_id], "nonce": nonce,
            "signature": sign_auth(&owner_key, "group_create", &owner_id, &nonce, title),
        })).send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
    let group_id = created["group"]["groupId"].as_str().unwrap();
    let invite = created["group"]["invites"][0]["code"].as_str().unwrap();

    let device_id = hex::encode(owner_device);
    let (mut owner_ws, mut owner_rx) =
        ws_connect_and_auth(&srv.ws_url, &owner_id, &device_id, &owner_device_key, true).await;
    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "groups_greeting").await;
    owner_ws.send(WsMsg::Text(json!({
        "type": "group_command", "requestId": "80a3f5d6-43c7-49cf-a123-46c18bc4c239",
        "path": "/api/v1/groups/greeting",
        "body": {
            "publicId": owner_id, "deviceId": device_id, "groupId": group_id,
            "text": "Welcome from the owner", "nonce": nonce,
            "signature": sign_auth(&owner_key, "groups_greeting", &owner_id, &nonce, group_id),
        }
    }).to_string())).await.unwrap();
    tokio::time::timeout(Duration::from_secs(4), async {
        loop {
            let raw = owner_rx.next().await.unwrap().unwrap().into_text().unwrap();
            let frame: Value = serde_json::from_str(&raw).unwrap();
            if frame["type"] == "group_command_result" {
                assert_eq!(frame["status"], 200);
                assert_eq!(frame["body"]["group"]["greeting"]["text"], "Welcome from the owner");
                break;
            }
        }
    }).await.unwrap();
    drop(owner_ws);
    drop(owner_rx);

    let greeting_photo = "img|/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDCooor3jpP/9k=";
    for granted in [false, true] {
        if granted {
            let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_member").await;
            client.post(format!("{}/api/v1/groups/member", srv.base_url))
                .json(&json!({
                    "publicId": owner_id, "groupId": group_id, "targetPublicId": editor_id,
                    "action": "promote", "adminRightsJson": r#"{"editGreeting":true}"#, "nonce": nonce,
                    "signature": sign_auth(&owner_key, "group_member", &owner_id, &nonce, &format!("{group_id}:promote")),
                })).send().await.unwrap().error_for_status().unwrap();
        }
        let nonce = fetch_challenge(&client, &srv.base_url, &editor_id, "groups_greeting").await;
        let response = client.post(format!("{}/api/v1/groups/greeting", srv.base_url))
            .json(&json!({
                "publicId": editor_id, "groupId": group_id, "text": "Welcome from the administrator", "photoSpec": greeting_photo, "nonce": nonce,
                "signature": sign_auth(&editor_key, "groups_greeting", &editor_id, &nonce, group_id),
            })).send().await.unwrap();
        assert_eq!(response.status().as_u16(), if granted { 200 } else { 403 });
    }

    let second_id = {
        let mut assigned = 0;
        for _ in 0..2 {
            let nonce = fetch_challenge(&client, &srv.base_url, &editor_id, "groups_greeting").await;
            let response: Value = client.post(format!("{}/api/v1/groups/greeting", srv.base_url))
                .json(&json!({
                    "publicId": editor_id, "groupId": group_id, "text": "Read the group description",
                    "greetingId": 0, "clientId": "80a3f5d643c749cfa12346c18bc4c239", "nonce": nonce,
                    "signature": sign_auth(&editor_key, "groups_greeting", &editor_id, &nonce, group_id),
                })).send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
            let entries = response["group"]["greetings"].as_array().unwrap();
            assert_eq!(entries.len(), 2);
            let id = entries[1]["id"].as_i64().unwrap();
            assert!(assigned == 0 || id == assigned);
            assigned = id;
        }
        assigned
    };

    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_update").await;
    client.post(format!("{}/api/v1/groups/update", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "groupId": group_id, "hiddenChatEvents": ["JOINS"], "nonce": nonce,
            "signature": sign_auth(&owner_key, "group_update", &owner_id, &nonce, group_id),
        })).send().await.unwrap().error_for_status().unwrap();

    let nonce = fetch_challenge(&client, &srv.base_url, &newcomer_id, "group_invite_join").await;
    let joined: Value = client.post(format!("{}/api/v1/groups/invite/join", srv.base_url))
        .json(&json!({
            "publicId": newcomer_id, "code": invite, "nonce": nonce,
            "signature": sign_auth(&newcomer_key, "group_invite_join", &newcomer_id, &nonce, invite),
        })).send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
    assert_eq!(joined["group"]["receivedGreeting"]["text"], "Welcome from the administrator");
    assert_eq!(joined["group"]["receivedGreeting"]["photoSpec"], greeting_photo);
    assert_eq!(joined["group"]["receivedGreetings"][1]["text"], "Read the group description");
    assert!(joined["group"]["greetings"].is_null());
    assert!(joined["group"]["greeting"].is_null());
    assert_eq!(joined["group"]["hiddenChatEvents"], json!(["JOINS"]));
    assert!(joined["group"]["memberActivity"].as_array().unwrap().iter()
        .any(|event| event["type"] == "MEMBER_JOINED_VIA_LINK" && event["actorId"] == newcomer_id));

    let nonce = fetch_challenge(&client, &srv.base_url, &owner_id, "group_member").await;
    let (_, _, _, direct_id, _, _) =
        register_identity(&client, &srv.base_url, None, "greeting_direct").await;
    let added: Value = client.post(format!("{}/api/v1/groups/member", srv.base_url))
        .json(&json!({
            "publicId": owner_id, "groupId": group_id, "targetPublicId": direct_id,
            "action": "add", "nonce": nonce,
            "signature": sign_auth(&owner_key, "group_member", &owner_id, &nonce, &format!("{group_id}:add")),
        })).send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
    assert!(added["group"]["memberActivity"].as_array().unwrap().iter().any(|event| {
        event["type"] == "MEMBER_ADDED" && event["actorId"] == owner_id && event["memberId"] == direct_id
    }));

    let nonce = fetch_challenge(&client, &srv.base_url, &editor_id, "groups_greeting").await;
    client.post(format!("{}/api/v1/groups/greeting", srv.base_url))
        .json(&json!({
            "publicId": editor_id, "groupId": group_id, "text": "", "nonce": nonce,
            "signature": sign_auth(&editor_key, "groups_greeting", &editor_id, &nonce, group_id),
        })).send().await.unwrap().error_for_status().unwrap();
    let nonce = fetch_challenge(&client, &srv.base_url, &editor_id, "groups_greeting").await;
    client.post(format!("{}/api/v1/groups/greeting", srv.base_url))
        .json(&json!({
            "publicId": editor_id, "groupId": group_id, "greetingId": second_id, "nonce": nonce,
            "signature": sign_auth(&editor_key, "groups_greeting", &editor_id, &nonce, group_id),
        })).send().await.unwrap().error_for_status().unwrap();
    let nonce = fetch_challenge(&client, &srv.base_url, &newcomer_id, "group_snapshot").await;
    let snapshot: Value = client.post(format!("{}/api/v1/groups/snapshot", srv.base_url))
        .json(&json!({
            "publicId": newcomer_id, "groupId": group_id, "nonce": nonce,
            "signature": sign_auth(&newcomer_key, "group_snapshot", &newcomer_id, &nonce, group_id),
        })).send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
    assert_eq!(snapshot["group"]["greetingEnabled"], false);
    assert_eq!(snapshot["group"]["receivedGreeting"]["text"], "Welcome from the administrator");
    assert_eq!(snapshot["group"]["receivedGreeting"]["photoSpec"], greeting_photo);
    assert_eq!(snapshot["group"]["receivedGreetings"].as_array().unwrap().len(), 2);
}

#[tokio::test]
async fn banned_group_remains_read_only_and_unban_restores_member_role() {
    let srv = spawn_test_server().await;
    let client = Client::new();
    let (owner, _, _, owner_id, _, _) =
        register_identity(&client, &srv.base_url, None, "ban_owner").await;
    let (target, _, _, target_id, _, _) =
        register_identity(&client, &srv.base_url, None, "ban_target").await;
    let (other, _, _, other_id, _, _) =
        register_identity(&client, &srv.base_url, None, "ban_other").await;
    let owner_key = owner.master_signing_key();
    let target_key = target.master_signing_key();
    let other_key = other.master_signing_key();

    async fn command(
        client: &Client, base: &str, key: &HybridSigningKey, actor: &str,
        route: &str, action: &str, extra: &str, mut body: Value,
    ) -> reqwest::Response {
        let nonce = fetch_challenge(client, base, actor, action).await;
        body["publicId"] = json!(actor);
        body["signature"] = json!(sign_auth(key, action, actor, &nonce, extra));
        body["nonce"] = json!(nonce);
        client.post(format!("{base}/api/v1/groups/{route}")).json(&body).send().await.unwrap()
    }

    let title = "Moderation fixture";
    let created: Value = command(
        &client, &srv.base_url, &owner_key, &owner_id, "create", "group_create", title,
        json!({"title": title, "description": "Private details", "memberIds": [target_id, other_id]}),
    ).await.error_for_status().unwrap().json().await.unwrap();
    let gid = created["group"]["groupId"].as_str().unwrap();
    let invite = created["group"]["invites"][0]["code"].as_str().unwrap();
    let old_avatar = "emoji|🌙|-16777216|-16777216";
    let new_avatar = "emoji|⭐|-16777216|-16777216";
    command(&client, &srv.base_url, &owner_key, &owner_id, "update", "group_update", gid,
        json!({"groupId": gid, "avatarSpec": old_avatar}),
    ).await.error_for_status().unwrap();

    command(&client, &srv.base_url, &owner_key, &owner_id, "member", "group_member",
        &format!("{gid}:promote"),
        json!({"groupId": gid, "action": "promote", "targetPublicId": target_id,
               "adminRightsJson": "{\"appointGroupAdmins\":true}"}),
    ).await.error_for_status().unwrap();

    let result: Value = command(&client, &srv.base_url, &owner_key, &owner_id, "member", "group_member",
        &format!("{gid}:ban"), json!({"groupId": gid, "action": "ban", "targetPublicId": target_id}),
    ).await.error_for_status().unwrap().json().await.unwrap();
    assert_eq!(result["group"]["bannedMembers"][0]["publicId"], target_id);
    let banned_epoch = result["group"]["epoch"].as_i64().unwrap();
    command(&client, &srv.base_url, &owner_key, &owner_id, "update", "group_update", gid,
        json!({"groupId": gid, "avatarSpec": new_avatar}),
    ).await.error_for_status().unwrap();

    let banned: Value = command(&client, &srv.base_url, &target_key, &target_id,
        "my", "group_list", "", json!({}),
    ).await.error_for_status().unwrap().json().await.unwrap();
    let readonly = &banned["groups"][0];
    assert_eq!(readonly["groupId"], gid);
    assert_eq!(readonly["viewerBanned"], true);
    assert_eq!(readonly["avatarSpec"], old_avatar);
    assert!(readonly.get("members").is_none());
    assert!(readonly.get("description").is_none());
    assert!(readonly.get("invites").is_none());

    let response = command(&client, &srv.base_url, &target_key, &target_id,
        "invite/join", "group_invite_join", invite, json!({"code": invite}),
    ).await;
    assert_eq!(response.status(), reqwest::StatusCode::FORBIDDEN);

    let unauthorized = command(&client, &srv.base_url, &other_key, &other_id, "member", "group_member",
        &format!("{gid}:unban"), json!({"groupId": gid, "action": "unban", "targetPublicId": target_id}),
    ).await;
    assert_eq!(unauthorized.status(), reqwest::StatusCode::FORBIDDEN);

    let unbanned: Value = command(&client, &srv.base_url, &owner_key, &owner_id, "member", "group_member",
        &format!("{gid}:unban"), json!({"groupId": gid, "action": "unban", "targetPublicId": target_id}),
    ).await.error_for_status().unwrap().json().await.unwrap();
    let restored = unbanned["group"]["members"].as_array().unwrap().iter()
        .find(|m| m["publicId"] == target_id).unwrap();
    assert_eq!(restored["role"], "MEMBER");
    assert_eq!(restored["adminRightsJson"], "{}");
    assert_eq!(unbanned["group"]["bannedMembers"], json!([]));
    assert_eq!(unbanned["group"]["avatarSpec"], new_avatar);
    assert!(unbanned["group"]["epoch"].as_i64().unwrap() > banned_epoch);

    command(&client, &srv.base_url, &owner_key, &owner_id, "update", "group_update",
        gid, json!({"groupId": gid, "hideMembers": true}),
    ).await.error_for_status().unwrap();
    let member_view: Value = command(&client, &srv.base_url, &target_key, &target_id,
        "snapshot", "group_snapshot", gid, json!({"groupId": gid}),
    ).await.error_for_status().unwrap().json().await.unwrap();
    let visible_other = member_view["group"]["members"].as_array().unwrap().iter()
        .find(|m| m["publicId"] == other_id).unwrap();
    assert_eq!(visible_other["hiddenFromRoster"], true);
    assert!(visible_other.get("displayName").is_none());
    assert!(visible_other.get("avatarSpec").is_none());
    assert!(member_view["group"].get("bannedMembers").is_none());

    command(&client, &srv.base_url, &owner_key, &owner_id, "transfer-ownership",
        "group_transfer_ownership", &format!("{gid}:{target_id}"),
        json!({"groupId": gid, "newOwnerId": target_id}),
    ).await.error_for_status().unwrap();
    command(&client, &srv.base_url, &target_key, &target_id, "update", "group_update", gid,
        json!({"groupId": gid, "joinApprovalRequired": true, "applyToExistingLinks": true,
               "recentActionsPublic": true, "hiddenChatEvents": ["JOINS"]}),
    ).await.error_for_status().unwrap();

    let (applicant, _, _, applicant_id, _, _) =
        register_identity(&client, &srv.base_url, None, "audit_pending_joiner").await;
    let applicant_key = applicant.master_signing_key();
    for _ in 0..2 {
        let pending: Value = command(&client, &srv.base_url, &applicant_key, &applicant_id,
            "invite/join", "group_invite_join", invite, json!({"code": invite}),
        ).await.error_for_status().unwrap().json().await.unwrap();
        assert_eq!(pending["status"], "pending_approval");
    }

    let activity: Value = command(&client, &srv.base_url, &target_key, &target_id,
        "recent-actions", "groups_recent_actions", gid, json!({"groupId": gid}),
    ).await.error_for_status().unwrap().json().await.unwrap();
    let log = activity["events"].as_array().unwrap();
    assert_eq!(log.iter().filter(|e| e["eventType"] == "JOIN_REQUEST_CREATED").count(), 1);
    assert!(log.iter().any(|e| e["eventType"] == "OWNERSHIP_TRANSFERRED"
        && e["actorId"] == owner_id && e["summary"] == target_id));
    assert!(log.iter().any(|e| e["summary"] == "chat_events_updated"
        && e["changes"] == json!([{"field": "chatEvents.JOINS", "enabled": false}])));

    command(&client, &srv.base_url, &target_key, &target_id, "join-requests/decide",
        "groups_join_decide", &format!("{gid}:{applicant_id}"),
        json!({"groupId": gid, "targetPublicId": applicant_id, "approve": true}),
    ).await.error_for_status().unwrap();
    let public: Value = command(&client, &srv.base_url, &other_key, &other_id,
        "recent-actions", "groups_recent_actions", gid, json!({"groupId": gid}),
    ).await.error_for_status().unwrap().json().await.unwrap();
    assert!(!public["events"].as_array().unwrap().iter().any(|e| {
        matches!(e["eventType"].as_str(), Some("JOIN_REQUEST_CREATED" | "JOIN_REQUEST_APPROVED"))
    }));
    let activity: Value = command(&client, &srv.base_url, &target_key, &target_id,
        "recent-actions", "groups_recent_actions", gid, json!({"groupId": gid}),
    ).await.error_for_status().unwrap().json().await.unwrap();
    assert!(activity["events"].as_array().unwrap().iter().any(|e| e["eventType"] == "JOIN_REQUEST_APPROVED"
        && e["actorId"] == target_id && e["summary"] == applicant_id));
}

#[tokio::test]
async fn trusted_invite_admits_new_accounts_and_preserves_the_owner_entry_policy() {
    use crypto::sign::sign_ed25519_raw;
    use sha2::{Digest, Sha256};

    async fn register_master(client: &Client, base: &str) -> (MasterSeed, String, String, Passport) {
        let (_, seed) = MasterSeed::generate(24).unwrap();
        let key = seed.master_signing_key();
        let device = [0x31; 16];
        let (passport, encoded) = make_signed_passport(&seed, 1, vec![DeviceEntry {
            device_id: device,
            key: key.verifying_key().clone(),
            added_at: 1_700_000_001,
            revoked: false,
        }]);
        let account = passport.public_id();
        let nonce = fetch_challenge(client, base, &account, "register").await;
        let device = hex::encode(device);
        client.post(format!("{base}/api/v1/account/register"))
            .json(&json!({
                "publicId": account, "deviceIdHex": device, "deviceName": "Master",
                "passportBlobBase64": encoded, "nonce": nonce,
                "signature": sign_auth(&key, "register", &account, &nonce, "|1")
            }))
            .send().await.unwrap().error_for_status().unwrap();
        (seed, account, device, passport)
    }

    async fn command(
        client: &Client, base: &str, key: &HybridSigningKey, account: &str, device: &str,
        route: &str, action: &str, extra: &str, mut body: Value,
    ) -> Value {
        let nonce = fetch_challenge(client, base, account, action).await;
        body["publicId"] = json!(account);
        body["deviceId"] = json!(device);
        body["signature"] = sign_auth(key, action, account, &nonce, extra);
        body["nonce"] = json!(nonce);
        let response = client.post(format!("{base}/api/v1/groups/{route}")).json(&body)
            .send().await.unwrap();
        let status = response.status();
        let output: Value = response.json().await.unwrap();
        assert!(status.is_success(), "{route}: {status} {output}");
        output
    }

    let server = spawn_test_server().await;
    let client = Client::new();
    let base = &server.base_url;
    let (owner, owner_id, owner_device, _) = register_master(&client, base).await;
    let owner_key = owner.master_signing_key();
    let (newcomer, newcomer_id, newcomer_device, passport) = register_master(&client, base).await;
    let newcomer_key = newcomer.master_signing_key();

    for protected in [false, true] {
        let title = if protected { "Protected group" } else { "Ordinary group" };
        let created = command(&client, base, &owner_key, &owner_id, &owner_device,
            "create", "group_create", title, json!({"title": title})).await;
        let gid = created["group"]["groupId"].as_str().unwrap();
        let code = created["group"]["invites"][0]["code"].as_str().unwrap();
        let mut body = json!({
            "groupId": gid, "ownerId": owner_id, "epoch": 2,
            "previousDigest": "", "encryptionMode": "PAIRWISE", "deliveryDevices": "ALL",
            "members": [{
                "publicId": owner_id, "role": "OWNER", "grants": 0, "passportVersion": 1,
                "devices": [{"deviceId": owner_device, "key": hex::encode(owner_key.verifying_key().ed25519), "master": true}]
            }]
        });
        if protected { body["codeEpoch"] = json!(2); }
        let raw_body = serde_json::to_vec(&body).unwrap();
        let ct = BASE64.encode(&raw_body);
        let signature = owner_key.sign(format!("ANONGRAM_GROUP_ROSTER_V1|{gid}|{owner_id}|2|{ct}").as_bytes());
        command(&client, base, &owner_key, &owner_id, &owner_device, "roster/confirm",
            "group_roster_confirm", gid, json!({"groupId": gid, "proof": {
                "epoch": 2, "ct": ct, "ed": hex::encode(owner_key.verifying_key().ed25519),
                "ml": BASE64.encode(&owner_key.verifying_key().mldsa),
                "sigEd": hex::encode(signature.ed25519), "sigMl": BASE64.encode(&signature.mldsa)
            }})).await;

        let legacy = command(&client, base, &newcomer_key, &newcomer_id, &newcomer_device,
            "invite/join", "group_invite_join", code, json!({"code": code})).await;
        assert_eq!(legacy["status"], "pending_approval");

        let preview: Value = client.get(format!("{base}/api/v1/groups/invite/{code}"))
            .send().await.unwrap().error_for_status().unwrap().json().await.unwrap();
        let digest = hex::encode(Sha256::digest(&raw_body));
        assert_eq!(preview["rosterDigest"], digest);
        assert_eq!(preview["requiresApprovalWithProof"], false);

        let bearer_seed = [0x42; 32];
        let bearer = HybridSigningKey::from_seeds(&bearer_seed, &[0x43; 32]);
        let bearer_key = hex::encode(bearer.verifying_key().ed25519);
        let grant = format!("ANONGRAM_GROUP_INVITE_V1|{gid}|{code}|{owner_id}|{owner_device}|{owner_id}|2|{digest}|{bearer_key}");
        let passport_digest = hex::encode(Sha256::digest(passport.to_bytes()));
        let claim = format!("ANONGRAM_GROUP_INVITE_JOIN_V1|{gid}|{code}|{digest}|{newcomer_id}|{passport_digest}");
        let joined = command(&client, base, &newcomer_key, &newcomer_id, &newcomer_device,
            "invite/join", "group_invite_join", code, json!({"code": code, "inviteClaim": {
                "previousDigest": digest,
                "signature": hex::encode(sign_ed25519_raw(&bearer_seed, claim.as_bytes())),
                "grant": {
                    "code": code, "issuerId": owner_id, "ownerId": owner_id, "deviceId": owner_device,
                    "anchorEpoch": 2, "anchorDigest": digest, "bearerKey": bearer_key,
                    "signature": hex::encode(sign_ed25519_raw(&owner.derive("identity/ed25519"), grant.as_bytes()))
                }
            }})).await;
        assert_eq!(joined["status"], "joined");
        assert_eq!(joined["group"]["epoch"], 3);
        let checkpoint = &joined["group"]["rosterCheckpoint"];
        assert!(!checkpoint["inviteTransition"].is_null());
        let body: Value = serde_json::from_slice(&BASE64.decode(checkpoint["body"].as_str().unwrap()).unwrap()).unwrap();
        assert_eq!(body.get("codeEpoch").and_then(Value::as_i64), protected.then_some(2));
        assert!(body["members"].as_array().unwrap().iter().any(|member| member["publicId"] == newcomer_id));
    }
}

#[tokio::test]
async fn test_fcm_registration_binds_token_and_device_to_challenge() {
    let server = spawn_test_server().await;
    let client = Client::new();
    let (seed, _, device, account, _, _) =
        register_identity(&client, &server.base_url, None, "fcm_fixture").await;
    let signing_key = seed.master_signing_key();
    let device = hex::encode(device);
    let endpoint = format!("{}/api/v1/push/fcm", server.base_url);
    let action = "device_fcm_update";
    let nonce = fetch_challenge(&client, &server.base_url, &account, action).await;
    let signature = sign_auth(&signing_key, action, &account, &nonce, &format!("{device}:fixture:token"));
    let registration = json!({
        "publicId": account, "deviceId": device, "nonce": nonce,
        "signature": signature, "token": "fixture:token"
    });
    let accepted = client.post(&endpoint).json(&registration).send().await.unwrap();
    assert_eq!(accepted.status().as_u16(), 200);

    let replay = client.post(&endpoint).json(&registration).send().await.unwrap();
    assert!(replay.status().is_client_error());

    let nonce = fetch_challenge(&client, &server.base_url, &account, action).await;
    let signature = sign_auth(&signing_key, action, &account, &nonce, &format!("{device}:fixture:token"));
    let modified = client.post(&endpoint).json(&json!({
        "publicId": account, "deviceId": device, "nonce": nonce,
        "signature": signature, "token": "fixture:other"
    })).send().await.unwrap();
    assert!(modified.status().is_client_error());

    let nonce = fetch_challenge(&client, &server.base_url, &account, action).await;
    let signature = sign_auth(&signing_key, action, &account, &nonce, &format!("{device}:"));
    let removed = client.post(endpoint).json(&json!({
        "publicId": account, "deviceId": device, "nonce": nonce,
        "signature": signature, "token": null
    })).send().await.unwrap();
    assert_eq!(removed.status().as_u16(), 200);
}

#[tokio::test]
async fn test_locked_preview_requires_enrolled_signed_device_and_preserves_offline_message() {
    let server = spawn_test_server().await;
    let client = Client::new();
    let (seed, _, device, account, _, _) =
        register_identity(&client, &server.base_url, None, "preview_fixture").await;
    let signing_key = seed.master_signing_key();
    let device = hex::encode(device);
    let now = anongram_relay::db::now_unix();
    server.db.with_conn(|conn| {
        conn.execute("INSERT INTO device_fcm_tokens(public_id, device_id, token, preview_key)
                      VALUES(?1, ?2, 'preview:token', 'opaque-certificate')", rusqlite::params![account, device])?;
        conn.execute("INSERT INTO offline_envelopes(recipient_id, target_device_id, sender_id, sender_device_id,
                       shield_level, wrapped_cek_b64, ciphertext_b64, created_at, expires_at, client_msg_id, push_preview)
                      VALUES(?1, ?2, 'sender', 'device', 'dr_v1', 'wrap', 'cipher', ?3, ?4, 'id', 'opaque-preview')",
            rusqlite::params![account, device, now, now + 60])?;
        Ok(())
    }).unwrap();

    let action = "device_preview_pull";
    let nonce = fetch_challenge(&client, &server.base_url, &account, action).await;
    let signature = sign_auth(&signing_key, action, &account, &nonce, &device);
    let response = client.post(format!("{}/api/v1/push/previews", server.base_url)).json(&json!({
        "publicId": account, "deviceId": device, "nonce": nonce, "signature": signature
    })).send().await.unwrap();
    assert_eq!(response.status().as_u16(), 200);
    assert_eq!(response.json::<Value>().await.unwrap()["previews"], json!([
        {"sender":"sender", "messageId":"id", "payload":"opaque-preview"}
    ]));
    server.db.with_conn(|conn| {
        let queued: i64 = conn.query_row("SELECT COUNT(*) FROM offline_envelopes", [], |row| row.get(0))?;
        assert_eq!(queued, 1);
        conn.execute("UPDATE devices SET revoked = 1 WHERE public_id = ?1 AND device_id = ?2",
            rusqlite::params![account, device])?;
        Ok(())
    }).unwrap();

    let nonce = fetch_challenge(&client, &server.base_url, &account, action).await;
    let signature = sign_auth(&signing_key, action, &account, &nonce, &device);
    let response = client.post(format!("{}/api/v1/push/previews", server.base_url)).json(&json!({
        "publicId": account, "deviceId": device, "nonce": nonce, "signature": signature
    })).send().await.unwrap();
    assert_eq!(response.json::<Value>().await.unwrap()["previews"], json!([]));
}

#[tokio::test]
async fn notification_test_uses_only_the_requested_devices_websocket() {
    let server = spawn_test_server().await;
    let client = Client::new();
    let (seed, device_key, device_id, account, _, _) =
        register_identity(&client, &server.base_url, None, "foreground_test").await;
    let device = hex::encode(device_id);
    let signing_key = seed.master_signing_key();
    let action = "device_fcm_test";
    let sign_and_post = |extra: String| {
        let client = &client;
        let server = &server;
        let account = &account;
        let device = &device;
        let signing_key = &signing_key;
        async move {
            let nonce = fetch_challenge(client, &server.base_url, account, action).await;
            let signature = sign_auth(signing_key, action, account, &nonce, &extra);
            client.post(format!("{}/api/v1/push/test", server.base_url)).json(&json!({
                "publicId": account, "deviceId": device, "nonce": nonce,
                "signature": signature, "channel": "foreground"
            })).send().await.unwrap()
        }
    };

    let wrong_channel_signature = sign_and_post(device.clone()).await;
    assert!(wrong_channel_signature.status().is_client_error());

    let extra = format!("{device}:foreground");
    let disconnected = sign_and_post(extra.clone()).await;
    assert_eq!(disconnected.status().as_u16(), 200);
    assert_eq!(disconnected.json::<Value>().await.unwrap()["accepted"], false);

    let (_sink, mut socket) = ws_connect_and_auth(&server.ws_url, &account, &device, &device_key, true).await;
    let connected = sign_and_post(extra).await;
    assert_eq!(connected.status().as_u16(), 200);
    assert_eq!(connected.json::<Value>().await.unwrap()["accepted"], true);
    let signal = tokio::time::timeout(Duration::from_secs(2), async {
        while let Some(Ok(frame)) = socket.next().await {
            if let WsMsg::Text(body) = frame {
                let message: Value = serde_json::from_str(&body).unwrap();
                if message["type"] == "dev_foreground_notification" {
                    return Some(message);
                }
            }
        }
        None
    }).await.unwrap();
    assert_eq!(signal, Some(json!({"type": "dev_foreground_notification"})));
}
