//! WASM bridge of the same Rust core Android loads through JNI (`NativeCryptoBridge`).

use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use wasm_bindgen::prelude::*;
use zeroize::Zeroizing;

use crypto::kem::{self, HybridPublicKey, HybridSecretKey};
use crypto::sign::{sign_ed25519_raw, HybridVerifyingKey};
use identity::multi_device::DeviceTransferCrypto;
use identity::passport::{public_id_of, DeviceEntry, Passport, PassportBody};
use identity::seed::{MasterSeed, SeedLanguage};

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DerivedIdentityJson {
    public_id: String,
    ed25519_vk_hex: String,
    mldsa_vk_base64: String,
    pq_master_vk_hex: String,
    master_device_id_hex: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct DeviceJsonEntry {
    device_id_hex: String,
    ed25519_vk_hex: String,
    #[serde(default)]
    mldsa_vk_base64: String,
    #[serde(default)]
    added_at: u64,
    #[serde(default)]
    revoked: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ChallengeSignatureJson {
    ed25519_hex: String,
    mldsa_base64: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LinkKemKeypairJson {
    public_key_base64: String,
    secret_key_base64: String,
    fingerprint_hex: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DeviceKeypairJson {
    device_id_hex: String,
    device_pk_hex: String,
    device_seed_hex: String,
}

fn js_err(msg: &str) -> JsError {
    JsError::new(msg)
}

fn now_unix_secs() -> u64 {
    #[cfg(target_arch = "wasm32")]
    {
        (js_sys::Date::now() / 1000.0) as u64
    }
    #[cfg(not(target_arch = "wasm32"))]
    {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0)
    }
}

fn decode_hex_array<const N: usize>(hex_str: &str) -> Result<[u8; N], JsError> {
    let bytes = hex::decode(hex_str.trim()).map_err(|_| js_err("invalid_hex"))?;
    bytes.try_into().map_err(|_| js_err("invalid_hex_len"))
}

#[wasm_bindgen]
pub fn version() -> String {
    "0.1.0-modular-core".into()
}

#[wasm_bindgen]
pub fn generate_seed_24() -> Result<String, JsError> {
    let (phrase, _seed) = MasterSeed::generate_24(SeedLanguage::English).map_err(|_| js_err("seed_generate_failed"))?;
    Ok(phrase.to_string())
}

#[wasm_bindgen]
pub fn validate_seed_24(phrase: &str) -> bool {
    MasterSeed::validate_phrase_24(phrase).is_ok()
}

#[wasm_bindgen]
pub fn derive_identity_24_json(phrase: &str, passphrase: &str) -> Result<String, JsError> {
    let (seed, _) = MasterSeed::from_phrase_24(phrase, passphrase).map_err(|_| js_err("invalid_seed"))?;
    let master_sk = seed.master_signing_key();
    let vk = master_sk.verifying_key();
    let payload = DerivedIdentityJson {
        public_id: public_id_of(vk),
        ed25519_vk_hex: hex::encode(vk.ed25519),
        mldsa_vk_base64: B64.encode(&vk.mldsa),
        pq_master_vk_hex: hex::encode(Sha256::digest(&vk.mldsa)),
        master_device_id_hex: hex::encode(seed.master_device_id()),
    };
    serde_json::to_string(&payload).map_err(|_| js_err("identity_json_failed"))
}

#[wasm_bindgen]
pub fn derive_master_ed25519_seed_hex(phrase: &str, passphrase: &str) -> Result<String, JsError> {
    let (seed, _) = MasterSeed::from_phrase_24(phrase, passphrase).map_err(|_| js_err("invalid_seed"))?;
    Ok(hex::encode(*seed.derive("identity/ed25519")))
}

#[wasm_bindgen]
pub fn sign_challenge_json(phrase: &str, passphrase: &str, message: &[u8]) -> Result<String, JsError> {
    if !message.starts_with(b"ANONGRAM_AUTH_V1|")
        && !message.starts_with(b"ANONGRAM_PREKEY_V1|")
        && !message.starts_with(b"ANONGRAM_GROUP_V1|")
    {
        return Err(js_err("unsupported_sign_domain"));
    }
    let (seed, _) = MasterSeed::from_phrase_24(phrase, passphrase).map_err(|_| js_err("invalid_seed"))?;
    let sig = seed.master_signing_key().sign(message);
    let payload = ChallengeSignatureJson {
        ed25519_hex: hex::encode(sig.ed25519),
        mldsa_base64: B64.encode(&sig.mldsa),
    };
    serde_json::to_string(&payload).map_err(|_| js_err("sign_json_failed"))
}

#[wasm_bindgen]
pub fn sign_with_device_seed_hex(device_seed_hex: &str, message: &[u8]) -> Result<String, JsError> {
    if !message.starts_with(b"ANONGRAM_AUTH_V1|") {
        return Err(js_err("unsupported_sign_domain"));
    }
    sign_ed25519_hex(device_seed_hex, message)
}

#[wasm_bindgen]
pub fn sign_ed25519_hex(device_seed_hex: &str, message: &[u8]) -> Result<String, JsError> {
    let raw = Zeroizing::new(hex::decode(device_seed_hex.trim()).map_err(|_| js_err("invalid_device_seed"))?);
    if raw.len() != 32 {
        return Err(js_err("invalid_device_seed_len"));
    }
    let mut seed = Zeroizing::new([0u8; 32]);
    seed.copy_from_slice(&raw);
    Ok(hex::encode(sign_ed25519_raw(&seed, message)))
}

#[wasm_bindgen]
pub fn verify_ed25519_hex(public_key_hex: &str, message: &[u8], signature_hex: &str) -> bool {
    let Ok(pk) = decode_hex_array::<32>(public_key_hex) else {
        return false;
    };
    let Ok(sig) = decode_hex_array::<64>(signature_hex) else {
        return false;
    };
    crypto::sign::verify_ed25519_raw(&pk, message, &sig).is_ok()
}

#[wasm_bindgen]
pub fn build_signed_passport(
    phrase: &str,
    passphrase: &str,
    version: u64,
    devices_json: &str,
    profile_plain: &[u8],
) -> Result<Vec<u8>, JsError> {
    let (seed, _) = MasterSeed::from_phrase_24(phrase, passphrase).map_err(|_| js_err("invalid_seed"))?;
    let master_sk = seed.master_signing_key();
    let master_vk = master_sk.verifying_key().clone();
    let now = now_unix_secs();

    let parsed_entries: Vec<DeviceJsonEntry> = if devices_json.trim().is_empty() {
        Vec::new()
    } else {
        serde_json::from_str(devices_json).map_err(|_| js_err("invalid_devices_json"))?
    };

    let mut devices = Vec::with_capacity(parsed_entries.len().max(1));
    if parsed_entries.is_empty() {
        devices.push(DeviceEntry {
            device_id: seed.master_device_id(),
            key: master_vk.clone(),
            added_at: now,
            revoked: false,
        });
    } else {
        for entry in parsed_entries {
            let device_id = decode_hex_array::<16>(&entry.device_id_hex)?;
            let ed25519 = decode_hex_array::<32>(&entry.ed25519_vk_hex)?;
            let mldsa = if entry.mldsa_vk_base64.trim().is_empty() {
                if ed25519 == master_vk.ed25519 {
                    master_vk.mldsa.clone()
                } else {
                    Vec::new()
                }
            } else {
                B64.decode(entry.mldsa_vk_base64.trim()).map_err(|_| js_err("invalid_mldsa"))?
            };
            devices.push(DeviceEntry {
                device_id,
                key: HybridVerifyingKey { ed25519, mldsa },
                added_at: entry.added_at,
                revoked: entry.revoked,
            });
        }
    }

    let profile_key = seed.profile_key();
    let encrypted_profile = PassportBody::seal_profile(&master_vk, version, &profile_key, profile_plain)
        .map_err(|_| js_err("passport_profile_seal_failed"))?;
    let prekey = HybridPublicKey {
        x25519: [0; 32],
        mlkem: Vec::new(),
    };
    let body = PassportBody {
        version,
        created_at: now,
        master: master_vk,
        devices,
        prekey,
        encrypted_profile,
    };
    let passport = Passport::sign(body, &master_sk).map_err(|_| js_err("passport_sign_failed"))?;
    Ok(passport.to_bytes())
}

#[wasm_bindgen]
pub fn generate_stored_kem() -> Vec<u8> {
    let sk = kem::generate_keypair();
    let mut bytes = sk.public_key().to_bytes();
    bytes.extend_from_slice(&sk.to_bytes());
    bytes
}

#[wasm_bindgen]
pub fn generate_device_keypair_json() -> Result<String, JsError> {
    let mut seed = Zeroizing::new([0u8; 32]);
    getrandom::getrandom(seed.as_mut()).map_err(|_| js_err("rng_failed"))?;
    let pk = {
        use ed25519_dalek::SigningKey;
        SigningKey::from_bytes(&seed).verifying_key().to_bytes()
    };
    let device_pk_hex = hex::encode(pk);
    let device_id_hex = hex::encode(&Sha256::digest(format!("device|{device_pk_hex}").as_bytes())[..16]);
    let payload = DeviceKeypairJson {
        device_id_hex,
        device_pk_hex,
        device_seed_hex: hex::encode(*seed),
    };
    serde_json::to_string(&payload).map_err(|_| js_err("device_json_failed"))
}

#[wasm_bindgen]
pub fn generate_link_kem_keypair_json() -> Result<String, JsError> {
    let sk = DeviceTransferCrypto::generate_keypair();
    let pk_bytes = sk.public_key().to_bytes();
    let sk_bytes = sk.to_bytes();
    let fp = sk.public_key().fingerprint();
    let payload = LinkKemKeypairJson {
        public_key_base64: B64.encode(&pk_bytes),
        secret_key_base64: B64.encode(sk_bytes.as_slice()),
        fingerprint_hex: hex::encode(&fp[..8]),
    };
    serde_json::to_string(&payload).map_err(|_| js_err("link_kem_json_failed"))
}

#[wasm_bindgen]
pub fn seal_transfer_archive(ephemeral_pk_b64: &str, plain_archive: &[u8]) -> Result<Vec<u8>, JsError> {
    let pk_bytes = B64.decode(ephemeral_pk_b64.trim()).map_err(|_| js_err("invalid_link_pk"))?;
    let pk = HybridPublicKey::from_bytes(&pk_bytes).map_err(|_| js_err("invalid_link_pk"))?;
    DeviceTransferCrypto::seal(&pk, plain_archive).map_err(|_| js_err("seal_transfer_failed"))
}

#[wasm_bindgen]
pub fn open_transfer_archive(secret_key_b64: &str, sealed_archive: &[u8]) -> Result<Vec<u8>, JsError> {
    let sk_bytes = Zeroizing::new(B64.decode(secret_key_b64.trim()).map_err(|_| js_err("invalid_link_sk"))?);
    let sk = HybridSecretKey::from_bytes(&sk_bytes).map_err(|_| js_err("invalid_link_sk"))?;
    let plain = DeviceTransferCrypto::open(&sk, sealed_archive).map_err(|_| js_err("open_transfer_failed"))?;
    Ok(plain.to_vec())
}

#[wasm_bindgen]
pub fn verified_prekey(expected_id: &str, json: &[u8]) -> Result<Vec<u8>, JsError> {
    let data: serde_json::Value = serde_json::from_slice(json).map_err(|_| js_err("invalid_prekey_json"))?;
    if data["publicId"].as_str() != Some(expected_id) {
        return Err(js_err("prekey_id_mismatch"));
    }
    let master = HybridVerifyingKey {
        ed25519: decode_hex_array::<32>(data["masterEd25519Hex"].as_str().ok_or_else(|| js_err("missing_master_ed"))?)?,
        mldsa: B64
            .decode(data["masterMldsaBase64"].as_str().ok_or_else(|| js_err("missing_master_ml"))?)
            .map_err(|_| js_err("invalid_master_ml"))?,
    };
    let sig = crypto::sign::HybridSignature {
        ed25519: decode_hex_array::<64>(
            data["signature"]["ed25519Hex"]
                .as_str()
                .ok_or_else(|| js_err("missing_prekey_sig_ed"))?,
        )?,
        mldsa: B64
            .decode(
                data["signature"]["mldsaBase64"]
                    .as_str()
                    .ok_or_else(|| js_err("missing_prekey_sig_ml"))?,
            )
            .map_err(|_| js_err("invalid_prekey_sig_ml"))?,
    };
    let expiry = data["expiresAt"].as_i64().ok_or_else(|| js_err("missing_prekey_expiry"))?;
    let now = now_unix_secs() as i64;
    let pk = identity::prekey::verify(
        expected_id,
        &master,
        data["x25519Hex"].as_str().ok_or_else(|| js_err("missing_prekey_x"))?,
        data["mlkemBase64"].as_str().ok_or_else(|| js_err("missing_prekey_ml"))?,
        expiry,
        now,
        &sig,
    )
    .map_err(|_| js_err("prekey_verify_failed"))?;
    let mut result = expiry.to_be_bytes().to_vec();
    result.extend(pk.to_bytes());
    Ok(result)
}

#[wasm_bindgen]
pub fn hybrid_kem_encapsulate(hybrid_pk: &[u8]) -> Result<Vec<u8>, JsError> {
    let pk = HybridPublicKey::from_bytes(hybrid_pk).map_err(|_| js_err("invalid_hybrid_pk"))?;
    let (ct, ss) = kem::encapsulate(&pk).map_err(|_| js_err("kem_encapsulate_failed"))?;
    let mut out = Vec::with_capacity(32 + 32 + ct.mlkem.len());
    out.extend_from_slice(&*ss);
    out.extend_from_slice(&ct.x25519_ephemeral);
    out.extend_from_slice(&ct.mlkem);
    Ok(out)
}

#[wasm_bindgen]
pub fn hybrid_kem_decapsulate(hybrid_sk: &[u8], hybrid_ct: &[u8]) -> Result<Vec<u8>, JsError> {
    let sk = HybridSecretKey::from_bytes(hybrid_sk).map_err(|_| js_err("invalid_hybrid_sk"))?;
    if hybrid_ct.len() <= 32 {
        return Err(js_err("invalid_hybrid_ct"));
    }
    let mut x_eph = [0u8; 32];
    x_eph.copy_from_slice(&hybrid_ct[..32]);
    let ct = kem::HybridCiphertext {
        x25519_ephemeral: x_eph,
        mlkem: hybrid_ct[32..].to_vec(),
    };
    let ss = sk.decapsulate(&ct).map_err(|_| js_err("kem_decapsulate_failed"))?;
    Ok(ss.to_vec())
}

#[wasm_bindgen]
pub fn verified_group(sender: &str, group: &str, level: &str, raw: &[u8]) -> Result<Vec<u8>, JsError> {
    let data: serde_json::Value = serde_json::from_slice(raw).map_err(|_| js_err("invalid_group_json"))?;
    let master = HybridVerifyingKey {
        ed25519: hex::decode(data["ed"].as_str().ok_or_else(|| js_err("missing_ed"))?)
            .map_err(|_| js_err("invalid_ed"))?
            .try_into()
            .map_err(|_| js_err("invalid_ed_len"))?,
        mldsa: B64
            .decode(data["ml"].as_str().ok_or_else(|| js_err("missing_ml"))?)
            .map_err(|_| js_err("invalid_ml"))?,
    };
    if public_id_of(&master) != sender
        || group.contains('|')
        || !matches!(level, "pq_v2_pairwise" | "pq_v2_sender_key")
    {
        return Err(js_err("group_sender_mismatch"));
    }
    let sig = crypto::sign::HybridSignature {
        ed25519: hex::decode(data["sigEd"].as_str().ok_or_else(|| js_err("missing_sig_ed"))?)
            .map_err(|_| js_err("invalid_sig_ed"))?
            .try_into()
            .map_err(|_| js_err("invalid_sig_ed_len"))?,
        mldsa: B64
            .decode(data["sigMl"].as_str().ok_or_else(|| js_err("missing_sig_ml"))?)
            .map_err(|_| js_err("invalid_sig_ml"))?,
    };
    let epoch = i32::try_from(data["epoch"].as_i64().ok_or_else(|| js_err("missing_epoch"))?)
        .map_err(|_| js_err("invalid_epoch"))?;
    let ct = data["ct"].as_str().ok_or_else(|| js_err("missing_ct"))?;
    let message = format!("ANONGRAM_GROUP_V1|{group}|{sender}|{epoch}|{level}|{ct}");
    master
        .verify(message.as_bytes(), &sig)
        .map_err(|_| js_err("group_sig_invalid"))?;
    let mut bytes = epoch.to_be_bytes().to_vec();
    bytes.extend(B64.decode(ct).map_err(|_| js_err("invalid_ct"))?);
    Ok(bytes)
}

#[wasm_bindgen]
pub fn verified_devices(public_id: &str, blob: &[u8]) -> Result<String, JsError> {
    let passport = Passport::from_bytes(blob).map_err(|_| js_err("invalid_passport"))?;
    if passport.public_id() != public_id {
        return Err(js_err("passport_id_mismatch"));
    }
    let mut keys = std::collections::BTreeMap::new();
    for d in &passport.body().devices {
        if !d.revoked
            && keys
                .insert(hex::encode(d.device_id), hex::encode(d.key.ed25519))
                .is_some()
        {
            return Err(js_err("duplicate_device"));
        }
    }
    Ok(serde_json::json!({
        "version": passport.version(),
        "keys": keys,
        "master": hex::encode(passport.body().master.ed25519)
    })
    .to_string())
}

#[wasm_bindgen]
pub fn ratchet(
    sending: bool,
    state: &[u8],
    bootstrap: &[u8],
    identity: &[u8],
    aad: &[u8],
    input: &[u8],
) -> Result<Vec<u8>, JsError> {
    let id: [u8; 32] = identity.try_into().map_err(|_| js_err("invalid_ratchet_identity"))?;
    let (next_state, output) = if sending {
        crypto::ratchet::device::seal(state, bootstrap, &id, aad, input).ok_or_else(|| js_err("ratchet_seal_failed"))?
    } else {
        crypto::ratchet::device::open(state, bootstrap, &id, aad, input).ok_or_else(|| js_err("ratchet_open_failed"))?
    };
    let mut bytes = Vec::with_capacity(4 + next_state.len() + output.len());
    bytes.extend((next_state.len() as u32).to_be_bytes());
    bytes.extend_from_slice(&next_state);
    bytes.extend_from_slice(&output);
    Ok(bytes)
}

#[wasm_bindgen]
pub fn aead_seal(key: &[u8], aad: &[u8], plain: &[u8]) -> Result<Vec<u8>, JsError> {
    let k: [u8; 32] = key.try_into().map_err(|_| js_err("invalid_aead_key"))?;
    crypto::aead::seal(&k, aad, plain).map_err(|_| js_err("aead_seal_failed"))
}

#[wasm_bindgen]
pub fn aead_open(key: &[u8], aad: &[u8], cipher: &[u8]) -> Result<Vec<u8>, JsError> {
    let k: [u8; 32] = key.try_into().map_err(|_| js_err("invalid_aead_key"))?;
    crypto::aead::open(&k, aad, cipher).map_err(|_| js_err("aead_open_failed"))
}
