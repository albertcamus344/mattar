use pdfrum_common::kurbo::{PathEl, Point};
use pdfrum_common::{Diagnostics, Limits};
use pdfrum_type1::{Gid, Type1Font};

use crate::scene::{pdf_point_to_visual, OutlineOp, PdfMatrix};

pub(super) fn parse_type1_program(bytes: &[u8]) -> Option<Type1Font> {
    Type1Font::parse(bytes, &Limits::default(), &mut Diagnostics::with_limit(0)).ok()
}

pub(super) fn type1_outline(
    font: &Type1Font,
    gid: Gid,
    trm: PdfMatrix,
    crop_box: [f32; 4],
    rotate_deg: i32,
) -> Option<Vec<OutlineOp>> {
    let (path, _) = font.outline(gid)?;
    let font_matrix = font.font_matrix();
    let map = |point: Point| {
        let point = font_matrix * point;
        let (x, y) = trm.transform_point(point.x as f32, point.y as f32);
        pdf_point_to_visual(x, y, crop_box, rotate_deg)
    };
    Some(
        path.iter()
            .map(|element| match element {
                PathEl::MoveTo(p) => {
                    let (x, y) = map(p);
                    OutlineOp::MoveTo(x, y)
                }
                PathEl::LineTo(p) => {
                    let (x, y) = map(p);
                    OutlineOp::LineTo(x, y)
                }
                PathEl::QuadTo(control, end) => {
                    let (cx, cy) = map(control);
                    let (x, y) = map(end);
                    OutlineOp::QuadTo(cx, cy, x, y)
                }
                PathEl::CurveTo(first, second, end) => {
                    let (cx1, cy1) = map(first);
                    let (cx2, cy2) = map(second);
                    let (x, y) = map(end);
                    OutlineOp::CubicTo(cx1, cy1, cx2, cy2, x, y)
                }
                PathEl::ClosePath => OutlineOp::Close,
            })
            .collect(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn type1_builtin_encoding_resolves_a_visible_charstring() {
        let mut program = b"%!PS-AdobeFont-1.0: Fixture 1.0\n/FontName /Fixture def\n\
            /FontMatrix [0.001 0 0 0.001 0 0] def\n\
            /Encoding 256 array\ndup 127 /anonymous put\nreadonly def\ncurrentfile eexec\n"
            .to_vec();
        let mut private = b"\0\0\0\0/CharStrings 1 dict dup begin\n/anonymous 18 RD ".to_vec();
        let charstring = [
            0, 0, 0, 0, 139, 248, 136, 13, 139, 139, 21, 239, 139, 5, 139, 239, 5, 14,
        ];
        private.extend(pdfrum_type1::encrypt(
            &charstring,
            pdfrum_type1::CHARSTRING_SEED,
        ));
        private.extend(b" ND\nend\n");
        program.extend(pdfrum_type1::encrypt(&private, pdfrum_type1::EEXEC_SEED));

        let font = parse_type1_program(&program).expect("synthetic Type 1 program");
        let gid = font.code_to_gid(127).expect("built-in encoding code");
        let ops = type1_outline(&font, gid, PdfMatrix::default(), [0.0, 0.0, 1.0, 1.0], 0)
            .expect("decoded Type 1 outline");
        assert!(ops.iter().any(|op| matches!(op, OutlineOp::LineTo(..))));
    }
}
