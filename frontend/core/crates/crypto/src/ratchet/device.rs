//! One persisted Double Ratchet per device pair and handshake. Only SQLCipher
//! receives the private state. A packet carries the public bootstrap until reply.
use super::*;
use crate::{kem, sign};
use sha2::Digest;
const KEM: usize = 1600;
const LABEL: &[u8] = b"anongram/dr/device/v1";
type Secret = Zeroizing<Vec<u8>>;
fn take<const N: usize>(src: &mut &[u8]) -> Option<[u8; N]> {
    let (head, tail) = src.split_at_checked(N)?;
    *src = tail;
    head.try_into().ok()
}
fn number(src: &mut &[u8]) -> Option<u32> {
    Some(u32::from_be_bytes(take(src)?))
}
struct Session {
    id: [u8; 32],
    init: Vec<u8>,
    r: DoubleRatchet,
}
impl Session {
    fn store(&self) -> Secret {
        let r = &self.r;
        let mut b = Zeroizing::new(Vec::with_capacity(
            256 + self.init.len() + 68 * r.skipped.len(),
        ));
        b.extend(self.id);
        b.push(u8::from(!self.init.is_empty()));
        b.extend(&self.init);
        b.extend_from_slice(&r.root_key);
        b.extend_from_slice(r.local_dh_secret.as_bytes());
        b.extend(r.remote_dh_public.expect("initialized session"));
        b.extend_from_slice(&r.sending_chain_key);
        b.push(u8::from(r.receiving_chain_key.is_some()));
        if let Some(key) = &r.receiving_chain_key {
            b.extend_from_slice(key);
        }
        for x in [
            r.send_counter,
            r.recv_counter,
            r.previous_chain_length,
            r.skipped.len() as u32,
        ] {
            b.extend(x.to_be_bytes());
        }
        for (pk, n, k) in &r.skipped {
            b.extend(pk);
            b.extend(n.to_be_bytes());
            b.extend_from_slice(&**k);
        }
        b
    }
    fn load(mut b: &[u8]) -> Option<Self> {
        let id = take(&mut b)?;
        let init = match take::<1>(&mut b)?[0] {
            0 => vec![],
            1 => take::<KEM>(&mut b)?.to_vec(),
            _ => return None,
        };
        let root_key = take(&mut b)?;
        let local_dh_secret = StaticSecret::from(take::<32>(&mut b)?);
        let local_dh_public = XPublic::from(&local_dh_secret).to_bytes();
        let remote_dh_public = Some(take(&mut b)?);
        let sending_chain_key = take(&mut b)?;
        let receiving_chain_key = match take::<1>(&mut b)?[0] {
            0 => None,
            1 => Some(take(&mut b)?),
            _ => return None,
        };
        let send_counter = number(&mut b)?;
        let recv_counter = number(&mut b)?;
        let previous_chain_length = number(&mut b)?;
        let count = number(&mut b)?;
        if count > MAX_SKIP || b.len() != count as usize * 68 {
            return None;
        }
        let mut skipped = VecDeque::new();
        for _ in 0..count {
            skipped.push_back((
                take(&mut b)?,
                number(&mut b)?,
                Zeroizing::new(take(&mut b)?),
            ));
        }
        Some(Self {
            id,
            init,
            r: DoubleRatchet {
                root_key,
                local_dh_secret,
                local_dh_public,
                remote_dh_public,
                sending_chain_key,
                receiving_chain_key,
                send_counter,
                recv_counter,
                previous_chain_length,
                skipped,
            },
        })
    }
}
fn transcript(aad: &[u8], body: &[u8]) -> Vec<u8> {
    [LABEL, &Sha256::digest(aad)[..], body].concat()
}
/// Returns a staged state and packet. Persist only when the entire fan-out succeeds.
pub fn seal(
    state: &[u8],
    prekey: &[u8],
    seed: &[u8; 32],
    aad: &[u8],
    cek: &[u8],
) -> Option<(Secret, Secret)> {
    if cek.len() != 32 {
        return None;
    }
    let mut s = if state.is_empty() {
        let pk = kem::HybridPublicKey::from_bytes(prekey).ok()?;
        let (ct, ss) = kem::encapsulate(&pk).ok()?;
        let init = [&ct.x25519_ephemeral[..], &ct.mlkem].concat();
        if init.len() != KEM {
            return None;
        }
        Session {
            id: Sha256::digest(&init).into(),
            init,
            r: DoubleRatchet::new_initiator(*ss, pk.x25519).ok()?,
        }
    } else {
        Session::load(state)?
    };
    let mut out = Zeroizing::new(b"DR1".to_vec());
    out.extend(s.id);
    out.push(u8::from(!s.init.is_empty()));
    out.extend(&s.init);
    let m = s.r.ratchet_encrypt(cek, &transcript(aad, &out)).ok()?;
    out.extend(m.sender_dh_public);
    out.extend(m.previous_chain_length.to_be_bytes());
    out.extend(m.sequence_counter.to_be_bytes());
    out.extend(m.ciphertext);
    let signature = sign::sign_ed25519_raw(seed, &transcript(aad, &out));
    out.extend(signature);
    Some((s.store(), out))
}
pub fn open(
    state: &[u8],
    sk: &[u8],
    vk: &[u8; 32],
    aad: &[u8],
    packet: &[u8],
) -> Option<(Secret, Secret)> {
    if packet.len() < 100 || packet.len() > 2048 {
        return None;
    }
    let (body, sig) = packet.split_at(packet.len() - 64);
    sign::verify_ed25519_raw(vk, &transcript(aad, body), sig.try_into().ok()?).ok()?;
    let mut b = body.strip_prefix(b"DR1")?;
    let id = take::<32>(&mut b)?;
    let init = match take::<1>(&mut b)?[0] {
        0 => None,
        1 => Some(take::<KEM>(&mut b)?),
        _ => return None,
    };
    let mut s = if state.is_empty() {
        let ct = init?;
        if Sha256::digest(ct)[..] != id || sk.len() != 3200 {
            return None;
        }
        let kem_key = kem::HybridSecretKey::from_bytes(sk).ok()?;
        let ss = kem_key
            .decapsulate(&kem::HybridCiphertext {
                x25519_ephemeral: ct[..32].try_into().ok()?,
                mlkem: ct[32..].to_vec(),
            })
            .ok()?;
        let secret = StaticSecret::from(<[u8; 32]>::try_from(&sk[..32]).ok()?);
        Session {
            id,
            init: vec![],
            r: DoubleRatchet::new_responder(*ss, secret),
        }
    } else {
        Session::load(state)?
    };
    if s.id != id {
        return None;
    }
    let header = &body[..body.len() - b.len()];
    let m = RatchetMessage {
        sender_dh_public: take(&mut b)?,
        previous_chain_length: number(&mut b)?,
        sequence_counter: number(&mut b)?,
        ciphertext: b.to_vec(),
    };
    let key = Zeroizing::new(s.r.ratchet_decrypt(&m, &transcript(aad, header)).ok()?);
    if key.len() != 32 {
        return None;
    }
    s.init.clear();
    Some((s.store(), key))
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn restart_reorder_forgery_and_reply() {
        let sk = kem::generate_keypair();
        let pk = sk.public_key().to_bytes();
        let a = [3; 32];
        let b = [4; 32];
        let av = sign::HybridSigningKey::from_seeds(&a, &[5; 32])
            .verifying_key()
            .ed25519;
        let bv = sign::HybridSigningKey::from_seeds(&b, &[6; 32])
            .verifying_key()
            .ed25519;
        let (s0, p0) = seal(&[], &pk, &a, b"ab", &[7; 32]).unwrap();
        let (s1, p1) = seal(&s0, &[], &a, b"ab", &[8; 32]).unwrap();
        assert_ne!(p0, p1);
        assert!(open(&[], &sk.to_bytes(), &bv, b"ab", &p1).is_none());
        assert!(open(&[], &sk.to_bytes(), &av, b"other", &p1).is_none());
        let (r1, k) = open(&[], &sk.to_bytes(), &av, b"ab", &p1).unwrap();
        assert_eq!(k.as_slice(), &[8; 32]);
        let (r2, reply) = seal(&r1, &[], &b, b"ba", &[9; 32]).unwrap();
        let (s2, k) = open(&s1, &[], &bv, b"ba", &reply).unwrap();
        assert_eq!(k.as_slice(), &[9; 32]);
        let (_, next) = seal(&s2, &[], &a, b"ab", &[10; 32]).unwrap();
        assert!(next.len() < 300);
        let (r3, _) = open(&r2, &[], &av, b"ab", &next).unwrap();
        let (r4, k) = open(&r3, &[], &av, b"ab", &p0).unwrap();
        assert_eq!(k.as_slice(), &[7; 32]);
        assert!(open(&r4, &sk.to_bytes(), &av, b"ab", &p0).is_none());
        for i in 0..r4.len() {
            assert!(Session::load(&r4[..i]).is_none());
        }
    }
}

#[cfg(test)]
mod stress {
    use super::*;

    #[test]
    fn ten_thousand_messages_across_two_independent_device_pairs() {
        let mut pairs = Vec::new();
        for n in 1..=2 {
            let secret = StaticSecret::random_from_rng(OsRng);
            let public = XPublic::from(&secret).to_bytes();
            let mut a = DoubleRatchet::new_initiator([n; 32], public).unwrap();
            let mut b = DoubleRatchet::new_responder([n; 32], secret);
            let initial = a.ratchet_encrypt(b"hello", b"device").unwrap();
            b.ratchet_decrypt(&initial, b"device").unwrap();
            pairs.push((a, b));
        }
        for n in 0..10000u32 {
            let index = (n % 2) as usize;
            let (a, b) = &mut pairs[index];
            let (tx, rx) = if n / 100 % 2 == 0 { (a, b) } else { (b, a) };
            let packet = tx.ratchet_encrypt(&n.to_be_bytes(), b"device").unwrap();
            assert_eq!(
                rx.ratchet_decrypt(&packet, b"device").unwrap(),
                n.to_be_bytes()
            );
            assert!(rx.ratchet_decrypt(&packet, b"device").is_err());
            if n % 127 == 0 {
                assert!(pairs[1 - index]
                    .1
                    .ratchet_decrypt(&packet, b"device")
                    .is_err());
            }
        }
    }
}
