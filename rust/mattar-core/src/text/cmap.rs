use std::collections::{BTreeMap, HashSet};

use pdfrum_cmap::{CMap, CharCode, Cid, CidCoding, CidSet};
use pdfrum_common::{Diagnostics, Limits};

use crate::pdf::cos::{CosValue, PdfDocumentReader};

#[derive(Debug, Clone)]
pub(super) struct CompositeEncoding {
    cmap: CMap,
    collection: CidSet,
}

impl CompositeEncoding {
    pub(super) fn from_font(
        encoding: Option<&CosValue>,
        descendant: Option<&BTreeMap<String, CosValue>>,
        reader: &PdfDocumentReader,
        pdf: &[u8],
    ) -> Self {
        let limits = Limits::default();
        let mut diagnostics = Diagnostics::with_limit(0);
        let cmap = encoding
            .and_then(|value| {
                parse_encoding(
                    value,
                    reader,
                    pdf,
                    &mut HashSet::new(),
                    &limits,
                    &mut diagnostics,
                )
            })
            .unwrap_or_else(|| {
                pdfrum_cmap::from_encoding_name(&"Identity-H".into(), &mut diagnostics)
            });
        let system_info = descendant
            .and_then(|dict| dict.get("CIDSystemInfo"))
            .and_then(|value| reader.resolve(pdf, value));
        let collection = system_info
            .as_ref()
            .and_then(CosValue::as_dict)
            .filter(|info| info.get("Registry").and_then(CosValue::as_bytes) == Some(b"Adobe"))
            .and_then(|info| info.get("Ordering"))
            .and_then(CosValue::as_bytes)
            .map_or_else(|| cmap.charset(), pdfrum_cmap::charset_from_ordering);
        Self { cmap, collection }
    }

    pub(super) fn advance(&self, raw: &[u8], offset: &mut usize) {
        self.cmap.next_char(raw, offset);
        *offset = (*offset).min(raw.len());
    }

    pub(super) fn cid(&self, code: u32) -> u32 {
        u32::from(self.cmap.cid(CharCode(code)).0)
    }

    pub(super) fn unicode(&self, code: u32) -> Option<char> {
        pdfrum_cmap::unicode_from_cid(self.collection, self.cmap.cid(CharCode(code))).or_else(
            || match self.cmap.coding() {
                CidCoding::Ucs2 => char::from_u32(code),
                CidCoding::Utf16 if code <= u16::MAX as u32 => char::from_u32(code),
                CidCoding::Utf16 => char::decode_utf16([(code >> 16) as u16, code as u16])
                    .next()
                    .and_then(Result::ok),
                _ => None,
            },
        )
    }

    pub(super) fn encode_cid(&self, cid: u16) -> Option<Vec<u8>> {
        let code = if self.cmap.coding() == CidCoding::Cid {
            CharCode(u32::from(cid))
        } else {
            self.cmap.charcode_from_cid(Cid(cid))
        };
        if self.cmap.cid(code) != Cid(cid) {
            return None;
        }
        let mut bytes = Vec::with_capacity(4);
        self.cmap.append_char(&mut bytes, code);
        let mut end = 0;
        (self.cmap.next_char(&bytes, &mut end) == code && end == bytes.len()).then_some(bytes)
    }
}

fn parse_encoding(
    value: &CosValue,
    reader: &PdfDocumentReader,
    pdf: &[u8],
    ancestors: &mut HashSet<(u32, u16)>,
    limits: &Limits,
    diagnostics: &mut Diagnostics,
) -> Option<CMap> {
    let depth = ancestors.len() as u32;
    if depth >= limits.max_name_tree_depth || value.as_ref().is_some_and(|id| !ancestors.insert(id))
    {
        return None;
    }
    let value = reader.resolve(pdf, value)?;
    if let Some(name) = value.as_name() {
        return Some(pdfrum_cmap::from_encoding_name(&name.into(), diagnostics));
    }
    let bytes = reader.decode_stream(pdf, &value).ok()?;
    let cmap = pdfrum_cmap::parse_embedded(&bytes, limits, diagnostics);
    drop(bytes);
    let parent = value
        .as_dict()
        .and_then(|dict| dict.get("UseCMap"))
        .and_then(|value| parse_encoding(value, reader, pdf, ancestors, limits, diagnostics));
    Some(match parent {
        Some(parent) => pdfrum_cmap::inherit_from(cmap, parent, depth, limits, diagnostics),
        None => cmap,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn composite_codes_use_their_declared_width_and_cid() {
        let bytes = b"2 begincodespacerange <00> <7F> <8000> <80FF> endcodespacerange
                      2 begincidchar <01> 34 <807F> 35 endcidchar";
        let encoding = CompositeEncoding {
            cmap: pdfrum_cmap::parse_embedded(
                bytes,
                &Limits::default(),
                &mut Diagnostics::default(),
            ),
            collection: CidSet::Unknown,
        };
        let mut offset = 0;
        let raw = [0x01, 0x80, 0x7F];
        encoding.advance(&raw, &mut offset);
        assert_eq!(offset, 1);
        encoding.advance(&raw, &mut offset);
        assert_eq!(offset, 3);
        assert_eq!(encoding.cid(0x01), 34);
        assert_eq!(encoding.cid(0x807F), 35);
        assert_eq!(encoding.unicode(0x807F), None);
    }
}
