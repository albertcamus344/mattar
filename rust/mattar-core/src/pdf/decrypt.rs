//! Standard Security Handler decryption (ISO 32000-1 §7.6.3 & ISO 32000-2 §7.6.4)
//! for encrypted PDFs that open with an empty user password (`""`).
//!
//! Pure, safe Rust with zero external crypto dependencies:
//! - MD5 (RFC 1321), RC4, SHA-256 / SHA-384 / SHA-512 (FIPS 180-4),
//!   AES-128 / AES-256 CBC decrypt (FIPS 197).
//! - V1 / R2 (40-bit RC4), V2 / R2-R3 (40..128-bit RC4),
//!   V4 / R4 (crypt filters: `Identity`, `V2`/RC4, `AESV2`/AES-128-CBC),
//!   V5 / R5 & R6 (crypt filter `AESV3`/AES-256-CBC with Algorithm 2.A / 2.B).
//!
//! PDFs requiring a non-empty user password are rejected cleanly so callers can
//! keep them read-only.

use std::borrow::Cow;
use std::collections::BTreeMap;

use super::cos::CosValue;
use crate::PdfError;
use crate::PdfResult;

/// ISO 32000-1 §7.6.3.3 password padding string (32 bytes).
const PASSWORD_PADDING: [u8; 32] = [
    0x28, 0xBF, 0x4E, 0x5E, 0x4E, 0x75, 0x8A, 0x41, 0x64, 0x00, 0x4E, 0x56, 0xFF, 0xFA, 0x01, 0x08,
    0x2E, 0x2E, 0x00, 0xB6, 0xD0, 0x68, 0x3E, 0x80, 0x2F, 0x0C, 0xA9, 0xFE, 0x64, 0x53, 0x69, 0x7A,
];

/// Upper bound on Algorithm 2.B iterations (ISO 32000-2 §7.6.4.3.4) to guard against DoS inputs.
const MAX_R6_ITERATIONS: usize = 4_096;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum CryptCipher {
    Identity,
    Rc4,
    Aes128,
    Aes256,
}

#[derive(Debug, Clone)]
pub(crate) struct PdfDecryptor {
    file_key: Vec<u8>,
    aes256_rks: Option<[[u8; 16]; 15]>,
    encrypt_obj_num: Option<u32>,
    encrypt_metadata: bool,
    stream_filter: CryptCipher,
    string_filter: CryptCipher,
    named_filters: BTreeMap<String, CryptCipher>,
}

impl PdfDecryptor {
    /// Attempts to initialize a decryptor using the empty user password (`""`).
    /// Returns `Ok(Some(_))` if the empty password authenticates, `Ok(None)` if the
    /// document requires a non-empty password or uses an unsupported security handler.
    pub(crate) fn try_empty_password(
        encrypt_dict: &BTreeMap<String, CosValue>,
        file_id: Option<&[u8]>,
        encrypt_obj_num: Option<u32>,
    ) -> PdfResult<Option<Self>> {
        if encrypt_dict.get("Filter").and_then(|v| v.as_name()) != Some("Standard") {
            return Ok(None);
        }
        let v = encrypt_dict.get("V").and_then(|v| v.as_int()).unwrap_or(0);
        let r = encrypt_dict.get("R").and_then(|v| v.as_int()).unwrap_or(0);
        let encrypt_metadata = encrypt_dict
            .get("EncryptMetadata")
            .and_then(|v| match v {
                CosValue::Bool(b) => Some(*b),
                _ => None,
            })
            .unwrap_or(true);

        let (file_key, stream_filter, string_filter, named_filters) = match v {
            1 | 2 => {
                if !matches!(r, 2..=4) {
                    return Ok(None);
                }
                let Some(key) =
                    derive_legacy_empty_user_key(encrypt_dict, file_id, r, encrypt_metadata)
                else {
                    return Ok(None);
                };
                if v == 2 && r == 4 {
                    let (stm, str_f, named) = parse_crypt_filters(encrypt_dict, CryptCipher::Rc4);
                    (key, stm, str_f, named)
                } else {
                    (key, CryptCipher::Rc4, CryptCipher::Rc4, BTreeMap::new())
                }
            }
            4 => {
                if r != 4 {
                    return Ok(None);
                }
                let Some(key) =
                    derive_legacy_empty_user_key(encrypt_dict, file_id, r, encrypt_metadata)
                else {
                    return Ok(None);
                };
                let (stm, str_f, named) = parse_crypt_filters(encrypt_dict, CryptCipher::Identity);
                (key, stm, str_f, named)
            }
            5 => {
                if !matches!(r, 5 | 6) {
                    return Ok(None);
                }
                let Some(key) = derive_v5_empty_user_key(encrypt_dict, r) else {
                    return Ok(None);
                };
                let (stm, str_f, named) = parse_crypt_filters(encrypt_dict, CryptCipher::Aes256);
                (key, stm, str_f, named)
            }
            _ => return Ok(None),
        };

        let aes256_rks = (v == 5 && file_key.len() == 32).then(|| aes_key_expansion(&file_key).0);

        Ok(Some(Self {
            file_key,
            aes256_rks,
            encrypt_obj_num,
            encrypt_metadata,
            stream_filter,
            string_filter,
            named_filters,
        }))
    }

    pub(crate) fn encrypt_obj_num(&self) -> Option<u32> {
        self.encrypt_obj_num
    }

    pub(crate) fn encrypt_metadata(&self) -> bool {
        self.encrypt_metadata
    }

    pub(crate) fn resolve_filter(&self, name: &str) -> CryptCipher {
        if name == "Identity" {
            return CryptCipher::Identity;
        }
        self.named_filters
            .get(name)
            .copied()
            .unwrap_or(CryptCipher::Identity)
    }

    /// Decrypts a PDF string in place using `/StrF`.
    ///
    /// Falls back to leaving the original bytes untouched on malformed AES lengths because
    /// real-world PDFs occasionally contain unencrypted or truncated string literals under
    /// an encrypted catalog.
    pub(crate) fn decrypt_string_in_place(
        &self,
        data: &mut Vec<u8>,
        obj_num: u32,
        generation: u16,
    ) {
        if data.is_empty() || self.string_filter == CryptCipher::Identity {
            return;
        }
        if let Ok(Cow::Owned(plain)) =
            self.decrypt_with_cipher(data, obj_num, generation, self.string_filter)
        {
            *data = plain;
        }
    }

    pub(crate) fn decrypt_stream<'a>(
        &self,
        data: &'a [u8],
        obj_num: u32,
        generation: u16,
        crypt_filter_override: Option<&str>,
    ) -> PdfResult<Cow<'a, [u8]>> {
        let cipher = match crypt_filter_override {
            Some(name) => self.resolve_filter(name),
            None => self.stream_filter,
        };
        if data.is_empty() || cipher == CryptCipher::Identity {
            return Ok(Cow::Borrowed(data));
        }
        self.decrypt_with_cipher(data, obj_num, generation, cipher)
    }

    fn decrypt_with_cipher<'a>(
        &self,
        data: &'a [u8],
        obj_num: u32,
        generation: u16,
        cipher: CryptCipher,
    ) -> PdfResult<Cow<'a, [u8]>> {
        match cipher {
            CryptCipher::Identity => Ok(Cow::Borrowed(data)),
            CryptCipher::Rc4 => {
                let (key_buf, key_len) = object_key(&self.file_key, obj_num, generation, false);
                Ok(Cow::Owned(rc4(&key_buf[..key_len], data)))
            }
            CryptCipher::Aes128 => {
                if data.len() < 16 {
                    return Ok(Cow::Owned(Vec::new()));
                }
                let (key_buf, key_len) = object_key(&self.file_key, obj_num, generation, true);
                let iv = &data[..16];
                let ct = &data[16..];
                if ct.is_empty() {
                    return Ok(Cow::Owned(Vec::new()));
                }
                if !ct.len().is_multiple_of(16) {
                    return Err(PdfError::InvalidPdf(
                        "Invalid AES-128 encrypted stream length".into(),
                    ));
                }
                let mut plain = aes128_cbc_decrypt(&key_buf[..key_len], iv, ct)?;
                strip_pkcs7_padding(&mut plain);
                Ok(Cow::Owned(plain))
            }
            CryptCipher::Aes256 => {
                if data.len() < 16 {
                    return Ok(Cow::Owned(Vec::new()));
                }
                let iv = &data[..16];
                let ct = &data[16..];
                if ct.is_empty() {
                    return Ok(Cow::Owned(Vec::new()));
                }
                if !ct.len().is_multiple_of(16) {
                    return Err(PdfError::InvalidPdf(
                        "Invalid AES-256 encrypted stream length".into(),
                    ));
                }
                let mut plain = if let Some(ref rks) = self.aes256_rks {
                    aes_cbc_decrypt_with_rks(rks, 14, iv, ct)?
                } else {
                    aes256_cbc_decrypt(&self.file_key, iv, ct)?
                };
                strip_pkcs7_padding(&mut plain);
                Ok(Cow::Owned(plain))
            }
        }
    }
}

fn parse_crypt_filters(
    encrypt_dict: &BTreeMap<String, CosValue>,
    default_cipher: CryptCipher,
) -> (CryptCipher, CryptCipher, BTreeMap<String, CryptCipher>) {
    let mut named = BTreeMap::new();
    if let Some(CosValue::Dict(cf)) = encrypt_dict.get("CF") {
        for (name, val) in cf {
            if let Some(d) = val.as_dict() {
                let cipher = match d.get("CFM").and_then(|v| v.as_name()) {
                    Some("V2") => CryptCipher::Rc4,
                    Some("AESV2") => CryptCipher::Aes128,
                    Some("AESV3") => CryptCipher::Aes256,
                    _ => CryptCipher::Identity,
                };
                named.insert(name.clone(), cipher);
            }
        }
    }
    let resolve = |key: &str| -> CryptCipher {
        match encrypt_dict.get(key).and_then(|v| v.as_name()) {
            Some("Identity") => CryptCipher::Identity,
            Some(name) => named.get(name).copied().unwrap_or(default_cipher),
            None => CryptCipher::Identity,
        }
    };
    let stm = resolve("StmF");
    let str_f = resolve("StrF");
    (stm, str_f, named)
}

fn object_key(file_key: &[u8], obj_num: u32, generation: u16, is_aes: bool) -> ([u8; 16], usize) {
    let mut stack_buf = [0u8; 25];
    let mut heap_buf = Vec::new();
    let buf: &[u8] = if file_key.len() <= 16 {
        let mut len = file_key.len();
        stack_buf[..len].copy_from_slice(file_key);
        stack_buf[len..len + 3].copy_from_slice(&obj_num.to_le_bytes()[..3]);
        len += 3;
        stack_buf[len..len + 2].copy_from_slice(&generation.to_le_bytes()[..2]);
        len += 2;
        if is_aes {
            stack_buf[len..len + 4].copy_from_slice(b"sAlT");
            len += 4;
        }
        &stack_buf[..len]
    } else {
        heap_buf.reserve(file_key.len() + 9);
        heap_buf.extend_from_slice(file_key);
        heap_buf.extend_from_slice(&obj_num.to_le_bytes()[..3]);
        heap_buf.extend_from_slice(&generation.to_le_bytes()[..2]);
        if is_aes {
            heap_buf.extend_from_slice(b"sAlT");
        }
        &heap_buf
    };
    let digest = md5(buf);
    let out_len = (file_key.len() + 5).min(16);
    (digest, out_len)
}

fn derive_legacy_empty_user_key(
    encrypt_dict: &BTreeMap<String, CosValue>,
    file_id: Option<&[u8]>,
    r: i64,
    encrypt_metadata: bool,
) -> Option<Vec<u8>> {
    let o = encrypt_dict.get("O").and_then(|v| v.as_bytes())?;
    let u = encrypt_dict.get("U").and_then(|v| v.as_bytes())?;
    let p = encrypt_dict.get("P").and_then(|v| v.as_int())? as i32;
    let min_u_len = if r == 2 { 32 } else { 16 };
    if o.len() < 32 || u.len() < min_u_len {
        return None;
    }
    let v = encrypt_dict.get("V").and_then(|v| v.as_int()).unwrap_or(0);
    let length_bits = if v == 1 {
        40
    } else {
        encrypt_dict
            .get("Length")
            .and_then(|v| v.as_int())
            .unwrap_or(40)
            .clamp(40, 128)
    };
    let key_len = (length_bits as usize / 8).clamp(5, 16);

    // ISO 32000-1 §7.6.3.3 Algorithm 2: Computing an encryption key.
    let mut hasher = Vec::with_capacity(32 + 32 + 4 + file_id.map_or(0, |id| id.len()) + 4);
    hasher.extend_from_slice(&PASSWORD_PADDING);
    hasher.extend_from_slice(&o[..32]);
    hasher.extend_from_slice(&p.to_le_bytes());
    if let Some(id) = file_id {
        hasher.extend_from_slice(id);
    }
    if r >= 4 && !encrypt_metadata {
        hasher.extend_from_slice(&[0xFF, 0xFF, 0xFF, 0xFF]);
    }
    let mut digest = md5(&hasher);
    if r >= 3 {
        for _ in 0..50 {
            digest = md5(&digest[..key_len]);
        }
    }
    let file_key = digest[..key_len].to_vec();

    // Verify against /U (Algorithm 4 for R=2, Algorithm 5 for R>=3).
    if r == 2 {
        let computed = rc4(&file_key, &PASSWORD_PADDING);
        if u.get(..32) == Some(computed.as_slice()) {
            return Some(file_key);
        }
    } else {
        let mut buf = Vec::with_capacity(32 + file_id.map_or(0, |id| id.len()));
        buf.extend_from_slice(&PASSWORD_PADDING);
        if let Some(id) = file_id {
            buf.extend_from_slice(id);
        }
        let mut val = rc4(&file_key, &md5(&buf));
        let mut round_key = vec![0u8; key_len];
        for iter in 1u8..=19 {
            for (dst, &k) in round_key.iter_mut().zip(&file_key) {
                *dst = k ^ iter;
            }
            val = rc4(&round_key, &val);
        }
        if u.get(..16) == Some(val.as_slice()) {
            return Some(file_key);
        }
    }
    None
}

fn derive_v5_empty_user_key(encrypt_dict: &BTreeMap<String, CosValue>, r: i64) -> Option<Vec<u8>> {
    let u = encrypt_dict.get("U").and_then(|v| v.as_bytes())?;
    let ue = encrypt_dict.get("UE").and_then(|v| v.as_bytes())?;
    if u.len() < 48 || ue.len() < 32 {
        return None;
    }
    let validation_salt = &u[32..40];
    let key_salt = &u[40..48];

    let check_hash = if r == 5 {
        sha256(validation_salt).to_vec()
    } else {
        alg_2b_hash(b"", validation_salt, b"")
    };
    if check_hash.as_slice() != &u[..32] {
        return None;
    }

    let intermediate_key = if r == 5 {
        sha256(key_salt).to_vec()
    } else {
        alg_2b_hash(b"", key_salt, b"")
    };
    if intermediate_key.len() < 32 {
        return None;
    }
    let zero_iv = [0u8; 16];
    let file_key = aes256_cbc_decrypt(&intermediate_key[..32], &zero_iv, &ue[..32]).ok()?;
    if file_key.len() == 32 {
        Some(file_key)
    } else {
        None
    }
}

/// ISO 32000-2 §7.6.4.3.4 Algorithm 2.B (hardened hash for R=6).
fn alg_2b_hash(password: &[u8], salt: &[u8], user_key: &[u8]) -> Vec<u8> {
    let mut initial = Vec::with_capacity(password.len() + salt.len() + user_key.len());
    initial.extend_from_slice(password);
    initial.extend_from_slice(salt);
    initial.extend_from_slice(user_key);
    let initial_hash = sha256(&initial);
    let mut k_buf = [0u8; 64];
    k_buf[..32].copy_from_slice(&initial_hash);
    let mut k_len = 32usize;

    let mut k1_once = Vec::with_capacity(password.len() + 64 + user_key.len());
    let mut k1 = Vec::with_capacity((password.len() + 64 + user_key.len()) * 64);
    let mut e = Vec::with_capacity((password.len() + 64 + user_key.len()) * 64);

    let mut round = 0usize;
    loop {
        k1_once.clear();
        k1_once.extend_from_slice(password);
        k1_once.extend_from_slice(&k_buf[..k_len]);
        k1_once.extend_from_slice(user_key);
        k1.clear();
        for _ in 0..64 {
            k1.extend_from_slice(&k1_once);
        }
        aes128_cbc_encrypt_into(&k_buf[..16], &k_buf[16..32], &k1, &mut e);
        let rem = e.get(..16).map_or(0usize, |first16| {
            first16
                .iter()
                .fold(0usize, |acc, &b| (acc * 256 + usize::from(b)) % 3)
        });
        match rem {
            0 => {
                let d = sha256(&e);
                k_buf[..32].copy_from_slice(&d);
                k_len = 32;
            }
            1 => {
                let d = sha384(&e);
                k_buf[..48].copy_from_slice(&d);
                k_len = 48;
            }
            _ => {
                let d = sha512(&e);
                k_buf.copy_from_slice(&d);
                k_len = 64;
            }
        }
        round += 1;
        let last = e.last().copied().unwrap_or(0) as usize;
        if (round >= 64 && last <= round - 32) || round >= MAX_R6_ITERATIONS {
            break;
        }
    }
    k_buf[..32].to_vec()
}

fn strip_pkcs7_padding(plain: &mut Vec<u8>) {
    let Some(&pad) = plain.last() else {
        return;
    };
    let pad_len = pad as usize;
    if pad_len == 0 || pad_len > 16 || pad_len > plain.len() {
        return;
    }
    if plain[plain.len() - pad_len..].iter().all(|&b| b == pad) {
        plain.truncate(plain.len() - pad_len);
    }
}

// ---------------------------------------------------------------------------
// RC4
// ---------------------------------------------------------------------------

fn rc4(key: &[u8], data: &[u8]) -> Vec<u8> {
    if key.is_empty() {
        return data.to_vec();
    }
    let mut s = [0u8; 256];
    for (i, slot) in s.iter_mut().enumerate() {
        *slot = i as u8;
    }
    let mut j: u8 = 0;
    for i in 0..256 {
        j = j.wrapping_add(s[i]).wrapping_add(key[i % key.len()]);
        s.swap(i, j as usize);
    }
    let mut i: u8 = 0;
    let mut j: u8 = 0;
    let mut out = Vec::with_capacity(data.len());
    for &b in data {
        i = i.wrapping_add(1);
        j = j.wrapping_add(s[i as usize]);
        s.swap(i as usize, j as usize);
        let k = s[s[i as usize].wrapping_add(s[j as usize]) as usize];
        out.push(b ^ k);
    }
    out
}

// ---------------------------------------------------------------------------
// MD5 (RFC 1321)
// ---------------------------------------------------------------------------

const MD5_S: [u32; 64] = [
    7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9,
    14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15,
    21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
];

const MD5_K: [u32; 64] = [
    0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
    0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
    0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
    0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
    0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
    0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
    0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
    0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391,
];

fn md5(data: &[u8]) -> [u8; 16] {
    let mut a0: u32 = 0x67452301;
    let mut b0: u32 = 0xefcdab89;
    let mut c0: u32 = 0x98badcfe;
    let mut d0: u32 = 0x10325476;

    let bit_len = (data.len() as u64).wrapping_mul(8);
    let (full_chunks, rem) = data.as_chunks::<64>();
    let mut tail = [0u8; 128];
    tail[..rem.len()].copy_from_slice(rem);
    tail[rem.len()] = 0x80;
    let tail_len = if rem.len() + 9 <= 64 { 64 } else { 128 };
    tail[tail_len - 8..tail_len].copy_from_slice(&bit_len.to_le_bytes());

    for chunk in full_chunks
        .iter()
        .chain(tail[..tail_len].as_chunks::<64>().0.iter())
    {
        let mut m = [0u32; 16];
        for (slot, word) in m.iter_mut().zip(chunk.as_chunks::<4>().0) {
            *slot = u32::from_le_bytes(*word);
        }
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (f, g) = match i {
                0..=15 => ((b & c) | (!b & d), i),
                16..=31 => ((d & b) | (!d & c), (5 * i + 1) % 16),
                32..=47 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | !d), (7 * i) % 16),
            };
            let tmp = f.wrapping_add(a).wrapping_add(MD5_K[i]).wrapping_add(m[g]);
            a = d;
            d = c;
            c = b;
            b = b.wrapping_add(tmp.rotate_left(MD5_S[i]));
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }

    let mut out = [0u8; 16];
    out[0..4].copy_from_slice(&a0.to_le_bytes());
    out[4..8].copy_from_slice(&b0.to_le_bytes());
    out[8..12].copy_from_slice(&c0.to_le_bytes());
    out[12..16].copy_from_slice(&d0.to_le_bytes());
    out
}

// ---------------------------------------------------------------------------
// SHA-256 (FIPS 180-4)
// ---------------------------------------------------------------------------

const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

fn sha256(data: &[u8]) -> [u8; 32] {
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab,
        0x5be0cd19,
    ];
    let bit_len = (data.len() as u64).wrapping_mul(8);
    let (full_chunks, rem) = data.as_chunks::<64>();
    let mut tail = [0u8; 128];
    tail[..rem.len()].copy_from_slice(rem);
    tail[rem.len()] = 0x80;
    let tail_len = if rem.len() + 9 <= 64 { 64 } else { 128 };
    tail[tail_len - 8..tail_len].copy_from_slice(&bit_len.to_be_bytes());

    let mut w = [0u32; 64];
    for chunk in full_chunks
        .iter()
        .chain(tail[..tail_len].as_chunks::<64>().0.iter())
    {
        for (slot, word) in w[..16].iter_mut().zip(chunk.as_chunks::<4>().0) {
            *slot = u32::from_be_bytes(*word);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ (!e & g);
            let t1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(SHA256_K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }
        let next = [a, b, c, d, e, f, g, hh];
        for (slot, add) in h.iter_mut().zip(next) {
            *slot = slot.wrapping_add(add);
        }
    }

    let mut out = [0u8; 32];
    for (slot, word) in out.as_chunks_mut::<4>().0.iter_mut().zip(h) {
        slot.copy_from_slice(&word.to_be_bytes());
    }
    out
}

// ---------------------------------------------------------------------------
// SHA-384 / SHA-512 (FIPS 180-4)
// ---------------------------------------------------------------------------

const SHA512_K: [u64; 80] = [
    0x428a2f98d728ae22,
    0x7137449123ef65cd,
    0xb5c0fbcfec4d3b2f,
    0xe9b5dba58189dbbc,
    0x3956c25bf348b538,
    0x59f111f1b605d019,
    0x923f82a4af194f9b,
    0xab1c5ed5da6d8118,
    0xd807aa98a3030242,
    0x12835b0145706fbe,
    0x243185be4ee4b28c,
    0x550c7dc3d5ffb4e2,
    0x72be5d74f27b896f,
    0x80deb1fe3b1696b1,
    0x9bdc06a725c71235,
    0xc19bf174cf692694,
    0xe49b69c19ef14ad2,
    0xefbe4786384f25e3,
    0x0fc19dc68b8cd5b5,
    0x240ca1cc77ac9c65,
    0x2de92c6f592b0275,
    0x4a7484aa6ea6e483,
    0x5cb0a9dcbd41fbd4,
    0x76f988da831153b5,
    0x983e5152ee66dfab,
    0xa831c66d2db43210,
    0xb00327c898fb213f,
    0xbf597fc7beef0ee4,
    0xc6e00bf33da88fc2,
    0xd5a79147930aa725,
    0x06ca6351e003826f,
    0x142929670a0e6e70,
    0x27b70a8546d22ffc,
    0x2e1b21385c26c926,
    0x4d2c6dfc5ac42aed,
    0x53380d139d95b3df,
    0x650a73548baf63de,
    0x766a0abb3c77b2a8,
    0x81c2c92e47edaee6,
    0x92722c851482353b,
    0xa2bfe8a14cf10364,
    0xa81a664bbc423001,
    0xc24b8b70d0f89791,
    0xc76c51a30654be30,
    0xd192e819d6ef5218,
    0xd69906245565a910,
    0xf40e35855771202a,
    0x106aa07032bbd1b8,
    0x19a4c116b8d2d0c8,
    0x1e376c085141ab53,
    0x2748774cdf8eeb99,
    0x34b0bcb5e19b48a8,
    0x391c0cb3c5c95a63,
    0x4ed8aa4ae3418acb,
    0x5b9cca4f7763e373,
    0x682e6ff3d6b2b8a3,
    0x748f82ee5defb2fc,
    0x78a5636f43172f60,
    0x84c87814a1f0ab72,
    0x8cc702081a6439ec,
    0x90befffa23631e28,
    0xa4506cebde82bde9,
    0xbef9a3f7b2c67915,
    0xc67178f2e372532b,
    0xca273eceea26619c,
    0xd186b8c721c0c207,
    0xeada7dd6cde0eb1e,
    0xf57d4f7fee6ed178,
    0x06f067aa72176fba,
    0x0a637dc5a2c898a6,
    0x113f9804bef90dae,
    0x1b710b35131c471b,
    0x28db77f523047d84,
    0x32caab7b40c72493,
    0x3c9ebe0a15c9bebc,
    0x431d67c49c100d4c,
    0x4cc5d4becb3e42b6,
    0x597f299cfc657e2a,
    0x5fcb6fab3ad6faec,
    0x6c44198c4a475817,
];

fn sha512_core(data: &[u8], mut h: [u64; 8]) -> [u64; 8] {
    let bit_len = (data.len() as u128).wrapping_mul(8);
    let (full_chunks, rem) = data.as_chunks::<128>();
    let mut tail = [0u8; 256];
    tail[..rem.len()].copy_from_slice(rem);
    tail[rem.len()] = 0x80;
    let tail_len = if rem.len() + 17 <= 128 { 128 } else { 256 };
    tail[tail_len - 16..tail_len].copy_from_slice(&bit_len.to_be_bytes());

    let mut w = [0u64; 80];
    for chunk in full_chunks
        .iter()
        .chain(tail[..tail_len].as_chunks::<128>().0.iter())
    {
        for (slot, word) in w[..16].iter_mut().zip(chunk.as_chunks::<8>().0) {
            *slot = u64::from_be_bytes(*word);
        }
        for i in 16..80 {
            let s0 = w[i - 15].rotate_right(1) ^ w[i - 15].rotate_right(8) ^ (w[i - 15] >> 7);
            let s1 = w[i - 2].rotate_right(19) ^ w[i - 2].rotate_right(61) ^ (w[i - 2] >> 6);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..80 {
            let s1 = e.rotate_right(14) ^ e.rotate_right(18) ^ e.rotate_right(41);
            let ch = (e & f) ^ (!e & g);
            let t1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(SHA512_K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(28) ^ a.rotate_right(34) ^ a.rotate_right(39);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }
        let next = [a, b, c, d, e, f, g, hh];
        for (slot, add) in h.iter_mut().zip(next) {
            *slot = slot.wrapping_add(add);
        }
    }
    h
}

fn sha384(data: &[u8]) -> [u8; 48] {
    let h = sha512_core(
        data,
        [
            0xcbbb9d5dc1059ed8,
            0x629a292a367cd507,
            0x9159015a3070dd17,
            0x152fecd8f70e5939,
            0x67332667ffc00b31,
            0x8eb44a8768581511,
            0xdb0c2e0d64f98fa7,
            0x47b5481dbefa4fa4,
        ],
    );
    let mut out = [0u8; 48];
    for (slot, word) in out.as_chunks_mut::<8>().0.iter_mut().zip(&h[..6]) {
        slot.copy_from_slice(&word.to_be_bytes());
    }
    out
}

fn sha512(data: &[u8]) -> [u8; 64] {
    let h = sha512_core(
        data,
        [
            0x6a09e667f3bcc908,
            0xbb67ae8584caa73b,
            0x3c6ef372fe94f82b,
            0xa54ff53a5f1d36f1,
            0x510e527fade682d1,
            0x9b05688c2b3e6c1f,
            0x1f83d9abfb41bd6b,
            0x5be0cd19137e2179,
        ],
    );
    let mut out = [0u8; 64];
    for (slot, word) in out.as_chunks_mut::<8>().0.iter_mut().zip(h) {
        slot.copy_from_slice(&word.to_be_bytes());
    }
    out
}

// ---------------------------------------------------------------------------
// AES-128 & AES-256 (FIPS 197)
// ---------------------------------------------------------------------------

const AES_SBOX: [u8; 256] = [
    0x63, 0x7c, 0x77, 0x7b, 0xf2, 0x6b, 0x6f, 0xc5, 0x30, 0x01, 0x67, 0x2b, 0xfe, 0xd7, 0xab, 0x76,
    0xca, 0x82, 0xc9, 0x7d, 0xfa, 0x59, 0x47, 0xf0, 0xad, 0xd4, 0xa2, 0xaf, 0x9c, 0xa4, 0x72, 0xc0,
    0xb7, 0xfd, 0x93, 0x26, 0x36, 0x3f, 0xf7, 0xcc, 0x34, 0xa5, 0xe5, 0xf1, 0x71, 0xd8, 0x31, 0x15,
    0x04, 0xc7, 0x23, 0xc3, 0x18, 0x96, 0x05, 0x9a, 0x07, 0x12, 0x80, 0xe2, 0xeb, 0x27, 0xb2, 0x75,
    0x09, 0x83, 0x2c, 0x1a, 0x1b, 0x6e, 0x5a, 0xa0, 0x52, 0x3b, 0xd6, 0xb3, 0x29, 0xe3, 0x2f, 0x84,
    0x53, 0xd1, 0x00, 0xed, 0x20, 0xfc, 0xb1, 0x5b, 0x6a, 0xcb, 0xbe, 0x39, 0x4a, 0x4c, 0x58, 0xcf,
    0xd0, 0xef, 0xaa, 0xfb, 0x43, 0x4d, 0x33, 0x85, 0x45, 0xf9, 0x02, 0x7f, 0x50, 0x3c, 0x9f, 0xa8,
    0x51, 0xa3, 0x40, 0x8f, 0x92, 0x9d, 0x38, 0xf5, 0xbc, 0xb6, 0xda, 0x21, 0x10, 0xff, 0xf3, 0xd2,
    0xcd, 0x0c, 0x13, 0xec, 0x5f, 0x97, 0x44, 0x17, 0xc4, 0xa7, 0x7e, 0x3d, 0x64, 0x5d, 0x19, 0x73,
    0x60, 0x81, 0x4f, 0xdc, 0x22, 0x2a, 0x90, 0x88, 0x46, 0xee, 0xb8, 0x14, 0xde, 0x5e, 0x0b, 0xdb,
    0xe0, 0x32, 0x3a, 0x0a, 0x49, 0x06, 0x24, 0x5c, 0xc2, 0xd3, 0xac, 0x62, 0x91, 0x95, 0xe4, 0x79,
    0xe7, 0xc8, 0x37, 0x6d, 0x8d, 0xd5, 0x4e, 0xa9, 0x6c, 0x56, 0xf4, 0xea, 0x65, 0x7a, 0xae, 0x08,
    0xba, 0x78, 0x25, 0x2e, 0x1c, 0xa6, 0xb4, 0xc6, 0xe8, 0xdd, 0x74, 0x1f, 0x4b, 0xbd, 0x8b, 0x8a,
    0x70, 0x3e, 0xb5, 0x66, 0x48, 0x03, 0xf6, 0x0e, 0x61, 0x35, 0x57, 0xb9, 0x86, 0xc1, 0x1d, 0x9e,
    0xe1, 0xf8, 0x98, 0x11, 0x69, 0xd9, 0x8e, 0x94, 0x9b, 0x1e, 0x87, 0xe9, 0xce, 0x55, 0x28, 0xdf,
    0x8c, 0xa1, 0x89, 0x0d, 0xbf, 0xe6, 0x42, 0x68, 0x41, 0x99, 0x2d, 0x0f, 0xb0, 0x54, 0xbb, 0x16,
];

const AES_INV_SBOX: [u8; 256] = [
    0x52, 0x09, 0x6a, 0xd5, 0x30, 0x36, 0xa5, 0x38, 0xbf, 0x40, 0xa3, 0x9e, 0x81, 0xf3, 0xd7, 0xfb,
    0x7c, 0xe3, 0x39, 0x82, 0x9b, 0x2f, 0xff, 0x87, 0x34, 0x8e, 0x43, 0x44, 0xc4, 0xde, 0xe9, 0xcb,
    0x54, 0x7b, 0x94, 0x32, 0xa6, 0xc2, 0x23, 0x3d, 0xee, 0x4c, 0x95, 0x0b, 0x42, 0xfa, 0xc3, 0x4e,
    0x08, 0x2e, 0xa1, 0x66, 0x28, 0xd9, 0x24, 0xb2, 0x76, 0x5b, 0xa2, 0x49, 0x6d, 0x8b, 0xd1, 0x25,
    0x72, 0xf8, 0xf6, 0x64, 0x86, 0x68, 0x98, 0x16, 0xd4, 0xa4, 0x5c, 0xcc, 0x5d, 0x65, 0xb6, 0x92,
    0x6c, 0x70, 0x48, 0x50, 0xfd, 0xed, 0xb9, 0xda, 0x5e, 0x15, 0x46, 0x57, 0xa7, 0x8d, 0x9d, 0x84,
    0x90, 0xd8, 0xab, 0x00, 0x8c, 0xbc, 0xd3, 0x0a, 0xf7, 0xe4, 0x58, 0x05, 0xb8, 0xb3, 0x45, 0x06,
    0xd0, 0x2c, 0x1e, 0x8f, 0xca, 0x3f, 0x0f, 0x02, 0xc1, 0xaf, 0xbd, 0x03, 0x01, 0x13, 0x8a, 0x6b,
    0x3a, 0x91, 0x11, 0x41, 0x4f, 0x67, 0xdc, 0xea, 0x97, 0xf2, 0xcf, 0xce, 0xf0, 0xb4, 0xe6, 0x73,
    0x96, 0xac, 0x74, 0x22, 0xe7, 0xad, 0x35, 0x85, 0xe2, 0xf9, 0x37, 0xe8, 0x1c, 0x75, 0xdf, 0x6e,
    0x47, 0xf1, 0x1a, 0x71, 0x1d, 0x29, 0xc5, 0x89, 0x6f, 0xb7, 0x62, 0x0e, 0xaa, 0x18, 0xbe, 0x1b,
    0xfc, 0x56, 0x3e, 0x4b, 0xc6, 0xd2, 0x79, 0x20, 0x9a, 0xdb, 0xc0, 0xfe, 0x78, 0xcd, 0x5a, 0xf4,
    0x1f, 0xdd, 0xa8, 0x33, 0x88, 0x07, 0xc7, 0x31, 0xb1, 0x12, 0x10, 0x59, 0x27, 0x80, 0xec, 0x5f,
    0x60, 0x51, 0x7f, 0xa9, 0x19, 0xb5, 0x4a, 0x0d, 0x2d, 0xe5, 0x7a, 0x9f, 0x93, 0xc9, 0x9c, 0xef,
    0xa0, 0xe0, 0x3b, 0x4d, 0xae, 0x2a, 0xf5, 0xb0, 0xc8, 0xeb, 0xbb, 0x3c, 0x83, 0x53, 0x99, 0x61,
    0x17, 0x2b, 0x04, 0x7e, 0xba, 0x77, 0xd6, 0x26, 0xe1, 0x69, 0x14, 0x63, 0x55, 0x21, 0x0c, 0x7d,
];

const AES_RCON: [u8; 11] = [
    0x00, 0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1b, 0x36,
];

#[inline]
fn xtime(x: u8) -> u8 {
    (x << 1) ^ if x & 0x80 != 0 { 0x1b } else { 0 }
}

#[inline]
fn inv_mix_multiples(a: u8) -> (u8, u8, u8, u8) {
    let x2 = xtime(a);
    let x4 = xtime(x2);
    let x8 = xtime(x4);
    // (a*9, a*11, a*13, a*14) in GF(2^8)
    (x8 ^ a, x8 ^ x2 ^ a, x8 ^ x4 ^ a, x8 ^ x4 ^ x2)
}

fn aes_key_expansion(key: &[u8]) -> ([[u8; 16]; 15], usize) {
    let (nk, nr) = if key.len() == 32 { (8, 14) } else { (4, 10) };
    let total_words = 4 * (nr + 1);
    let mut w = [[0u8; 4]; 60];
    for (i, slot) in w.iter_mut().enumerate().take(nk) {
        let base = i * 4;
        *slot = [key[base], key[base + 1], key[base + 2], key[base + 3]];
    }
    for i in nk..total_words {
        let mut temp = w[i - 1];
        if i % nk == 0 {
            temp = [
                AES_SBOX[temp[1] as usize] ^ AES_RCON[i / nk],
                AES_SBOX[temp[2] as usize],
                AES_SBOX[temp[3] as usize],
                AES_SBOX[temp[0] as usize],
            ];
        } else if nk == 8 && i % nk == 4 {
            temp = [
                AES_SBOX[temp[0] as usize],
                AES_SBOX[temp[1] as usize],
                AES_SBOX[temp[2] as usize],
                AES_SBOX[temp[3] as usize],
            ];
        }
        let prev = w[i - nk];
        w[i] = [
            prev[0] ^ temp[0],
            prev[1] ^ temp[1],
            prev[2] ^ temp[2],
            prev[3] ^ temp[3],
        ];
    }
    let mut rks = [[0u8; 16]; 15];
    for (r, rk) in rks.iter_mut().enumerate().take(nr + 1) {
        let base = r * 4;
        for c in 0..4 {
            rk[c * 4..c * 4 + 4].copy_from_slice(&w[base + c]);
        }
    }
    (rks, nr)
}

fn aes_encrypt_block(block: &[u8; 16], rks: &[[u8; 16]], nr: usize) -> [u8; 16] {
    let mut s = *block;
    for i in 0..16 {
        s[i] ^= rks[0][i];
    }
    for rk in rks.iter().take(nr).skip(1) {
        for b in &mut s {
            *b = AES_SBOX[*b as usize];
        }
        // ShiftRows
        s = [
            s[0], s[5], s[10], s[15], s[4], s[9], s[14], s[3], s[8], s[13], s[2], s[7], s[12],
            s[1], s[6], s[11],
        ];
        // MixColumns
        for c in 0..4 {
            let i = c * 4;
            let (a0, a1, a2, a3) = (s[i], s[i + 1], s[i + 2], s[i + 3]);
            let t = a0 ^ a1 ^ a2 ^ a3;
            s[i] ^= t ^ xtime(a0 ^ a1);
            s[i + 1] ^= t ^ xtime(a1 ^ a2);
            s[i + 2] ^= t ^ xtime(a2 ^ a3);
            s[i + 3] ^= t ^ xtime(a3 ^ a0);
        }
        for i in 0..16 {
            s[i] ^= rk[i];
        }
    }
    for b in &mut s {
        *b = AES_SBOX[*b as usize];
    }
    s = [
        s[0], s[5], s[10], s[15], s[4], s[9], s[14], s[3], s[8], s[13], s[2], s[7], s[12], s[1],
        s[6], s[11],
    ];
    let rk = &rks[nr];
    for i in 0..16 {
        s[i] ^= rk[i];
    }
    s
}

fn aes_decrypt_block(block: &[u8; 16], rks: &[[u8; 16]], nr: usize) -> [u8; 16] {
    let mut s = *block;
    let rk = &rks[nr];
    for i in 0..16 {
        s[i] ^= rk[i];
    }
    for round in (1..nr).rev() {
        // InvShiftRows
        s = [
            s[0], s[13], s[10], s[7], s[4], s[1], s[14], s[11], s[8], s[5], s[2], s[15], s[12],
            s[9], s[6], s[3],
        ];
        for b in &mut s {
            *b = AES_INV_SBOX[*b as usize];
        }
        let rk = &rks[round];
        for i in 0..16 {
            s[i] ^= rk[i];
        }
        // InvMixColumns
        for c in 0..4 {
            let i = c * 4;
            let (a0_9, a0_11, a0_13, a0_14) = inv_mix_multiples(s[i]);
            let (a1_9, a1_11, a1_13, a1_14) = inv_mix_multiples(s[i + 1]);
            let (a2_9, a2_11, a2_13, a2_14) = inv_mix_multiples(s[i + 2]);
            let (a3_9, a3_11, a3_13, a3_14) = inv_mix_multiples(s[i + 3]);
            s[i] = a0_14 ^ a1_11 ^ a2_13 ^ a3_9;
            s[i + 1] = a0_9 ^ a1_14 ^ a2_11 ^ a3_13;
            s[i + 2] = a0_13 ^ a1_9 ^ a2_14 ^ a3_11;
            s[i + 3] = a0_11 ^ a1_13 ^ a2_9 ^ a3_14;
        }
    }
    s = [
        s[0], s[13], s[10], s[7], s[4], s[1], s[14], s[11], s[8], s[5], s[2], s[15], s[12], s[9],
        s[6], s[3],
    ];
    for b in &mut s {
        *b = AES_INV_SBOX[*b as usize];
    }
    let rk0 = &rks[0];
    for i in 0..16 {
        s[i] ^= rk0[i];
    }
    s
}

fn aes128_cbc_encrypt_into(key: &[u8], iv: &[u8], plain: &[u8], out: &mut Vec<u8>) {
    let (rks, nr) = aes_key_expansion(&key[..16]);
    let mut prev = [0u8; 16];
    prev.copy_from_slice(&iv[..16]);
    out.clear();
    out.reserve(plain.len());
    for chunk in plain.as_chunks::<16>().0 {
        let mut block = [0u8; 16];
        for i in 0..16 {
            block[i] = chunk[i] ^ prev[i];
        }
        let ct = aes_encrypt_block(&block, &rks, nr);
        out.extend_from_slice(&ct);
        prev = ct;
    }
}

fn aes_cbc_decrypt_with_rks(
    rks: &[[u8; 16]; 15],
    nr: usize,
    iv: &[u8],
    ct: &[u8],
) -> PdfResult<Vec<u8>> {
    if iv.len() < 16 || !ct.len().is_multiple_of(16) {
        return Err(PdfError::InvalidPdf(
            "Invalid AES-CBC input dimensions".into(),
        ));
    }
    let mut prev = [0u8; 16];
    prev.copy_from_slice(&iv[..16]);
    let mut out = Vec::with_capacity(ct.len());
    for chunk in ct.as_chunks::<16>().0 {
        let dec = aes_decrypt_block(chunk, rks, nr);
        let mut plain_block = [0u8; 16];
        for i in 0..16 {
            plain_block[i] = dec[i] ^ prev[i];
        }
        out.extend_from_slice(&plain_block);
        prev = *chunk;
    }
    Ok(out)
}

fn aes_cbc_decrypt(key: &[u8], iv: &[u8], ct: &[u8]) -> PdfResult<Vec<u8>> {
    if iv.len() < 16 || !ct.len().is_multiple_of(16) {
        return Err(PdfError::InvalidPdf(
            "Invalid AES-CBC input dimensions".into(),
        ));
    }
    let (rks, nr) = aes_key_expansion(key);
    aes_cbc_decrypt_with_rks(&rks, nr, iv, ct)
}

fn aes128_cbc_decrypt(key: &[u8], iv: &[u8], ct: &[u8]) -> PdfResult<Vec<u8>> {
    if key.len() < 16 {
        return Err(PdfError::InvalidPdf("Invalid AES-128 key length".into()));
    }
    aes_cbc_decrypt(&key[..16], iv, ct)
}

fn aes256_cbc_decrypt(key: &[u8], iv: &[u8], ct: &[u8]) -> PdfResult<Vec<u8>> {
    if key.len() < 32 {
        return Err(PdfError::InvalidPdf("Invalid AES-256 key length".into()));
    }
    aes_cbc_decrypt(&key[..32], iv, ct)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex(bytes: &[u8]) -> String {
        let mut s = String::with_capacity(bytes.len() * 2);
        for b in bytes {
            use std::fmt::Write;
            let _ = write!(s, "{b:02x}");
        }
        s
    }

    #[test]
    fn md5_matches_rfc1321_vectors() {
        assert_eq!(hex(&md5(b"")), "d41d8cd98f00b204e9800998ecf8427e");
        assert_eq!(hex(&md5(b"abc")), "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(
            hex(&md5(b"message digest")),
            "f96b697d7cb7938d525a2f31aaf161d0"
        );
    }

    #[test]
    fn sha2_matches_fips180_vectors() {
        assert_eq!(
            hex(&sha256(b"abc")),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
        assert_eq!(
            hex(&sha384(b"abc")),
            "cb00753f45a35e8bb5a03d699ac65007272c32ab0eded1631a8b605a43ff5bed8086072ba1e7cc2358baeca134c825a7"
        );
        assert_eq!(
            hex(&sha512(b"abc")),
            "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f"
        );
    }

    #[test]
    fn rc4_round_trips_and_matches_vector() {
        let ct = rc4(b"Key", b"Plaintext");
        assert_eq!(hex(&ct), "bbf316e8d940af0ad3");
        assert_eq!(rc4(b"Key", &ct), b"Plaintext");
    }

    #[test]
    fn aes_128_and_256_match_fips197_vectors() {
        // FIPS 197 Appendix B (AES-128)
        let key128 = [
            0x2b, 0x7e, 0x15, 0x16, 0x28, 0xae, 0xd2, 0xa6, 0xab, 0xf7, 0x15, 0x88, 0x09, 0xcf,
            0x4f, 0x3c,
        ];
        let pt = [
            0x32, 0x43, 0xf6, 0xa8, 0x88, 0x5a, 0x30, 0x8d, 0x31, 0x31, 0x98, 0xa2, 0xe0, 0x37,
            0x07, 0x34,
        ];
        let expected128 = [
            0x39, 0x25, 0x84, 0x1d, 0x02, 0xdc, 0x09, 0xfb, 0xdc, 0x11, 0x85, 0x97, 0x19, 0x6a,
            0x0b, 0x32,
        ];
        let (rks, nr) = aes_key_expansion(&key128);
        assert_eq!(aes_encrypt_block(&pt, &rks, nr), expected128);
        assert_eq!(aes_decrypt_block(&expected128, &rks, nr), pt);

        // FIPS 197 Appendix C.3 (AES-256)
        let key256: [u8; 32] = core::array::from_fn(|i| i as u8);
        let pt256 = [
            0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88, 0x99, 0xaa, 0xbb, 0xcc, 0xdd,
            0xee, 0xff,
        ];
        let expected256 = [
            0x8e, 0xa2, 0xb7, 0xca, 0x51, 0x67, 0x45, 0xbf, 0xea, 0xfc, 0x49, 0x90, 0x4b, 0x49,
            0x60, 0x89,
        ];
        let (rks256, nr256) = aes_key_expansion(&key256);
        assert_eq!(aes_encrypt_block(&pt256, &rks256, nr256), expected256);
        assert_eq!(aes_decrypt_block(&expected256, &rks256, nr256), pt256);
    }

    fn build_r2_encrypt_dict(u_bytes: Vec<u8>) -> BTreeMap<String, CosValue> {
        let mut dict = BTreeMap::new();
        dict.insert("Filter".into(), CosValue::Name("Standard".into()));
        dict.insert("V".into(), CosValue::Int(1));
        dict.insert("R".into(), CosValue::Int(2));
        dict.insert("P".into(), CosValue::Int(-4));
        dict.insert("O".into(), CosValue::Str(vec![0xAB; 32]));
        dict.insert("U".into(), CosValue::Str(u_bytes));
        dict
    }

    fn build_minimal_r2_encrypted_pdf(u_bytes: &[u8]) -> Vec<u8> {
        let o_hex = hex(&[0xAB; 32]);
        let u_hex = hex(u_bytes);
        let mut pdf = Vec::new();
        pdf.extend_from_slice(b"%PDF-1.4\n");
        let mut offsets = Vec::new();

        let objs = [
            "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".to_string(),
            "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n".to_string(),
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\nendobj\n"
                .to_string(),
            format!(
                "4 0 obj\n<< /Filter /Standard /V 1 /R 2 /P -4 /O <{o_hex}> /U <{u_hex}> >>\nendobj\n"
            ),
        ];

        for obj in &objs {
            offsets.push(pdf.len());
            pdf.extend_from_slice(obj.as_bytes());
        }

        let xref_offset = pdf.len();
        pdf.extend_from_slice(
            format!("xref\n0 {}\n0000000000 65535 f \n", objs.len() + 1).as_bytes(),
        );
        for off in &offsets {
            pdf.extend_from_slice(format!("{off:010} 00000 n \n").as_bytes());
        }
        pdf.extend_from_slice(
            format!(
                "trailer\n<< /Size {} /Root 1 0 R /Encrypt 4 0 R /ID [<00112233445566778899aabbccddeeff> <00112233445566778899aabbccddeeff>] >>\nstartxref\n{xref_offset}\n%%EOF\n",
                objs.len() + 1
            )
            .as_bytes(),
        );
        pdf
    }

    #[test]
    fn r2_short_u_entry_returns_none_without_panicking() {
        for u_len in [16usize, 31usize] {
            let dict = build_r2_encrypt_dict(vec![0x42; u_len]);
            let res = PdfDecryptor::try_empty_password(&dict, Some(&[0u8; 16]), Some(4));
            assert!(
                matches!(res, Ok(None)),
                "expected Ok(None) for R=2 /U of length {u_len}, got {res:?}"
            );
        }
    }

    #[test]
    fn pdf_session_open_rejects_r2_short_u_entry_without_panicking() {
        for u_len in [16usize, 31usize] {
            let pdf = build_minimal_r2_encrypted_pdf(&vec![0x42; u_len]);
            let res = crate::PdfSession::open(std::sync::Arc::new(pdf), None);
            assert!(
                matches!(res, Err(PdfError::Unsupported(_))),
                "expected Err(PdfError::Unsupported) for R=2 /U of length {u_len}, got {:?}",
                res.err()
            );
        }
    }
}
