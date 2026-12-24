//! A directory can transport a prekey but cannot attest to its ownership.
use crate::passport::public_id_of;
use base64::{engine::general_purpose::STANDARD as B64, Engine};
use crypto::{
    error::CryptoError,
    kem::HybridPublicKey,
    sign::{HybridSignature, HybridVerifyingKey},
};

pub const MAX_LIFETIME: i64 = 7 * 86400;

pub fn transcript(id: &str, x: &str, ml: &str, expiry: i64) -> String {
    format!("ANONGRAM_PREKEY_V1|{id}|{x}|{ml}|{expiry}")
}

pub fn verify(
    expected_id: &str,
    master: &HybridVerifyingKey,
    x: &str,
    ml: &str,
    expiry: i64,
    now: i64,
    signature: &HybridSignature,
) -> Result<HybridPublicKey, CryptoError> {
    if public_id_of(master) != expected_id
        || expiry <= now
        || expiry > now.saturating_add(MAX_LIFETIME)
        || x.len() != 64
        || ml.len() != 2092
    {
        return Err(CryptoError::Malformed);
    }
    let mut bytes = hex::decode(x).map_err(|_| CryptoError::Malformed)?;
    bytes.extend(B64.decode(ml).map_err(|_| CryptoError::Malformed)?);
    let pk = HybridPublicKey::from_bytes(&bytes)?;
    master.verify(transcript(expected_id, x, ml, expiry).as_bytes(), signature)?;
    Ok(pk)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crypto::{kem, sign::HybridSigningKey};

    #[test]
    fn binds_identity_both_key_halves_and_expiry() {
        let signer = HybridSigningKey::generate();
        let vk = signer.verifying_key();
        let id = public_id_of(vk);
        let sk = kem::generate_keypair();
        let x = hex::encode(sk.public_key().x25519);
        let ml = B64.encode(&sk.public_key().mlkem);
        let sig = signer.sign(transcript(&id, &x, &ml, 100).as_bytes());
        assert_eq!(
            &verify(&id, vk, &x, &ml, 100, 1, &sig).unwrap(),
            sk.public_key()
        );
        assert!(verify("wrong", vk, &x, &ml, 100, 1, &sig).is_err());
        assert!(verify(&id, vk, &x, &ml, 100, 100, &sig).is_err());
        assert!(verify(&id, vk, &x, &ml, 101, 1, &sig).is_err());
        assert!(verify(&id, vk, &"00".repeat(32), &ml, 100, 1, &sig).is_err());
        assert!(verify(&id, vk, &x, &B64.encode([0; 1568]), 100, 1, &sig).is_err());
        let mut partial = sig;
        partial.mldsa.clear();
        assert!(verify(&id, vk, &x, &ml, 100, 1, &partial).is_err());
    }
}
