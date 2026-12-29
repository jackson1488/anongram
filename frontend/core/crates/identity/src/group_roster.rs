use base64::{engine::general_purpose::STANDARD, Engine};
use crypto::sign::{HybridSignature, HybridVerifyingKey};

use crate::{passport::public_id_of, IdentityError};

pub const SIGNING_PREFIX: &[u8] = b"ANONGRAM_GROUP_ROSTER_V1|";
const MAX_ENCODED_ROSTER: usize = 512 * 1024;

/// Verifies the owner signature over the exact bytes of a group checkpoint.
/// Callers must supply an independently pinned owner (or verify the full
/// checkpoint digest out of band before accepting a new pin).
pub fn verify_checkpoint(
    group_id: &str,
    owner_id: &str,
    epoch: i32,
    encoded_body: &str,
    master: &HybridVerifyingKey,
    signature: &HybridSignature,
) -> Result<Vec<u8>, IdentityError> {
    if group_id.is_empty()
        || group_id.len() > 128
        || !group_id
            .bytes()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'_' || b == b'-')
        || epoch <= 0
        || encoded_body.is_empty()
        || encoded_body.len() > MAX_ENCODED_ROSTER
    {
        return Err(IdentityError::Malformed);
    }
    if public_id_of(master) != owner_id {
        return Err(IdentityError::Signature);
    }
    let body = STANDARD
        .decode(encoded_body)
        .map_err(|_| IdentityError::Malformed)?;
    let mut transcript = SIGNING_PREFIX.to_vec();
    transcript
        .extend_from_slice(format!("{group_id}|{owner_id}|{epoch}|{encoded_body}").as_bytes());
    master
        .verify(&transcript, signature)
        .map_err(|_| IdentityError::Signature)?;
    Ok(body)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crypto::sign::HybridSigningKey;

    #[test]
    fn checkpoint_is_bound_to_owner_group_epoch_and_body() {
        let signing = HybridSigningKey::from_seeds(&[1; 32], &[2; 32]);
        let owner = public_id_of(signing.verifying_key());
        let body = STANDARD.encode(b"example membership record");
        let signature =
            signing.sign(format!("ANONGRAM_GROUP_ROSTER_V1|group-a|{owner}|7|{body}").as_bytes());
        let verify = |group: &str, expected_owner: &str, epoch, payload: &str| {
            verify_checkpoint(
                group,
                expected_owner,
                epoch,
                payload,
                signing.verifying_key(),
                &signature,
            )
        };
        assert_eq!(
            verify("group-a", &owner, 7, &body).unwrap(),
            b"example membership record"
        );
        assert!(verify("group-b", &owner, 7, &body).is_err());
        assert!(verify("group-a", &owner, 8, &body).is_err());
        assert!(verify("group-a", &"0".repeat(64), 7, &body).is_err());
        assert!(verify("group-a", &owner, 7, &STANDARD.encode(b"another record")).is_err());
    }
}
