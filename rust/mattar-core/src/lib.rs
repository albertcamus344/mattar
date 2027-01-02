pub mod display_list;
pub mod pdf;
pub mod scanner;
pub mod scene;
pub mod session;
pub mod text;

pub use pdf::compiler::CompiledSaveOutput;
pub use scene::InlineStylePatch;
pub use session::{
    AddTextRequest, AddedTextResult, ByteSource, MutationFrame, PdfError, PdfResult, PdfSession,
    SaveMode, SystemFontProvider, TextBlockRecord, TextLineSummary, TextNodeDetail,
    TextNodeSummary, TextRunSummary, VectorNodeSummary,
};

#[cfg(test)]
#[path = "../tests/support/pdf_builder.rs"]
pub(crate) mod test_pdf_builder;
