//! Android JNI bridge for `com.anongram.app.core.crypto.NativeCryptoBridge`.

use std::fs::OpenOptions;
use std::io::{Seek, SeekFrom, Write};
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crypto::aead::{self, KEY_LEN};
use crypto::kem::{self, HybridPublicKey, HybridSecretKey};
use crypto::sign::{sign_ed25519_raw, HybridVerifyingKey};
use identity::multi_device::DeviceTransferCrypto;
use identity::passport::{public_id_of, DeviceEntry, Passport, PassportBody};
use identity::seed::{MasterSeed, SeedLanguage};
use media::{open_media, seal_media, strip_image_metadata, MediaType};

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    match env.new_string("0.1.0-modular-core") {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeDeriveFingerprint(
    env: JNIEnv,
    _class: JClass,
    public_key: JByteArray,
) -> jstring {
    let Ok(bytes) = env.convert_byte_array(public_key) else {
        return std::ptr::null_mut();
    };
    let hash = Sha256::digest(&bytes);
    let fp = hex::encode_upper(&hash[..16]);
    match env.new_string(fp) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeAeadSeal(
    env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    aad: JByteArray,
    plain: JByteArray,
) -> jbyteArray {
    let Ok(key_bytes) = env.convert_byte_array(key) else {
        return std::ptr::null_mut();
    };
    if key_bytes.len() != KEY_LEN {
        return std::ptr::null_mut();
    }
    let mut k = [0u8; KEY_LEN];
    k.copy_from_slice(&key_bytes);

    let aad_bytes = env.convert_byte_array(aad).unwrap_or_default();
    let Ok(plain_bytes) = env.convert_byte_array(plain) else {
        return std::ptr::null_mut();
    };

    match aead::seal(&k, &aad_bytes, &plain_bytes) {
        Ok(sealed) => env
            .byte_array_from_slice(&sealed)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeAeadOpen(
    env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    aad: JByteArray,
    cipher: JByteArray,
) -> jbyteArray {
    let Ok(key_bytes) = env.convert_byte_array(key) else {
        return std::ptr::null_mut();
    };
    if key_bytes.len() != KEY_LEN {
        return std::ptr::null_mut();
    }
    let mut k = [0u8; KEY_LEN];
    k.copy_from_slice(&key_bytes);

    let aad_bytes = env.convert_byte_array(aad).unwrap_or_default();
    let Ok(cipher_bytes) = env.convert_byte_array(cipher) else {
        return std::ptr::null_mut();
    };

    match aead::open(&k, &aad_bytes, &cipher_bytes) {
        Ok(opened) => env
            .byte_array_from_slice(&opened)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeStripImageMetadata(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jbyteArray {
    let Ok(raw) = env.convert_byte_array(data) else {
        return std::ptr::null_mut();
    };
    let clean = strip_image_metadata(&raw);
    env.byte_array_from_slice(&clean)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeSealMedia(
    env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    media_type: jint,
    data: JByteArray,
) -> jbyteArray {
    let Ok(key_bytes) = env.convert_byte_array(key) else {
        return std::ptr::null_mut();
    };
    if key_bytes.len() != KEY_LEN {
        return std::ptr::null_mut();
    }
    let mut k = [0u8; KEY_LEN];
    k.copy_from_slice(&key_bytes);

    let Ok(mt) = MediaType::from_u8(media_type as u8) else {
        return std::ptr::null_mut();
    };
    let Ok(raw) = env.convert_byte_array(data) else {
        return std::ptr::null_mut();
    };

    match seal_media(&k, mt, &raw) {
        Ok(sealed) => env
            .byte_array_from_slice(&sealed)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeOpenMedia(
    env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    sealed: JByteArray,
) -> jbyteArray {
    let Ok(key_bytes) = env.convert_byte_array(key) else {
        return std::ptr::null_mut();
    };
    if key_bytes.len() != KEY_LEN {
        return std::ptr::null_mut();
    }
    let mut k = [0u8; KEY_LEN];
    k.copy_from_slice(&key_bytes);

    let Ok(blob) = env.convert_byte_array(sealed) else {
        return std::ptr::null_mut();
    };

    match open_media(&k, &blob) {
        Ok((_mt, opened)) => env
            .byte_array_from_slice(&opened)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut()),
        Err(_) => std::ptr::null_mut(),
    }
}

// ==========================================
// 24-WORD IDENTITY, PASSPORT, TRANSFER & SHRED JNI
// ==========================================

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

fn get_jstring(env: &mut JNIEnv, s: &JString) -> Option<Zeroizing<String>> {
    let java_str = env.get_string(s).ok()?;
    let rust_str: String = java_str.into();
    Some(Zeroizing::new(rust_str))
}

fn now_unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn parse_seed_language(lang_code: &str) -> Option<SeedLanguage> {
    match lang_code.trim().to_ascii_lowercase().as_str() {
        "" | "en" | "english" => Some(SeedLanguage::English),
        _ => None,
    }
}

fn derive_identity_24_json(phrase: &str, passphrase: &str) -> Result<Zeroizing<String>, ()> {
    let (seed, _) = MasterSeed::from_phrase_24(phrase, passphrase).map_err(|_| ())?;
    let master_sk = seed.master_signing_key();
    let vk = master_sk.verifying_key();
    let payload = DerivedIdentityJson {
        public_id: public_id_of(vk),
        ed25519_vk_hex: hex::encode(vk.ed25519),
        mldsa_vk_base64: B64.encode(&vk.mldsa),
        pq_master_vk_hex: hex::encode(Sha256::digest(&vk.mldsa)),
        master_device_id_hex: hex::encode(seed.master_device_id()),
    };

    let json = serde_json::to_string(&payload).map_err(|_| ())?;
    Ok(Zeroizing::new(json))
}

fn decode_hex_array<const N: usize>(hex_str: &str) -> Result<[u8; N], ()> {
    let bytes = hex::decode(hex_str.trim()).map_err(|_| ())?;
    bytes.try_into().map_err(|_| ())
}

fn build_signed_passport_bytes(
    phrase: &str,
    passphrase: &str,
    version: u64,
    devices_json: &str,
    profile_plain: &[u8],
) -> Result<Vec<u8>, ()> {
    let (seed, _) = MasterSeed::from_phrase_24(phrase, passphrase).map_err(|_| ())?;
    let master_sk = seed.master_signing_key();
    let master_vk = master_sk.verifying_key().clone();
    let now = now_unix_secs();

    let parsed_entries: Vec<DeviceJsonEntry> = if devices_json.trim().is_empty() {
        Vec::new()
    } else {
        serde_json::from_str(devices_json).map_err(|_| ())?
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
                B64.decode(entry.mldsa_vk_base64.trim()).map_err(|_| ())?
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
    let encrypted_profile =
        PassportBody::seal_profile(&master_vk, version, &profile_key, profile_plain)
            .map_err(|_| ())?;
    // AGPB v1 reserves these fields. The only usable prekey is the independently
    // signed, expiring record. An empty ML-KEM encoding cannot be encapsulated to.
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

    let passport = Passport::sign(body, &master_sk).map_err(|_| ())?;
    Ok(passport.to_bytes())
}

fn sign_challenge_json(phrase: &str, passphrase: &str, message: &[u8]) -> Result<String, ()> {
    if !message.starts_with(b"ANONGRAM_AUTH_V1|")
        && !message.starts_with(b"ANONGRAM_PREKEY_V1|")
        && !message.starts_with(b"ANONGRAM_GROUP_V1|")
        && !message.starts_with(identity::group_roster::SIGNING_PREFIX)
    {
        return Err(());
    }
    let (seed, _) = MasterSeed::from_phrase_24(phrase, passphrase).map_err(|_| ())?;
    let master_sk = seed.master_signing_key();
    let sig = master_sk.sign(message);
    let payload = ChallengeSignatureJson {
        ed25519_hex: hex::encode(sig.ed25519),
        mldsa_base64: B64.encode(&sig.mldsa),
    };
    serde_json::to_string(&payload).map_err(|_| ())
}

fn sign_with_device_seed_hex(device_seed_hex: &str, message: &[u8]) -> Result<String, ()> {
    if !message.starts_with(b"ANONGRAM_AUTH_V1|") {
        return Err(());
    }
    let raw = Zeroizing::new(hex::decode(device_seed_hex.trim()).map_err(|_| ())?);
    if raw.len() != 32 {
        return Err(());
    }
    let mut seed = Zeroizing::new([0u8; 32]);
    seed.copy_from_slice(&raw);
    let sig = sign_ed25519_raw(&seed, message);
    Ok(hex::encode(sig))
}

fn generate_link_kem_keypair_json() -> Result<Zeroizing<String>, ()> {
    let sk = DeviceTransferCrypto::generate_keypair();
    let pk_bytes = sk.public_key().to_bytes();
    let sk_bytes = sk.to_bytes();
    let fp = sk.public_key().fingerprint();
    let payload = LinkKemKeypairJson {
        public_key_base64: B64.encode(&pk_bytes),
        secret_key_base64: B64.encode(sk_bytes.as_slice()),
        fingerprint_hex: hex::encode(&fp[..8]),
    };
    let json = serde_json::to_string(&payload).map_err(|_| ())?;
    Ok(Zeroizing::new(json))
}

fn seal_transfer_archive(ephemeral_pk_b64: &str, plain_archive: &[u8]) -> Result<Vec<u8>, ()> {
    let pk_bytes = B64.decode(ephemeral_pk_b64.trim()).map_err(|_| ())?;
    let pk = HybridPublicKey::from_bytes(&pk_bytes).map_err(|_| ())?;
    DeviceTransferCrypto::seal(&pk, plain_archive).map_err(|_| ())
}

fn open_transfer_archive(
    secret_key_b64: &str,
    sealed_archive: &[u8],
) -> Result<Zeroizing<Vec<u8>>, ()> {
    let sk_bytes = Zeroizing::new(B64.decode(secret_key_b64.trim()).map_err(|_| ())?);
    let sk = HybridSecretKey::from_bytes(&sk_bytes).map_err(|_| ())?;
    DeviceTransferCrypto::open(&sk, sealed_archive).map_err(|_| ())
}

fn shred_file_path(path_str: &str) -> bool {
    let path = Path::new(path_str);
    let Ok(meta) = std::fs::symlink_metadata(path) else {
        return false;
    };
    if !meta.is_file() {
        return false;
    }
    let mut options = OpenOptions::new();
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.custom_flags(libc::O_NOFOLLOW);
    }
    let Ok(mut file) = options.write(true).open(path) else {
        return false;
    };

    let Ok(opened) = file.metadata() else {
        return false;
    };
    if !opened.is_file() {
        return false;
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if opened.nlink() != 1 || opened.dev() != meta.dev() || opened.ino() != meta.ino() {
            return false;
        }
    }
    let file_size = opened.len() as usize;
    const CHUNK: usize = 8192;
    for pattern in [0xAAu8, 0x55u8, 0x00u8] {
        if file.seek(SeekFrom::Start(0)).is_err() {
            return false;
        }
        let buf = [pattern; CHUNK];
        let mut remaining = file_size;
        while remaining > 0 {
            let n = remaining.min(CHUNK);
            if file.write_all(&buf[..n]).is_err() {
                return false;
            }
            remaining -= n;
        }
        if file.sync_data().is_err() {
            return false;
        }
    }

    let _ = file.set_len(0);
    drop(file);
    std::fs::remove_file(path).is_ok()
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeGenerateSeed24(
    mut env: JNIEnv,
    _class: JClass,
    lang_code: JString,
) -> jstring {
    let Some(lang_str) = get_jstring(&mut env, &lang_code) else {
        return std::ptr::null_mut();
    };
    let Some(lang) = parse_seed_language(&lang_str) else {
        return std::ptr::null_mut();
    };
    let Ok((phrase, _seed)) = MasterSeed::generate_24(lang) else {
        return std::ptr::null_mut();
    };
    env.new_string(&*phrase)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeValidateSeed24(
    mut env: JNIEnv,
    _class: JClass,
    phrase: JString,
) -> jboolean {
    let Some(phrase_str) = get_jstring(&mut env, &phrase) else {
        return JNI_FALSE;
    };
    if MasterSeed::validate_phrase_24(&phrase_str).is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeDeriveIdentity24Json(
    mut env: JNIEnv,
    _class: JClass,
    phrase: JString,
    passphrase: JString,
) -> jstring {
    let Some(phrase_str) = get_jstring(&mut env, &phrase) else {
        return std::ptr::null_mut();
    };
    let pass_str =
        get_jstring(&mut env, &passphrase).unwrap_or_else(|| Zeroizing::new(String::new()));
    let Ok(json) = derive_identity_24_json(&phrase_str, &pass_str) else {
        return std::ptr::null_mut();
    };
    env.new_string(&*json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeBuildSignedPassport(
    mut env: JNIEnv,
    _class: JClass,
    phrase: JString,
    passphrase: JString,
    version: jlong,
    devices_json: JString,
    profile_plain: JByteArray,
) -> jbyteArray {
    if version < 0 {
        return std::ptr::null_mut();
    }
    let Some(phrase_str) = get_jstring(&mut env, &phrase) else {
        return std::ptr::null_mut();
    };
    let pass_str =
        get_jstring(&mut env, &passphrase).unwrap_or_else(|| Zeroizing::new(String::new()));
    let devices_str =
        get_jstring(&mut env, &devices_json).unwrap_or_else(|| Zeroizing::new(String::new()));
    let Ok(profile_bytes) = env.convert_byte_array(profile_plain) else {
        return std::ptr::null_mut();
    };

    let Ok(blob) = build_signed_passport_bytes(
        &phrase_str,
        &pass_str,
        version as u64,
        &devices_str,
        &profile_bytes,
    ) else {
        return std::ptr::null_mut();
    };

    env.byte_array_from_slice(&blob)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeGenerateStoredKem(
    env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    let sk = kem::generate_keypair();
    let mut bytes = Zeroizing::new(sk.public_key().to_bytes());
    bytes.extend_from_slice(&sk.to_bytes());
    env.byte_array_from_slice(&bytes)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn verified_devices(public_id: &str, blob: &[u8]) -> Option<String> {
    let passport = Passport::from_bytes(blob).ok()?;
    if passport.public_id() != public_id {
        return None;
    }
    let mut keys = std::collections::BTreeMap::new();
    for d in &passport.body().devices {
        if !d.revoked
            && keys
                .insert(hex::encode(d.device_id), hex::encode(d.key.ed25519))
                .is_some()
        {
            return None;
        }
    }
    Some(serde_json::json!({"version":passport.version(),"keys":keys,"master":hex::encode(passport.body().master.ed25519)}).to_string())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeVerifiedDevices(
    mut env: JNIEnv,
    _class: JClass,
    expected: JString,
    blob: JByteArray,
) -> jstring {
    let result = (|| {
        let id = get_jstring(&mut env, &expected)?;
        let json = verified_devices(&id, &env.convert_byte_array(blob).ok()?)?;
        Some(env.new_string(json).ok()?.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

fn verified_group(sender: &str, group: &str, level: &str, raw: &[u8]) -> Option<Vec<u8>> {
    let data: serde_json::Value = serde_json::from_slice(raw).ok()?;
    let master = HybridVerifyingKey {
        ed25519: hex::decode(data["ed"].as_str()?).ok()?.try_into().ok()?,
        mldsa: B64.decode(data["ml"].as_str()?).ok()?,
    };
    if public_id_of(&master) != sender
        || group.contains('|')
        || !matches!(level, "pq_v2_pairwise" | "pq_v2_sender_key" | "pq_v2_group_control" | "group_roster_v1")
    {
        return None;
    }
    let sig = crypto::sign::HybridSignature {
        ed25519: hex::decode(data["sigEd"].as_str()?).ok()?.try_into().ok()?,
        mldsa: B64.decode(data["sigMl"].as_str()?).ok()?,
    };
    let epoch = i32::try_from(data["epoch"].as_i64()?).ok()?;
    let ct = data["ct"].as_str()?;
    let payload = if level == "group_roster_v1" {
        identity::group_roster::verify_checkpoint(group, sender, epoch, ct, &master, &sig).ok()?
    } else {
        let message = format!("ANONGRAM_GROUP_V1|{group}|{sender}|{epoch}|{level}|{ct}");
        master.verify(message.as_bytes(), &sig).ok()?;
        B64.decode(ct).ok()?
    };
    let mut bytes = epoch.to_be_bytes().to_vec();
    bytes.extend(payload);
    Some(bytes)
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeVerifiedGroup(
    mut env: JNIEnv,
    _class: JClass,
    sender: JString,
    group: JString,
    level: JString,
    raw: JByteArray,
) -> jbyteArray {
    let result = (|| {
        let sender = get_jstring(&mut env, &sender)?;
        let group = get_jstring(&mut env, &group)?;
        let level = get_jstring(&mut env, &level)?;
        let bytes = verified_group(&sender, &group, &level, &env.convert_byte_array(raw).ok()?)?;
        Some(env.byte_array_from_slice(&bytes).ok()?.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeSignGroupDevice(
    env: JNIEnv,
    _class: JClass,
    seed: JByteArray,
    transcript: JByteArray,
) -> jbyteArray {
    let result = (|| {
        let bytes = Zeroizing::new(env.convert_byte_array(seed).ok()?);
        let seed: &[u8; 32] = bytes.as_slice().try_into().ok()?;
        let message = env.convert_byte_array(transcript).ok()?;
        if !message.starts_with(b"ANONGRAM_GROUP_DEVICE_V1|")
            && !message.starts_with(identity::group_roster::TRANSITION_PREFIX)
            && !message.starts_with(identity::group_roster::INVITE_GRANT_PREFIX)
            && !message.starts_with(identity::group_roster::INVITE_CLAIM_PREFIX) { return None; }
        let signature = sign_ed25519_raw(seed, &message);
        Some(env.byte_array_from_slice(&signature).ok()?.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeVerifyGroupTransition(
    env: JNIEnv,
    _class: JClass,
    previous: JByteArray,
    proof: JByteArray,
    passport: jboolean,
) -> jbyteArray {
    let result = (|| {
        let previous = env.convert_byte_array(previous).ok()?;
        let proof = env.convert_byte_array(proof).ok()?;
        let (_, body) = if passport == JNI_TRUE {
            identity::group_roster::verify_passport_transition(&previous, &serde_json::from_slice(&proof).ok()?).ok()?
        } else {
            identity::group_roster::verify_transition(&previous, &serde_json::from_slice(&proof).ok()?).ok()?
        };
        Some(env.byte_array_from_slice(&body).ok()?.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeVerifyGroupInvite(
    env: JNIEnv,
    _class: JClass,
    previous: JByteArray,
    proof: JByteArray,
) -> jbyteArray {
    let result = (|| {
        let previous = env.convert_byte_array(previous).ok()?;
        let proof = env.convert_byte_array(proof).ok()?;
        let (_, body) = identity::group_roster::verify_invite_transition(
            &previous, &serde_json::from_slice(&proof).ok()?
        ).ok()?;
        Some(env.byte_array_from_slice(&body).ok()?.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeVerifyGroupDevice(
    env: JNIEnv,
    _class: JClass,
    key: JByteArray,
    transcript: JByteArray,
    signature: JByteArray,
) -> jboolean {
    let result = (|| {
        let key: [u8; 32] = env.convert_byte_array(key).ok()?.try_into().ok()?;
        let message = env.convert_byte_array(transcript).ok()?;
        let signature: [u8; 64] = env.convert_byte_array(signature).ok()?.try_into().ok()?;
        if !message.starts_with(b"ANONGRAM_GROUP_DEVICE_V1|") { return None; }
        crypto::sign::verify_ed25519_raw(&key, &message, &signature).ok()
    })();
    if result.is_some() { JNI_TRUE } else { JNI_FALSE }
}

fn verified_prekey(expected_id: &str, json: &[u8], now: i64) -> Option<Vec<u8>> {
    let data: serde_json::Value = serde_json::from_slice(json).ok()?;
    if data["publicId"].as_str()? != expected_id {
        return None;
    }
    let master = HybridVerifyingKey {
        ed25519: hex::decode(data["masterEd25519Hex"].as_str()?)
            .ok()?
            .try_into()
            .ok()?,
        mldsa: B64.decode(data["masterMldsaBase64"].as_str()?).ok()?,
    };
    let sig = crypto::sign::HybridSignature {
        ed25519: hex::decode(data["signature"]["ed25519Hex"].as_str()?)
            .ok()?
            .try_into()
            .ok()?,
        mldsa: B64
            .decode(data["signature"]["mldsaBase64"].as_str()?)
            .ok()?,
    };
    let expiry = data["expiresAt"].as_i64()?;
    let pk = identity::prekey::verify(
        expected_id,
        &master,
        data["x25519Hex"].as_str()?,
        data["mlkemBase64"].as_str()?,
        expiry,
        now,
        &sig,
    )
    .ok()?;
    let mut result = expiry.to_be_bytes().to_vec();
    result.extend(pk.to_bytes());
    Some(result)
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeVerifiedPrekey(
    mut env: JNIEnv,
    _class: JClass,
    expected: JString,
    json: JByteArray,
) -> jbyteArray {
    let result = (|| {
        let id = get_jstring(&mut env, &expected)?;
        let raw = env.convert_byte_array(json).ok()?;
        let now = SystemTime::now().duration_since(UNIX_EPOCH).ok()?.as_secs() as i64;
        let bytes = verified_prekey(&id, &raw, now)?;
        Some(env.byte_array_from_slice(&bytes).ok()?.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeArgon2id(
    env: JNIEnv,
    _class: JClass,
    password: JByteArray,
    salt: JByteArray,
    database: jboolean,
) -> jbyteArray {
    let result = (|| {
        let pw = Zeroizing::new(env.convert_byte_array(password).ok()?);
        let salt = env.convert_byte_array(salt).ok()?;
        let purpose: &[u8] = if database == JNI_TRUE {
            b"anongram/android/db/v2"
        } else {
            b"anongram/android/verify/v2"
        };
        let key = Zeroizing::new(security::PasswordKdf::derive_bytes(&pw, &salt, purpose).ok()?);
        Some(env.byte_array_from_slice(key.as_ref()).ok()?.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeSignChallengeJson(
    mut env: JNIEnv,
    _class: JClass,
    phrase: JString,
    passphrase: JString,
    message: JByteArray,
) -> jstring {
    let Some(phrase_str) = get_jstring(&mut env, &phrase) else {
        return std::ptr::null_mut();
    };
    let pass_str =
        get_jstring(&mut env, &passphrase).unwrap_or_else(|| Zeroizing::new(String::new()));
    let Ok(msg_bytes) = env.convert_byte_array(message) else {
        return std::ptr::null_mut();
    };
    let Ok(json) = sign_challenge_json(&phrase_str, &pass_str, &msg_bytes) else {
        return std::ptr::null_mut();
    };
    env.new_string(json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeSignWithDeviceSeedHex(
    mut env: JNIEnv,
    _class: JClass,
    device_seed_hex: JString,
    message: JByteArray,
) -> jstring {
    let Some(seed_str) = get_jstring(&mut env, &device_seed_hex) else {
        return std::ptr::null_mut();
    };
    let Ok(msg_bytes) = env.convert_byte_array(message) else {
        return std::ptr::null_mut();
    };
    let Ok(sig_hex) = sign_with_device_seed_hex(&seed_str, &msg_bytes) else {
        return std::ptr::null_mut();
    };
    env.new_string(sig_hex)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeGenerateLinkKemKeypairJson(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let Ok(json) = generate_link_kem_keypair_json() else {
        return std::ptr::null_mut();
    };
    env.new_string(&*json)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeSealTransferArchive(
    mut env: JNIEnv,
    _class: JClass,
    ephemeral_pk_b64: JString,
    plain_archive: JByteArray,
) -> jbyteArray {
    let Some(pk_b64) = get_jstring(&mut env, &ephemeral_pk_b64) else {
        return std::ptr::null_mut();
    };
    let Ok(plain) = env.convert_byte_array(plain_archive) else {
        return std::ptr::null_mut();
    };
    let plain = Zeroizing::new(plain);
    let Ok(sealed) = seal_transfer_archive(&pk_b64, &plain) else {
        return std::ptr::null_mut();
    };
    env.byte_array_from_slice(&sealed)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeOpenTransferArchive(
    mut env: JNIEnv,
    _class: JClass,
    secret_key_b64: JString,
    sealed_archive: JByteArray,
) -> jbyteArray {
    let Some(sk_b64) = get_jstring(&mut env, &secret_key_b64) else {
        return std::ptr::null_mut();
    };
    let Ok(sealed) = env.convert_byte_array(sealed_archive) else {
        return std::ptr::null_mut();
    };
    let Ok(plain) = open_transfer_archive(&sk_b64, &sealed) else {
        return std::ptr::null_mut();
    };
    env.byte_array_from_slice(&plain)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeHybridKemEncapsulate(
    env: JNIEnv,
    _class: JClass,
    hybrid_pk: JByteArray,
) -> jbyteArray {
    let Ok(pk_bytes) = env.convert_byte_array(hybrid_pk) else {
        return std::ptr::null_mut();
    };
    let Ok(pk) = HybridPublicKey::from_bytes(&pk_bytes) else {
        return std::ptr::null_mut();
    };
    let Ok((ct, ss)) = crypto::kem::encapsulate(&pk) else {
        return std::ptr::null_mut();
    };
    let mut out = Zeroizing::new(Vec::with_capacity(32 + 32 + ct.mlkem.len()));
    out.extend_from_slice(&*ss);
    out.extend_from_slice(&ct.x25519_ephemeral);
    out.extend_from_slice(&ct.mlkem);
    env.byte_array_from_slice(&out)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeHybridKemDecapsulate(
    env: JNIEnv,
    _class: JClass,
    hybrid_sk: JByteArray,
    hybrid_ct: JByteArray,
) -> jbyteArray {
    let Ok(sk_raw) = env.convert_byte_array(hybrid_sk) else {
        return std::ptr::null_mut();
    };
    let sk_raw = Zeroizing::new(sk_raw);
    let Ok(sk) = HybridSecretKey::from_bytes(&sk_raw) else {
        return std::ptr::null_mut();
    };
    let Ok(ct_raw) = env.convert_byte_array(hybrid_ct) else {
        return std::ptr::null_mut();
    };
    if ct_raw.len() <= 32 {
        return std::ptr::null_mut();
    }
    let mut x_eph = [0u8; 32];
    x_eph.copy_from_slice(&ct_raw[..32]);
    let ct = crypto::kem::HybridCiphertext {
        x25519_ephemeral: x_eph,
        mlkem: ct_raw[32..].to_vec(),
    };
    let Ok(ss) = sk.decapsulate(&ct) else {
        return std::ptr::null_mut();
    };
    env.byte_array_from_slice(&*ss)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeShredFile(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jboolean {
    let Some(path_str) = get_jstring(&mut env, &path) else {
        return JNI_FALSE;
    };
    if shred_file_path(&path_str) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn jni_helpers_identity_passport_and_challenge_roundtrip() {
        let (phrase, seed) = MasterSeed::generate_24(SeedLanguage::English).unwrap();
        let json = derive_identity_24_json(&phrase, "pass123").unwrap();
        let val: serde_json::Value = serde_json::from_str(&json).unwrap();

        assert_eq!(val["publicId"].as_str().unwrap().len(), 64);
        assert_eq!(val["ed25519VkHex"].as_str().unwrap().len(), 64);
        assert!(!val["mldsaVkBase64"].as_str().unwrap().is_empty());
        assert_eq!(val["pqMasterVkHex"].as_str().unwrap().len(), 64);
        assert_eq!(val["masterDeviceIdHex"].as_str().unwrap().len(), 32);
        assert!(val.get("profileKeyHex").is_none());

        // Passport with empty devicesJson falls back to master device
        let passport_bytes =
            build_signed_passport_bytes(&phrase, "pass123", 1, "[]", b"{\"name\":\"Anon\"}")
                .unwrap();
        let parsed = Passport::from_bytes(&passport_bytes).unwrap();
        assert_eq!(parsed.version(), 1);
        assert!(verified_devices(&parsed.public_id(), &passport_bytes).is_some());
        assert!(verified_devices("wrong", &passport_bytes).is_none());
        let mut corrupted = passport_bytes.clone();
        corrupted[15] ^= 1;
        assert!(verified_devices(&parsed.public_id(), &corrupted).is_none());
        assert!(kem::encapsulate(&parsed.body().prekey).is_err());
        assert_eq!(parsed.body().devices.len(), 1);

        let (restored, _) = MasterSeed::from_phrase_24(&phrase, "pass123").unwrap();
        assert_eq!(
            parsed.decrypt_profile(&restored.profile_key()).unwrap(),
            b"{\"name\":\"Anon\"}"
        );
        assert_eq!(
            parsed.body().devices[0].device_id,
            restored.master_device_id()
        );

        assert!(sign_challenge_json(&phrase, "pass123", b"anongram/passport/v1").is_err());
        // Challenge signature verifies against master verifying key
        let sig_json =
            sign_challenge_json(&phrase, "pass123", b"ANONGRAM_AUTH_V1|login|id|nonce|").unwrap();
        let sig_val: serde_json::Value = serde_json::from_str(&sig_json).unwrap();
        let ed_hex = sig_val["ed25519Hex"].as_str().unwrap();
        let ml_b64 = sig_val["mldsaBase64"].as_str().unwrap();
        assert_eq!(ed_hex.len(), 128);
        let hybrid_sig = crypto::sign::HybridSignature {
            ed25519: hex::decode(ed_hex).unwrap().try_into().unwrap(),
            mldsa: B64.decode(ml_b64).unwrap(),
        };
        assert!(restored
            .master_signing_key()
            .verifying_key()
            .verify(b"ANONGRAM_AUTH_V1|login|id|nonce|", &hybrid_sig)
            .is_ok());
        let _ = seed;
    }

    #[test]
    fn jni_helpers_device_seed_link_kem_and_shred() {
        let dev_seed = [0x24u8; 32];
        let sig_hex = sign_with_device_seed_hex(
            &hex::encode(dev_seed),
            b"ANONGRAM_AUTH_V1|ws_auth|id|nonce|device",
        )
        .unwrap();
        assert_eq!(sig_hex.len(), 128);

        let kp_json = generate_link_kem_keypair_json().unwrap();
        let kp_val: serde_json::Value = serde_json::from_str(&kp_json).unwrap();
        let pk_b64 = kp_val["publicKeyBase64"].as_str().unwrap();
        let sk_b64 = kp_val["secretKeyBase64"].as_str().unwrap();
        assert_eq!(kp_val["fingerprintHex"].as_str().unwrap().len(), 16);

        let sealed = seal_transfer_archive(pk_b64, b"secret-backup-archive").unwrap();
        let opened = open_transfer_archive(sk_b64, &sealed).unwrap();
        assert_eq!(&*opened, b"secret-backup-archive");

        let tmp = std::env::temp_dir().join("anongram_jni_shred_test.bin");
        std::fs::write(&tmp, b"sensitive-key-material").unwrap();
        assert!(tmp.exists());
        assert!(shred_file_path(tmp.to_str().unwrap()));
        assert!(!tmp.exists());
        assert!(!shred_file_path(tmp.to_str().unwrap()));
    }

    #[test]
    fn group_signature_binds_sender_group_epoch_and_payload() {
        let sk = crypto::sign::HybridSigningKey::generate();
        let vk = sk.verifying_key();
        let id = public_id_of(vk);
        let level = "pq_v2_sender_key";
        let ct = B64.encode(b"ciphertext");
        let sig = sk.sign(format!("ANONGRAM_GROUP_V1|group|{id}|1|{level}|{ct}").as_bytes());
        let mut data = serde_json::json!({"ed":hex::encode(vk.ed25519),"ml":B64.encode(&vk.mldsa),
            "sigEd":hex::encode(sig.ed25519),"sigMl":B64.encode(sig.mldsa),"epoch":1,"ct":ct});
        let raw = data.to_string();
        assert!(verified_group(&id, "group", level, raw.as_bytes()).is_some());
        assert!(verified_group("other", "group", level, raw.as_bytes()).is_none());
        assert!(verified_group(&id, "other", level, raw.as_bytes()).is_none());
        data["epoch"] = 2.into();
        assert!(verified_group(&id, "group", level, data.to_string().as_bytes()).is_none());
    }
}

#[no_mangle]
pub extern "system" fn Java_com_anongram_app_core_crypto_NativeCryptoBridge_nativeRatchet(
    env: JNIEnv,
    _class: JClass,
    sending: jboolean,
    snapshot: JByteArray,
    bootstrap: JByteArray,
    identity: JByteArray,
    aad: JByteArray,
    input: JByteArray,
) -> jbyteArray {
    let result = (|| {
        let state = Zeroizing::new(env.convert_byte_array(snapshot).ok()?);
        let kem = Zeroizing::new(env.convert_byte_array(bootstrap).ok()?);
        let key = Zeroizing::new(env.convert_byte_array(identity).ok()?);
        let context = env.convert_byte_array(aad).ok()?;
        let data = Zeroizing::new(env.convert_byte_array(input).ok()?);
        let id = key.as_slice().try_into().ok()?;
        let (state, output) = if sending == JNI_TRUE {
            crypto::ratchet::device::seal(&state, &kem, id, &context, &data)?
        } else {
            crypto::ratchet::device::open(&state, &kem, id, &context, &data)?
        };
        let mut bytes = Zeroizing::new(Vec::with_capacity(4 + state.len() + output.len()));
        bytes.extend((state.len() as u32).to_be_bytes());
        bytes.extend_from_slice(&state);
        bytes.extend_from_slice(&output);
        Some(env.byte_array_from_slice(&bytes).ok()?.into_raw())
    })();
    result.unwrap_or(std::ptr::null_mut())
}
