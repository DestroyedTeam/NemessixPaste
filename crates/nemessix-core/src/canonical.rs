//! Deterministic domain-separated binary encoder/decoder (`CanonicalWriter v4`, RFC-004 §2.3).
//!
//! Wire format:
//! `[u32_be len(domain)][utf8(domain)][u8 fieldId][u32_be len][payload]...`
//!
//! Fields MUST be written in strictly ascending `fieldId` order, with big-endian fixed-width
//! integers. JSON strings are NEVER signed directly.

use sha2::{Digest, Sha256};

/// Maximum allowed total canonical frame size (16 MiB).
pub const MAX_CANONICAL_FRAME_BYTES: usize = 16 * 1024 * 1024;
/// Maximum allowed number of fields in a single canonical frame.
pub const MAX_CANONICAL_FIELDS: usize = 256;
/// Maximum allowed number of items in a canonical string list.
pub const MAX_CANONICAL_LIST_ITEMS: usize = 65_536;
/// Maximum allowed cumulative byte size of a canonical string list (16 MiB).
pub const MAX_CANONICAL_LIST_TOTAL_BYTES: usize = 16 * 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CanonicalError {
    FieldOrderViolation { previous: u8, current: u8 },
    LengthOverflow,
    UnexpectedEof,
    DomainMismatch { expected: String, actual: String },
    InvalidUtf8,
    InvalidOptionTag(u8),
    TrailingBytes(usize),
    MissingField(u8),
    LimitExceeded(&'static str),
}

impl std::fmt::Display for CanonicalError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::FieldOrderViolation { previous, current } => write!(
                f,
                "canonical fieldId must be strictly ascending: prev={previous}, cur={current}"
            ),
            Self::LengthOverflow => write!(f, "canonical payload exceeds u32::MAX"),
            Self::UnexpectedEof => write!(f, "unexpected EOF while decoding canonical bytes"),
            Self::DomainMismatch { expected, actual } => {
                write!(f, "canonical domain mismatch: expected {expected:?}, got {actual:?}")
            }
            Self::InvalidUtf8 => write!(f, "invalid UTF-8 in canonical field"),
            Self::InvalidOptionTag(t) => write!(f, "invalid canonical option tag: {t}"),
            Self::TrailingBytes(n) => write!(f, "unexpected {n} trailing bytes in canonical frame"),
            Self::MissingField(id) => write!(f, "missing required canonical field {id}"),
            Self::LimitExceeded(msg) => write!(f, "canonical decode limit exceeded: {msg}"),
        }
    }
}

impl std::error::Error for CanonicalError {}

/// Deterministic domain-separated binary writer following RFC-004 v2.1 §2.3.
#[derive(Debug, Clone)]
pub struct CanonicalWriter {
    buf: Vec<u8>,
    last_field_id: Option<u8>,
}

impl CanonicalWriter {
    /// Start a new canonical frame with the given UTF-8 domain separation tag.
    pub fn new(domain: &str) -> Self {
        let domain_bytes = domain.as_bytes();
        let len = u32::try_from(domain_bytes.len()).expect("domain length exceeds u32::MAX");
        let mut buf = Vec::with_capacity(4 + domain_bytes.len() + 64);
        buf.extend_from_slice(&len.to_be_bytes());
        buf.extend_from_slice(domain_bytes);
        Self {
            buf,
            last_field_id: None,
        }
    }

    fn check_field_id(&mut self, field_id: u8) -> Result<(), CanonicalError> {
        if let Some(prev) = self.last_field_id {
            if field_id <= prev {
                return Err(CanonicalError::FieldOrderViolation {
                    previous: prev,
                    current: field_id,
                });
            }
        }
        self.last_field_id = Some(field_id);
        Ok(())
    }

    /// Write raw payload bytes under `field_id`.
    pub fn write_bytes(&mut self, field_id: u8, payload: &[u8]) -> Result<&mut Self, CanonicalError> {
        self.check_field_id(field_id)?;
        let len = u32::try_from(payload.len()).map_err(|_| CanonicalError::LengthOverflow)?;
        self.buf.push(field_id);
        self.buf.extend_from_slice(&len.to_be_bytes());
        self.buf.extend_from_slice(payload);
        Ok(self)
    }

    /// Write UTF-8 string bytes under `field_id`.
    pub fn write_str(&mut self, field_id: u8, s: &str) -> Result<&mut Self, CanonicalError> {
        self.write_bytes(field_id, s.as_bytes())
    }

    /// Write a single `u8` under `field_id`.
    pub fn write_u8(&mut self, field_id: u8, value: u8) -> Result<&mut Self, CanonicalError> {
        self.write_bytes(field_id, &[value])
    }

    /// Write a big-endian `u16` under `field_id`.
    pub fn write_u16_be(&mut self, field_id: u8, value: u16) -> Result<&mut Self, CanonicalError> {
        self.write_bytes(field_id, &value.to_be_bytes())
    }

    /// Write a big-endian `u32` under `field_id`.
    pub fn write_u32_be(&mut self, field_id: u8, value: u32) -> Result<&mut Self, CanonicalError> {
        self.write_bytes(field_id, &value.to_be_bytes())
    }

    /// Write a big-endian `u64` under `field_id`.
    pub fn write_u64_be(&mut self, field_id: u8, value: u64) -> Result<&mut Self, CanonicalError> {
        self.write_bytes(field_id, &value.to_be_bytes())
    }

    /// Write a boolean (`0x00` or `0x01`) under `field_id`.
    pub fn write_bool(&mut self, field_id: u8, value: bool) -> Result<&mut Self, CanonicalError> {
        self.write_u8(field_id, u8::from(value))
    }

    /// Write an optional byte slice unambiguously (`0x00` for `None`, `0x01 || bytes` for `Some`).
    pub fn write_opt_bytes(
        &mut self,
        field_id: u8,
        value: Option<&[u8]>,
    ) -> Result<&mut Self, CanonicalError> {
        match value {
            None => self.write_bytes(field_id, &[0x00]),
            Some(bytes) => {
                let mut enc = Vec::with_capacity(1 + bytes.len());
                enc.push(0x01);
                enc.extend_from_slice(bytes);
                self.write_bytes(field_id, &enc)
            }
        }
    }

    /// Write an optional UTF-8 string unambiguously (`0x00` for `None`, `0x01 || utf8` for `Some`).
    pub fn write_opt_str(
        &mut self,
        field_id: u8,
        value: Option<&str>,
    ) -> Result<&mut Self, CanonicalError> {
        self.write_opt_bytes(field_id, value.map(str::as_bytes))
    }

    /// Write a list of UTF-8 strings preserving caller order: `[u32_be count]([u32_be len][utf8])*`.
    pub fn write_str_list(
        &mut self,
        field_id: u8,
        items: &[String],
    ) -> Result<&mut Self, CanonicalError> {
        let enc = encode_str_list(items)?;
        self.write_bytes(field_id, &enc)
    }

    /// Write a list of UTF-8 strings sorted lexicographically by UTF-8 byte order.
    pub fn write_sorted_str_list(
        &mut self,
        field_id: u8,
        items: &[String],
    ) -> Result<&mut Self, CanonicalError> {
        let mut sorted: Vec<String> = items.to_vec();
        sorted.sort();
        let enc = encode_str_list(&sorted)?;
        self.write_bytes(field_id, &enc)
    }

    /// Write a list of opaque byte items: `[u32_be count]([u32_be len][bytes])*`.
    pub fn write_bytes_list(
        &mut self,
        field_id: u8,
        items: &[Vec<u8>],
    ) -> Result<&mut Self, CanonicalError> {
        let count = u32::try_from(items.len()).map_err(|_| CanonicalError::LengthOverflow)?;
        let total: usize = 4 + items.iter().map(|b| 4 + b.len()).sum::<usize>();
        let mut enc = Vec::with_capacity(total);
        enc.extend_from_slice(&count.to_be_bytes());
        for item in items {
            let len = u32::try_from(item.len()).map_err(|_| CanonicalError::LengthOverflow)?;
            enc.extend_from_slice(&len.to_be_bytes());
            enc.extend_from_slice(item);
        }
        self.write_bytes(field_id, &enc)
    }

    /// Consume the writer and return the canonical byte buffer.
    pub fn finish(self) -> Vec<u8> {
        self.buf
    }

    /// Consume the writer and return the SHA-256 digest of the canonical bytes.
    pub fn finish_sha256(self) -> [u8; 32] {
        sha256_bytes(&self.buf)
    }
}

fn encode_str_list(items: &[String]) -> Result<Vec<u8>, CanonicalError> {
    let count = u32::try_from(items.len()).map_err(|_| CanonicalError::LengthOverflow)?;
    let total: usize = 4 + items.iter().map(|s| 4 + s.len()).sum::<usize>();
    let mut enc = Vec::with_capacity(total);
    enc.extend_from_slice(&count.to_be_bytes());
    for s in items {
        let len = u32::try_from(s.len()).map_err(|_| CanonicalError::LengthOverflow)?;
        enc.extend_from_slice(&len.to_be_bytes());
        enc.extend_from_slice(s.as_bytes());
    }
    Ok(enc)
}

/// Strict decoder for `CanonicalWriter v4` frames.
#[derive(Debug)]
pub struct CanonicalReader<'a> {
    domain: String,
    fields: Vec<(u8, &'a [u8])>,
}

impl<'a> CanonicalReader<'a> {
    /// Parse a canonical binary frame, verifying domain header and strictly ascending `fieldId`s.
    pub fn parse(input: &'a [u8], expected_domain: &str) -> Result<Self, CanonicalError> {
        if input.len() > MAX_CANONICAL_FRAME_BYTES {
            return Err(CanonicalError::LimitExceeded(
                "frame exceeds MAX_CANONICAL_FRAME_BYTES",
            ));
        }
        if input.len() < 4 {
            return Err(CanonicalError::UnexpectedEof);
        }
        let domain_len = u32::from_be_bytes([input[0], input[1], input[2], input[3]]) as usize;
        let mut pos = 4usize;
        if input.len().saturating_sub(pos) < domain_len {
            return Err(CanonicalError::UnexpectedEof);
        }
        let domain_str =
            std::str::from_utf8(&input[pos..pos + domain_len]).map_err(|_| CanonicalError::InvalidUtf8)?;
        if domain_str != expected_domain {
            return Err(CanonicalError::DomainMismatch {
                expected: expected_domain.to_string(),
                actual: domain_str.to_string(),
            });
        }
        pos += domain_len;

        let mut fields = Vec::new();
        let mut last_id: Option<u8> = None;
        while pos < input.len() {
            if fields.len() >= MAX_CANONICAL_FIELDS {
                return Err(CanonicalError::LimitExceeded(
                    "field count exceeds MAX_CANONICAL_FIELDS",
                ));
            }
            if input.len().saturating_sub(pos) < 5 {
                return Err(CanonicalError::UnexpectedEof);
            }
            let field_id = input[pos];
            pos += 1;
            if let Some(prev) = last_id {
                if field_id <= prev {
                    return Err(CanonicalError::FieldOrderViolation {
                        previous: prev,
                        current: field_id,
                    });
                }
            }
            last_id = Some(field_id);

            let len = u32::from_be_bytes([input[pos], input[pos + 1], input[pos + 2], input[pos + 3]])
                as usize;
            pos += 4;
            if input.len().saturating_sub(pos) < len {
                return Err(CanonicalError::UnexpectedEof);
            }
            fields.push((field_id, &input[pos..pos + len]));
            pos += len;
        }

        Ok(Self {
            domain: domain_str.to_string(),
            fields,
        })
    }

    pub fn domain(&self) -> &str {
        &self.domain
    }

    pub fn field_count(&self) -> usize {
        self.fields.len()
    }

    pub fn get_bytes(&self, field_id: u8) -> Result<&'a [u8], CanonicalError> {
        self.fields
            .iter()
            .find(|(id, _)| *id == field_id)
            .map(|(_, data)| *data)
            .ok_or(CanonicalError::MissingField(field_id))
    }

    pub fn get_str(&self, field_id: u8) -> Result<&'a str, CanonicalError> {
        let b = self.get_bytes(field_id)?;
        std::str::from_utf8(b).map_err(|_| CanonicalError::InvalidUtf8)
    }

    pub fn get_u8(&self, field_id: u8) -> Result<u8, CanonicalError> {
        let b = self.get_bytes(field_id)?;
        if b.len() != 1 {
            return Err(CanonicalError::UnexpectedEof);
        }
        Ok(b[0])
    }

    pub fn get_u32_be(&self, field_id: u8) -> Result<u32, CanonicalError> {
        let b = self.get_bytes(field_id)?;
        let arr: [u8; 4] = b.try_into().map_err(|_| CanonicalError::UnexpectedEof)?;
        Ok(u32::from_be_bytes(arr))
    }

    pub fn get_u64_be(&self, field_id: u8) -> Result<u64, CanonicalError> {
        let b = self.get_bytes(field_id)?;
        let arr: [u8; 8] = b.try_into().map_err(|_| CanonicalError::UnexpectedEof)?;
        Ok(u64::from_be_bytes(arr))
    }

    pub fn get_opt_bytes(&self, field_id: u8) -> Result<Option<&'a [u8]>, CanonicalError> {
        let b = self.get_bytes(field_id)?;
        if b.is_empty() {
            return Err(CanonicalError::UnexpectedEof);
        }
        match b[0] {
            0x00 => {
                if b.len() != 1 {
                    return Err(CanonicalError::TrailingBytes(b.len() - 1));
                }
                Ok(None)
            }
            0x01 => Ok(Some(&b[1..])),
            other => Err(CanonicalError::InvalidOptionTag(other)),
        }
    }

    pub fn get_opt_str(&self, field_id: u8) -> Result<Option<&'a str>, CanonicalError> {
        match self.get_opt_bytes(field_id)? {
            None => Ok(None),
            Some(b) => std::str::from_utf8(b)
                .map(Some)
                .map_err(|_| CanonicalError::InvalidUtf8),
        }
    }

    pub fn get_str_list(&self, field_id: u8) -> Result<Vec<String>, CanonicalError> {
        let b = self.get_bytes(field_id)?;
        if b.len() > MAX_CANONICAL_LIST_TOTAL_BYTES {
            return Err(CanonicalError::LimitExceeded(
                "string list exceeds MAX_CANONICAL_LIST_TOTAL_BYTES",
            ));
        }
        if b.len() < 4 {
            return Err(CanonicalError::UnexpectedEof);
        }
        let count = u32::from_be_bytes([b[0], b[1], b[2], b[3]]) as usize;
        if count > MAX_CANONICAL_LIST_ITEMS {
            return Err(CanonicalError::LimitExceeded(
                "string list item count exceeds MAX_CANONICAL_LIST_ITEMS",
            ));
        }
        if count.saturating_mul(4) > b.len() - 4 {
            return Err(CanonicalError::UnexpectedEof);
        }
        let mut pos = 4usize;
        let mut total_str_bytes = 0usize;
        let mut out = Vec::with_capacity(count.min(1024));
        for _ in 0..count {
            if b.len().saturating_sub(pos) < 4 {
                return Err(CanonicalError::UnexpectedEof);
            }
            let len = u32::from_be_bytes([b[pos], b[pos + 1], b[pos + 2], b[pos + 3]]) as usize;
            pos += 4;
            total_str_bytes = total_str_bytes.saturating_add(len);
            if total_str_bytes > MAX_CANONICAL_LIST_TOTAL_BYTES {
                return Err(CanonicalError::LimitExceeded(
                    "string list cumulative bytes exceed MAX_CANONICAL_LIST_TOTAL_BYTES",
                ));
            }
            if b.len().saturating_sub(pos) < len {
                return Err(CanonicalError::UnexpectedEof);
            }
            let s = std::str::from_utf8(&b[pos..pos + len])
                .map_err(|_| CanonicalError::InvalidUtf8)?;
            out.push(s.to_string());
            pos += len;
        }
        if pos != b.len() {
            return Err(CanonicalError::TrailingBytes(b.len() - pos));
        }
        Ok(out)
    }
}

/// Compute raw 32-byte SHA-256 digest.
pub fn sha256_bytes(data: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(data);
    hasher.finalize().into()
}

/// Compute lowercase hex SHA-256 digest (64 chars).
pub fn sha256_hex(data: &[u8]) -> String {
    hex::encode(sha256_bytes(data))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn canonical_writer_enforces_ascending_field_ids_and_exact_wire_layout() {
        let mut w = CanonicalWriter::new("np-test-v4");
        w.write_u8(1, 0xAB).unwrap();
        w.write_u64_be(2, 0x0102_0304_0506_0708).unwrap();
        w.write_str(5, "hello").unwrap();
        let bytes = w.finish();

        // Exact wire layout check:
        // [0,0,0,10]["np-test-v4"][1][0,0,0,1][0xAB][2][0,0,0,8][1..8][5][0,0,0,5]["hello"]
        let mut expected = Vec::new();
        expected.extend_from_slice(&10u32.to_be_bytes());
        expected.extend_from_slice(b"np-test-v4");
        expected.push(1);
        expected.extend_from_slice(&1u32.to_be_bytes());
        expected.push(0xAB);
        expected.push(2);
        expected.extend_from_slice(&8u32.to_be_bytes());
        expected.extend_from_slice(&0x0102_0304_0506_0708u64.to_be_bytes());
        expected.push(5);
        expected.extend_from_slice(&5u32.to_be_bytes());
        expected.extend_from_slice(b"hello");
        assert_eq!(bytes, expected);

        let reader = CanonicalReader::parse(&bytes, "np-test-v4").unwrap();
        assert_eq!(reader.get_u8(1).unwrap(), 0xAB);
        assert_eq!(reader.get_u64_be(2).unwrap(), 0x0102_0304_0506_0708);
        assert_eq!(reader.get_str(5).unwrap(), "hello");
    }

    #[test]
    fn canonical_writer_rejects_duplicate_or_descending_field_ids() {
        let mut w = CanonicalWriter::new("dom");
        w.write_u8(3, 1).unwrap();
        assert_eq!(
            w.write_u8(3, 2).unwrap_err(),
            CanonicalError::FieldOrderViolation {
                previous: 3,
                current: 3
            }
        );
        assert_eq!(
            w.write_u8(2, 2).unwrap_err(),
            CanonicalError::FieldOrderViolation {
                previous: 3,
                current: 2
            }
        );
    }

    #[test]
    fn canonical_option_distinguishes_none_from_empty_some() {
        let mut w1 = CanonicalWriter::new("opt");
        w1.write_opt_str(1, None).unwrap();
        let mut w2 = CanonicalWriter::new("opt");
        w2.write_opt_str(1, Some("")).unwrap();
        assert_ne!(w1.finish(), w2.finish());
    }

    #[test]
    fn canonical_reader_enforces_defensive_limits() {
        // 1. Frame exceeding MAX_CANONICAL_FRAME_BYTES fails closed
        let oversized_frame = vec![0u8; MAX_CANONICAL_FRAME_BYTES + 1];
        assert!(matches!(
            CanonicalReader::parse(&oversized_frame, "dom"),
            Err(CanonicalError::LimitExceeded(_))
        ));

        // 2. Exactly MAX_CANONICAL_FIELDS (256: IDs 0..=255) succeeds; 257th field fails closed
        let mut w = CanonicalWriter::new("dom");
        for id in 0u8..=255 {
            w.write_u8(id, id).unwrap();
        }
        let mut frame_256 = w.finish();
        let r256 = CanonicalReader::parse(&frame_256, "dom").unwrap();
        assert_eq!(r256.field_count(), MAX_CANONICAL_FIELDS);

        // Append a 257th field header -> rejected by MAX_CANONICAL_FIELDS before order check
        frame_256.push(255);
        frame_256.extend_from_slice(&1u32.to_be_bytes());
        frame_256.push(0xAA);
        assert!(matches!(
            CanonicalReader::parse(&frame_256, "dom"),
            Err(CanonicalError::LimitExceeded(_))
        ));

        // 3. String list item count > MAX_CANONICAL_LIST_ITEMS rejected before allocation
        for bad_count in [(MAX_CANONICAL_LIST_ITEMS as u32) + 1, u32::MAX] {
            let mut wl = CanonicalWriter::new("list");
            wl.write_bytes(1, &bad_count.to_be_bytes()).unwrap();
            let raw = wl.finish();
            let reader = CanonicalReader::parse(&raw, "list").unwrap();
            assert!(matches!(
                reader.get_str_list(1),
                Err(CanonicalError::LimitExceeded(_))
            ));
        }

        // 4. String list claiming item length > MAX_CANONICAL_LIST_TOTAL_BYTES rejected
        let mut list_payload = Vec::new();
        list_payload.extend_from_slice(&1u32.to_be_bytes());
        list_payload.extend_from_slice(&((MAX_CANONICAL_LIST_TOTAL_BYTES as u32) + 1).to_be_bytes());
        let mut w_big_item = CanonicalWriter::new("list");
        w_big_item.write_bytes(1, &list_payload).unwrap();
        let raw_big = w_big_item.finish();
        let reader_big = CanonicalReader::parse(&raw_big, "list").unwrap();
        assert!(matches!(
            reader_big.get_str_list(1),
            Err(CanonicalError::LimitExceeded(_))
        ));

        // 5. Truncated list claiming 1000 items in 4 bytes rejected as UnexpectedEof without allocating
        let mut w_trunc = CanonicalWriter::new("list");
        w_trunc.write_bytes(1, &1000u32.to_be_bytes()).unwrap();
        let raw_trunc = w_trunc.finish();
        let reader_trunc = CanonicalReader::parse(&raw_trunc, "list").unwrap();
        assert_eq!(
            reader_trunc.get_str_list(1).unwrap_err(),
            CanonicalError::UnexpectedEof
        );
    }
}
