use base64::{engine::general_purpose::STANDARD, Engine};
use crypto::sign::{HybridSignature, HybridVerifyingKey};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::{passport::public_id_of, IdentityError};

pub const SIGNING_PREFIX: &[u8] = b"ANONGRAM_GROUP_ROSTER_V1|";
const MAX_ENCODED_ROSTER: usize = 512 * 1024;
pub const TRANSITION_PREFIX: &[u8] = b"ANONGRAM_GROUP_TRANSITION_V1|";
pub const INVITE_GRANT_PREFIX: &[u8] = b"ANONGRAM_GROUP_INVITE_V1|";
pub const INVITE_CLAIM_PREFIX: &[u8] = b"ANONGRAM_GROUP_INVITE_JOIN_V1|";
pub const INVITE: u8 = 1;
pub const REMOVE: u8 = 2;
pub const BAN: u8 = 4;
pub const APPOINT: u8 = 8;

fn is_zero(value: &i32) -> bool {
    *value == 0
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Roster {
    pub group_id: String,
    pub owner_id: String,
    pub epoch: i32,
    pub previous_digest: String,
    pub encryption_mode: String,
    pub delivery_devices: String,
    // Zero is ordinary. A protected group records the epoch that activated code entry.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub code_epoch: i32,
    pub members: Vec<Member>,
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Member {
    pub public_id: String,
    pub role: String,
    #[serde(default)]
    pub grants: u8,
    #[serde(default)]
    pub passport_version: u64,
    pub devices: Vec<Device>,
}

#[derive(Clone, Debug, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Device {
    pub device_id: String,
    pub key: String,
    pub master: bool,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Transition {
    pub actor_id: String,
    pub device_id: String,
    pub body: String,
    pub signature: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PassportTransition {
    pub previous_digest: String,
    pub passport: String,
}

pub fn verify_passport_transition(
    previous: &[u8],
    proof: &PassportTransition,
) -> Result<(Roster, Vec<u8>), IdentityError> {
    let mut next: Roster =
        serde_json::from_slice(previous).map_err(|_| IdentityError::Malformed)?;
    if !valid_roster(&next)
        || proof.previous_digest != hex::encode(Sha256::digest(previous))
        || proof.passport.len() > MAX_ENCODED_ROSTER * 3
    {
        return Err(IdentityError::Malformed);
    }
    let bytes = STANDARD
        .decode(&proof.passport)
        .map_err(|_| IdentityError::Malformed)?;
    let passport = crate::passport::Passport::from_bytes(&bytes)?;
    let account = passport.public_id();
    let member = next
        .members
        .iter_mut()
        .find(|m| m.public_id == account)
        .ok_or(IdentityError::Signature)?;
    if passport.version() <= member.passport_version {
        return Err(IdentityError::Signature);
    }
    let mut devices: Vec<_> = passport
        .body()
        .devices
        .iter()
        .filter(|device| !device.revoked)
        .filter_map(|device| {
            let master = device.key.ed25519 == passport.body().master.ed25519;
            (next.delivery_devices == "ALL" || master).then(|| Device {
                device_id: hex::encode(device.device_id),
                key: hex::encode(device.key.ed25519),
                master,
            })
        })
        .collect();
    devices.sort_by(|a, b| a.device_id.cmp(&b.device_id));
    if devices == member.devices {
        return Err(IdentityError::Malformed);
    }
    member.devices = devices;
    member.passport_version = passport.version();
    next.epoch = next.epoch.checked_add(1).ok_or(IdentityError::Malformed)?;
    next.previous_digest = proof.previous_digest.clone();
    if !valid_roster(&next) {
        return Err(IdentityError::Malformed);
    }
    let bytes = serde_json::to_vec(&next).map_err(|_| IdentityError::Malformed)?;
    Ok((next, bytes))
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InviteGrant {
    pub code: String,
    pub issuer_id: String,
    pub device_id: String,
    pub owner_id: String,
    pub anchor_epoch: i32,
    pub anchor_digest: String,
    pub bearer_key: String,
    pub signature: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InviteClaim {
    pub grant: InviteGrant,
    pub previous_digest: String,
    pub signature: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InviteTransition {
    pub claim: InviteClaim,
    pub passport: String,
    pub grants: u8,
}

fn verify_hex_signature(key: &str, message: &str, signature: &str) -> Result<(), IdentityError> {
    let key = hex::decode(key)
        .map_err(|_| IdentityError::Malformed)?
        .try_into()
        .map_err(|_| IdentityError::Malformed)?;
    let signature = hex::decode(signature)
        .map_err(|_| IdentityError::Malformed)?
        .try_into()
        .map_err(|_| IdentityError::Malformed)?;
    crypto::sign::verify_ed25519_raw(&key, message.as_bytes(), &signature)
        .map_err(|_| IdentityError::Signature)
}

pub fn verify_invite_transition(
    previous: &[u8],
    proof: &InviteTransition,
) -> Result<(Roster, Vec<u8>), IdentityError> {
    let mut next: Roster =
        serde_json::from_slice(previous).map_err(|_| IdentityError::Malformed)?;
    let claim = &proof.claim;
    let grant = &claim.grant;
    if !valid_roster(&next)
        || !hex_id(&grant.code, 24)
        || !hex_id(&grant.bearer_key, 64)
        || !hex_id(&grant.anchor_digest, 64)
        || !(1..=next.epoch).contains(&grant.anchor_epoch)
        || grant.owner_id != next.owner_id
        || claim.previous_digest != hex::encode(Sha256::digest(previous))
        || proof.passport.len() > MAX_ENCODED_ROSTER * 3
        || proof.grants & !INVITE != 0
    {
        return Err(IdentityError::Malformed);
    }
    let issuer = next
        .members
        .iter()
        .find(|member| {
            member.public_id == grant.issuer_id
                && (member.role == "OWNER" || member.grants & INVITE != 0)
        })
        .ok_or(IdentityError::Signature)?;
    let device = issuer
        .devices
        .iter()
        .find(|device| device.device_id == grant.device_id)
        .ok_or(IdentityError::Signature)?;
    verify_hex_signature(
        &device.key,
        &format!(
            "ANONGRAM_GROUP_INVITE_V1|{}|{}|{}|{}|{}|{}|{}|{}",
            next.group_id,
            grant.code,
            grant.issuer_id,
            grant.device_id,
            grant.owner_id,
            grant.anchor_epoch,
            grant.anchor_digest,
            grant.bearer_key
        ),
        &grant.signature,
    )?;

    let passport_bytes = STANDARD
        .decode(&proof.passport)
        .map_err(|_| IdentityError::Malformed)?;
    let passport = crate::passport::Passport::from_bytes(&passport_bytes)?;
    let account = passport.public_id();
    verify_hex_signature(
        &grant.bearer_key,
        &format!(
            "ANONGRAM_GROUP_INVITE_JOIN_V1|{}|{}|{}|{}|{}",
            next.group_id,
            grant.code,
            claim.previous_digest,
            account,
            hex::encode(Sha256::digest(&passport_bytes))
        ),
        &claim.signature,
    )?;
    let insertion = match next
        .members
        .binary_search_by(|member| member.public_id.cmp(&account))
    {
        Ok(_) => return Err(IdentityError::Malformed),
        Err(index) => index,
    };
    let mut devices: Vec<_> = passport
        .body()
        .devices
        .iter()
        .filter(|device| !device.revoked)
        .filter_map(|device| {
            let master = device.key.ed25519 == passport.body().master.ed25519;
            (next.delivery_devices == "ALL" || master).then(|| Device {
                device_id: hex::encode(device.device_id),
                key: hex::encode(device.key.ed25519),
                master,
            })
        })
        .collect();
    if devices.is_empty() {
        return Err(IdentityError::Malformed);
    }
    devices.sort_by(|a, b| a.device_id.cmp(&b.device_id));
    next.members.insert(
        insertion,
        Member {
            public_id: account,
            role: "MEMBER".into(),
            grants: proof.grants,
            passport_version: passport.version(),
            devices,
        },
    );
    next.epoch = next.epoch.checked_add(1).ok_or(IdentityError::Malformed)?;
    next.previous_digest = claim.previous_digest.clone();
    if !valid_roster(&next) {
        return Err(IdentityError::Malformed);
    }
    let bytes = serde_json::to_vec(&next).map_err(|_| IdentityError::Malformed)?;
    Ok((next, bytes))
}

fn hex_id(input: &str, length: usize) -> bool {
    input.len() == length
        && input
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

pub fn valid_roster(roster: &Roster) -> bool {
    roster.epoch > 0
        && (0..=roster.epoch).contains(&roster.code_epoch)
        && matches!(roster.encryption_mode.as_str(), "PAIRWISE" | "SENDER_KEYS")
        && matches!(roster.delivery_devices.as_str(), "ALL" | "MASTER_ONLY")
        && roster
            .members
            .windows(2)
            .all(|items| items[0].public_id < items[1].public_id)
        && roster
            .members
            .iter()
            .any(|m| m.public_id == roster.owner_id)
        && roster.members.iter().all(|m| {
            hex_id(&m.public_id, 64)
                && matches!(m.role.as_str(), "OWNER" | "ADMIN" | "MEMBER")
                && (m.role == "OWNER") == (m.public_id == roster.owner_id)
                && m.grants & !(INVITE | REMOVE | BAN | APPOINT) == 0
                && m.devices
                    .windows(2)
                    .all(|items| items[0].device_id < items[1].device_id)
                && m.devices.iter().all(|d| {
                    hex_id(&d.device_id, 32)
                        && hex_id(&d.key, 64)
                        && (roster.delivery_devices == "ALL" || d.master)
                })
        })
}

pub fn verify_transition(
    previous: &[u8],
    proof: &Transition,
) -> Result<(Roster, Vec<u8>), IdentityError> {
    let old: Roster = serde_json::from_slice(previous).map_err(|_| IdentityError::Malformed)?;
    if !valid_roster(&old) || proof.body.len() > MAX_ENCODED_ROSTER {
        return Err(IdentityError::Malformed);
    }
    let actor = old
        .members
        .iter()
        .find(|member| member.public_id == proof.actor_id)
        .ok_or(IdentityError::Signature)?;
    let device = actor
        .devices
        .iter()
        .find(|device| device.device_id == proof.device_id)
        .ok_or(IdentityError::Signature)?;
    let bytes = STANDARD
        .decode(&proof.body)
        .map_err(|_| IdentityError::Malformed)?;
    let next: Roster = serde_json::from_slice(&bytes).map_err(|_| IdentityError::Malformed)?;
    if !valid_roster(&next)
        || next.group_id != old.group_id
        || old.epoch.checked_add(1) != Some(next.epoch)
        || next.previous_digest != hex::encode(Sha256::digest(previous))
        || !authorized_change(&old, &next, actor, device)
    {
        return Err(IdentityError::Signature);
    }
    let key = hex::decode(&device.key)
        .map_err(|_| IdentityError::Malformed)?
        .try_into()
        .map_err(|_| IdentityError::Malformed)?;
    let signature = STANDARD
        .decode(&proof.signature)
        .map_err(|_| IdentityError::Malformed)?
        .try_into()
        .map_err(|_| IdentityError::Malformed)?;
    let mut transcript = TRANSITION_PREFIX.to_vec();
    transcript.extend_from_slice(
        format!(
            "{}|{}|{}|{}",
            old.group_id, actor.public_id, device.device_id, proof.body
        )
        .as_bytes(),
    );
    crypto::sign::verify_ed25519_raw(&key, &transcript, &signature)
        .map_err(|_| IdentityError::Signature)?;
    Ok((next, bytes))
}

fn authorized_change(old: &Roster, next: &Roster, actor: &Member, device: &Device) -> bool {
    let owner = actor.role == "OWNER";
    let admin = actor.role == "ADMIN";
    let policy_changed = old.delivery_devices != next.delivery_devices
        || old.encryption_mode != next.encryption_mode
        || old.code_epoch != next.code_epoch;
    if policy_changed {
        return owner
            && device.master
            && (old.code_epoch == next.code_epoch
                || next.code_epoch == 0
                || next.code_epoch == next.epoch)
            && old.owner_id == next.owner_id
            && old.members.len() == next.members.len()
            && old
                .members
                .iter()
                .zip(&next.members)
                .all(|(before, after)| {
                    before.public_id == after.public_id
                        && before.role == after.role
                        && before.grants == after.grants
                        && before.passport_version == after.passport_version
                        && if old.delivery_devices == next.delivery_devices {
                            before.devices == after.devices
                        } else {
                            before
                                .devices
                                .iter()
                                .filter(|d| d.master)
                                .eq(after.devices.iter().filter(|d| d.master))
                        }
                });
    }
    if old.owner_id != next.owner_id {
        return owner
            && device.master
            && old.members.len() == next.members.len()
            && old
                .members
                .iter()
                .zip(&next.members)
                .all(|(before, after)| {
                    let role = if before.public_id == old.owner_id {
                        "ADMIN"
                    } else if before.public_id == next.owner_id {
                        "OWNER"
                    } else {
                        &before.role
                    };
                    let grants =
                        if before.public_id == old.owner_id || before.public_id == next.owner_id {
                            0
                        } else {
                            before.grants
                        };
                    before.public_id == after.public_id
                        && before.devices == after.devices
                        && before.passport_version == after.passport_version
                        && grants == after.grants
                        && after.role == role
                });
    }
    let before: std::collections::BTreeMap<_, _> =
        old.members.iter().map(|m| (&m.public_id, m)).collect();
    let after: std::collections::BTreeMap<_, _> =
        next.members.iter().map(|m| (&m.public_id, m)).collect();
    let changes: std::collections::BTreeSet<_> = before
        .keys()
        .chain(after.keys())
        .filter(|id| before.get(**id) != after.get(**id))
        .copied()
        .collect();
    if changes.len() != 1 {
        return !changes.is_empty()
            && owner
            && old.members.len() == next.members.len()
            && old
                .members
                .iter()
                .zip(&next.members)
                .all(|(before, after)| {
                    before.public_id == after.public_id
                        && before.role == after.role
                        && before.devices == after.devices
                        && before.passport_version == after.passport_version
                        && (before.grants ^ after.grants) & !INVITE == 0
                });
    }
    let target = *changes.first().expect("one changed member");
    match (before.get(target), after.get(target)) {
        (None, Some(added)) => {
            (owner || actor.grants & INVITE != 0)
                && added.role == "MEMBER"
                && added.grants & !INVITE == 0
        }
        (Some(removed), None) => {
            removed.role != "OWNER"
                && (target == &actor.public_id
                    || owner
                    || (removed.role == "MEMBER" && admin && actor.grants & (REMOVE | BAN) != 0))
        }
        (Some(before), Some(after))
            if before.devices != after.devices
                || before.passport_version != after.passport_version =>
        {
            false
        }
        (Some(before), Some(after)) => {
            before.role != "OWNER"
                && after.role != "OWNER"
                && (owner
                    || (admin
                        && target != &actor.public_id
                        && actor.grants & APPOINT != 0
                        && (before.grants | after.grants) & !actor.grants == 0))
        }
        _ => false,
    }
}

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
    fn a_new_signed_passport_rotates_the_group_without_owner_approval() {
        use crate::passport::{DeviceEntry, Passport, PassportBody};
        let master = HybridSigningKey::from_seeds(&[4; 32], &[5; 32]);
        let linked = HybridSigningKey::from_seeds(&[6; 32], &[7; 32]);
        let key = master.verifying_key();
        let owner = public_id_of(key);
        let old = Roster {
            group_id: "group-a".into(),
            owner_id: owner.clone(),
            epoch: 12,
            previous_digest: String::new(),
            delivery_devices: "ALL".into(),
            code_epoch: 0,
            encryption_mode: "PAIRWISE".into(),
            members: vec![Member {
                public_id: owner,
                role: "OWNER".into(),
                grants: 0,
                passport_version: 3,
                devices: vec![
                    Device {
                        device_id: hex::encode([1; 16]),
                        key: hex::encode(key.ed25519),
                        master: true,
                    },
                    Device {
                        device_id: hex::encode([2; 16]),
                        key: hex::encode(linked.verifying_key().ed25519),
                        master: false,
                    },
                ],
            }],
        };
        let passport = Passport::sign(
            PassportBody {
                version: 4,
                created_at: 4,
                master: key.clone(),
                encrypted_profile: Vec::new(),
                prekey: crypto::kem::generate_keypair().public_key().clone(),
                devices: vec![
                    DeviceEntry {
                        device_id: [1; 16],
                        key: key.clone(),
                        added_at: 1,
                        revoked: false,
                    },
                    DeviceEntry {
                        device_id: [2; 16],
                        key: linked.verifying_key().clone(),
                        added_at: 2,
                        revoked: true,
                    },
                ],
            },
            &master,
        )
        .unwrap();
        let bytes = serde_json::to_vec(&old).unwrap();
        let mut proof = PassportTransition {
            previous_digest: hex::encode(Sha256::digest(&bytes)),
            passport: STANDARD.encode(passport.to_bytes()),
        };
        let (next, encoded) = verify_passport_transition(&bytes, &proof).unwrap();
        assert_eq!(next.epoch, 13);
        assert_eq!(next.members[0].devices.len(), 1);
        assert_eq!(next.members[0].passport_version, 4);
        proof.previous_digest = hex::encode(Sha256::digest(encoded));
        assert!(verify_passport_transition(&serde_json::to_vec(&next).unwrap(), &proof).is_err());
    }

    #[test]
    fn trusted_invite_admits_the_intended_new_account_at_one_epoch() {
        use crate::passport::{DeviceEntry, Passport, PassportBody};
        use crypto::sign::sign_ed25519_raw;

        let issuer_seed = [20; 32];
        let issuer = HybridSigningKey::from_seeds(&issuer_seed, &[21; 32]);
        let owner_id = public_id_of(issuer.verifying_key());
        let device_id = hex::encode([1; 16]);
        let group_id = "group-invite";
        let old = Roster {
            group_id: group_id.into(),
            owner_id: owner_id.clone(),
            epoch: 12,
            previous_digest: String::new(),
            delivery_devices: "ALL".into(),
            encryption_mode: "PAIRWISE".into(),
            code_epoch: 12,
            members: vec![Member {
                public_id: owner_id.clone(),
                role: "OWNER".into(),
                grants: 0,
                passport_version: 1,
                devices: vec![Device {
                    device_id: device_id.clone(),
                    key: hex::encode(issuer.verifying_key().ed25519),
                    master: true,
                }],
            }],
        };
        let previous = serde_json::to_vec(&old).unwrap();
        let digest = hex::encode(Sha256::digest(&previous));

        let bearer_seed = [26; 32];
        let bearer = HybridSigningKey::from_seeds(&bearer_seed, &[27; 32]);
        let bearer_key = hex::encode(bearer.verifying_key().ed25519);
        let code = "c".repeat(24);
        let grant_message = format!(
            "ANONGRAM_GROUP_INVITE_V1|{group_id}|{code}|{owner_id}|{device_id}|{owner_id}|12|{digest}|{bearer_key}"
        );
        let grant = InviteGrant {
            code: code.clone(),
            issuer_id: owner_id.clone(),
            device_id,
            owner_id,
            anchor_epoch: 12,
            anchor_digest: digest.clone(),
            bearer_key,
            signature: hex::encode(sign_ed25519_raw(&issuer_seed, grant_message.as_bytes())),
        };

        let newcomer = HybridSigningKey::from_seeds(&[22; 32], &[23; 32]);
        let newcomer_key = newcomer.verifying_key();
        let newcomer_id = public_id_of(newcomer_key);
        let passport = Passport::sign(
            PassportBody {
                version: 1,
                created_at: 1,
                master: newcomer_key.clone(),
                encrypted_profile: Vec::new(),
                prekey: crypto::kem::generate_keypair().public_key().clone(),
                devices: vec![DeviceEntry {
                    device_id: [2; 16],
                    key: newcomer_key.clone(),
                    added_at: 1,
                    revoked: false,
                }],
            },
            &newcomer,
        )
        .unwrap()
        .to_bytes();
        let passport_digest = hex::encode(Sha256::digest(&passport));
        let join_message = format!(
            "ANONGRAM_GROUP_INVITE_JOIN_V1|{group_id}|{code}|{digest}|{newcomer_id}|{passport_digest}"
        );
        let mut proof = InviteTransition {
            claim: InviteClaim {
                grant,
                previous_digest: digest,
                signature: hex::encode(sign_ed25519_raw(&bearer_seed, join_message.as_bytes())),
            },
            passport: STANDARD.encode(passport),
            grants: 0,
        };
        let (next, bytes) = verify_invite_transition(&previous, &proof).unwrap();
        assert_eq!(next.epoch, old.epoch + 1);
        assert_eq!(next.code_epoch, old.code_epoch);
        assert_eq!(next.members.len(), 2);
        assert!(next
            .members
            .iter()
            .any(|member| member.public_id == newcomer_id && member.role == "MEMBER"));
        assert!(verify_invite_transition(&bytes, &proof).is_err());
        proof.claim.grant.code = "d".repeat(24);
        assert!(verify_invite_transition(&previous, &proof).is_err());
    }

    #[test]
    fn signed_membership_changes_link_four_epochs() {
        let seed = [8; 32];
        let key = HybridSigningKey::from_seeds(&seed, &[9; 32]);
        let owner = public_id_of(key.verifying_key());
        let device = "0".repeat(32);
        let mut first = Roster {
            group_id: "group-a".into(),
            owner_id: owner.clone(),
            epoch: 6,
            previous_digest: String::new(),
            encryption_mode: "PAIRWISE".into(),
            delivery_devices: "MASTER_ONLY".into(),
            code_epoch: 0,
            members: vec![Member {
                public_id: owner.clone(),
                role: "OWNER".into(),
                grants: 0,
                passport_version: 1,
                devices: vec![Device {
                    device_id: device.clone(),
                    key: hex::encode(key.verifying_key().ed25519),
                    master: true,
                }],
            }],
        };
        let member = Member {
            public_id: "1".repeat(64),
            role: "MEMBER".into(),
            grants: INVITE,
            passport_version: 1,
            devices: Vec::new(),
        };
        let mut raw = serde_json::to_vec(&first).unwrap();
        let initial = raw.clone();
        for added in [true, false, true] {
            first.epoch += 1;
            first.previous_digest = hex::encode(Sha256::digest(&raw));
            if added {
                first.members.push(member.clone());
            } else {
                first.members.retain(|m| m.public_id != member.public_id);
            }
            first.members.sort_by(|a, b| a.public_id.cmp(&b.public_id));
            let body = STANDARD.encode(serde_json::to_vec(&first).unwrap());
            let message = format!("ANONGRAM_GROUP_TRANSITION_V1|group-a|{owner}|{device}|{body}");
            let proof = Transition {
                actor_id: owner.clone(),
                device_id: device.clone(),
                body,
                signature: STANDARD
                    .encode(crypto::sign::sign_ed25519_raw(&seed, message.as_bytes())),
            };
            let (verified, next) = verify_transition(&raw, &proof).unwrap();
            assert_eq!(verified.epoch, first.epoch);
            if first.epoch > 7 {
                assert!(verify_transition(&initial, &proof).is_err());
            }
            raw = next;
        }
        assert_eq!(first.epoch, 9);
    }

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
