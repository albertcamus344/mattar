use std::fmt;
use std::sync::{Arc, OnceLock};

use ouroboros::self_referencing;
use skrifa::charmap::Charmap;
use skrifa::metrics::GlyphMetrics;
use skrifa::outline::OutlineGlyphCollection;
use skrifa::prelude::{LocationRef, Size};
use skrifa::raw::TableProvider;
use skrifa::{FontRef, MetadataProvider};

#[allow(clippy::too_many_arguments)]
mod generated {
    use super::*;

    /// Owning cache of parsed SFNT views backed by an immutable `Arc<[u8]>`.
    ///
    /// The self-referential layout is expressed with `ouroboros`, which keeps the heap-allocated font
    /// bytes and every borrowed view in one owned value without `unsafe` code in this crate. The
    /// cached views are only valid for the exact `Arc` allocation in `bytes`; callers must reject a
    /// cache whose allocation no longer matches `PdfFontHandle::embedded_ttf` (see
    /// `PdfFontHandle::cached_sfnt`) or whose backing data differs from a caller-supplied `FontRef`
    /// (see `PdfFontHandle::cached_sfnt_for_font`).
    #[self_referencing]
    pub(crate) struct CachedSfntFace {
        bytes: Arc<[u8]>,

        #[borrows(bytes)]
        bytes_ref: &'this [u8],

        #[borrows(bytes)]
        #[covariant]
        skrifa_font: FontRef<'this>,

        #[borrows(skrifa_font)]
        #[covariant]
        skrifa_charmap: Charmap<'this>,

        #[borrows(skrifa_font)]
        #[covariant]
        skrifa_outlines: OutlineGlyphCollection<'this>,

        #[borrows(skrifa_font)]
        #[covariant]
        skrifa_metrics_1000: GlyphMetrics<'this>,

        #[borrows(skrifa_font)]
        num_glyphs: u32,

        #[borrows(bytes)]
        #[covariant]
        ttf_face: Option<rustybuzz::ttf_parser::Face<'this>>,

        #[borrows()]
        rustybuzz_face: OnceLock<Option<Arc<CachedRustybuzzFace>>>,
    }

    impl CachedSfntFace {
        /// Parses the `skrifa` font views and `ttf_parser::Face` once from `bytes`, leaving
        /// `rustybuzz::Face` uninitialized until the first shaping use.
        pub(crate) fn from_bytes(bytes: Arc<[u8]>) -> Option<Self> {
            Self::try_new::<()>(
                bytes,
                |bytes| Ok(bytes.as_ref()),
                |bytes| FontRef::new(bytes.as_ref()).map_err(|_| ()),
                |font| Ok(font.charmap()),
                |font| Ok(font.outline_glyphs()),
                |font| Ok(font.glyph_metrics(Size::new(1000.0), LocationRef::default())),
                |font| {
                    Ok(font
                        .maxp()
                        .map(|maxp| maxp.num_glyphs() as u32)
                        .unwrap_or(u16::MAX as u32))
                },
                |bytes| Ok(rustybuzz::ttf_parser::Face::parse(bytes.as_ref(), 0).ok()),
                OnceLock::new(),
            )
            .ok()
        }

        /// Returns true when this cache is backed by exactly the same `Arc<[u8]>` allocation.
        ///
        /// `PdfFontHandle::embedded_ttf` is public and may be replaced by callers; pointer identity
        /// cheaply detects that without comparing font bytes.
        pub(crate) fn shares_bytes(&self, bytes: &Arc<[u8]>) -> bool {
            Arc::ptr_eq(self.borrow_bytes(), bytes)
        }

        /// Returns true when `font` is backed by this cache's exact byte allocation, so cached views
        /// describe the caller-supplied font rather than a previous allocation.
        pub(crate) fn matches_font(&self, font: &FontRef<'_>) -> bool {
            let cached = *self.borrow_bytes_ref();
            let supplied = font.data().as_bytes();
            cached.len() == supplied.len() && std::ptr::eq(cached.as_ptr(), supplied.as_ptr())
        }

        pub(crate) fn skrifa_font(&self) -> &FontRef<'_> {
            self.borrow_skrifa_font()
        }

        pub(crate) fn skrifa_charmap(&self) -> &Charmap<'_> {
            self.borrow_skrifa_charmap()
        }

        pub(crate) fn skrifa_outlines(&self) -> &OutlineGlyphCollection<'_> {
            self.borrow_skrifa_outlines()
        }

        pub(crate) fn skrifa_metrics_1000(&self) -> &GlyphMetrics<'_> {
            self.borrow_skrifa_metrics_1000()
        }

        pub(crate) fn num_glyphs(&self) -> u32 {
            *self.borrow_num_glyphs()
        }

        pub(crate) fn ttf_face(&self) -> Option<&rustybuzz::ttf_parser::Face<'_>> {
            self.borrow_ttf_face().as_ref()
        }

        pub(crate) fn rustybuzz_face(&self) -> Option<&rustybuzz::Face<'_>> {
            self.with_rustybuzz_face(|slot| {
                slot.get_or_init(|| {
                    CachedRustybuzzFace::from_bytes(Arc::clone(self.borrow_bytes())).map(Arc::new)
                })
                .as_deref()
                .and_then(CachedRustybuzzFace::face)
            })
        }

        #[cfg(test)]
        pub(crate) fn is_rustybuzz_initialized(&self) -> bool {
            self.with_rustybuzz_face(|slot| slot.get().is_some())
        }
    }

    impl fmt::Debug for CachedSfntFace {
        fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
            f.debug_struct("CachedSfntFace")
                .field("bytes_len", &self.borrow_bytes().len())
                .field("num_glyphs", &self.num_glyphs())
                .field("has_ttf_face", &self.ttf_face().is_some())
                .field(
                    "rustybuzz_initialized",
                    &self.with_rustybuzz_face(|slot| slot.get().is_some()),
                )
                .finish()
        }
    }
}

pub(crate) use generated::CachedSfntFace;

/// Lazily created `rustybuzz::Face` for a cached SFNT program.
///
/// This is split from `CachedSfntFace` so the eager cache stays covariant and shaping state can be
/// initialized on demand while keeping the owning `Arc<[u8]>` alive next to the parsed face.
#[self_referencing]
struct CachedRustybuzzFace {
    bytes: Arc<[u8]>,

    #[borrows(bytes)]
    #[covariant]
    face: Option<rustybuzz::Face<'this>>,
}

impl CachedRustybuzzFace {
    fn from_bytes(bytes: Arc<[u8]>) -> Option<Self> {
        Self::try_new::<()>(bytes, |bytes| {
            Ok(rustybuzz::Face::from_slice(bytes.as_ref(), 0))
        })
        .ok()
    }

    fn face(&self) -> Option<&rustybuzz::Face<'_>> {
        self.borrow_face().as_ref()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    use crate::text::std14::{bundled_font_ttf_bytes, BundledFont};

    fn bundled_bytes() -> Arc<[u8]> {
        Arc::from(bundled_font_ttf_bytes(BundledFont::InterRegular))
    }

    #[test]
    fn safe_cache_reuses_parsed_views_and_lazy_shaping_face() {
        let bytes = bundled_bytes();
        let cache = CachedSfntFace::from_bytes(Arc::clone(&bytes)).expect("valid SFNT");
        assert!(cache.num_glyphs() > 0);
        assert!(cache.ttf_face().is_some());
        assert!(!cache.is_rustybuzz_initialized());

        let face_ptr = cache.rustybuzz_face().expect("shaping face") as *const _;
        assert!(cache.is_rustybuzz_initialized());
        assert_eq!(
            cache.rustybuzz_face().expect("cached shaping face") as *const _,
            face_ptr,
            "rustybuzz::Face must be initialized once and reused"
        );
        assert!(cache.shares_bytes(&bytes));
        assert!(cache.matches_font(cache.skrifa_font()));
    }

    #[test]
    fn safe_cache_rejects_replaced_bytes_and_foreign_font_refs() {
        let bytes = bundled_bytes();
        let cache = CachedSfntFace::from_bytes(Arc::clone(&bytes)).expect("valid SFNT");

        let duplicate = Arc::from(bundled_font_ttf_bytes(BundledFont::InterRegular));
        assert!(
            !cache.shares_bytes(&duplicate),
            "same contents in a different allocation must not share the cache"
        );
        let duplicate_font = FontRef::new(duplicate.as_ref()).expect("duplicate SFNT");
        assert!(
            !cache.matches_font(&duplicate_font),
            "a caller-supplied FontRef over another allocation must not reuse cached views"
        );

        assert!(CachedSfntFace::from_bytes(Arc::from(&b"not an sfnt"[..])).is_none());
    }
}
