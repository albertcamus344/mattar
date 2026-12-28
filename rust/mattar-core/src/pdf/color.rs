use std::sync::Arc;

use super::cos::{CosValue, PdfDocumentReader};

const MAX_CS_DEPTH: usize = 8;
const MAX_FN_DEPTH: usize = 8;
const MAX_PS_OPS: usize = 10_000;
const MAX_PS_STACK: usize = 256;
const D65_WHITE_POINT: [f32; 3] = [0.95047, 1.0, 1.08883];

#[derive(Debug, Clone)]
pub(crate) enum ColorSpaceKind {
    DeviceGray,
    DeviceRgb,
    DeviceCmyk,
    Lab {
        white_point: [f32; 3],
        range: [f32; 4],
    },
    Indexed(Arc<IndexedColorSpace>),
    Separation(Arc<TintColorSpace>),
    DeviceN(Arc<TintColorSpace>),
    Pattern,
    Unknown,
}

#[derive(Debug, Clone)]
pub(crate) struct IndexedColorSpace {
    pub(crate) base: ColorSpaceKind,
    pub(crate) hival: usize,
    pub(crate) lookup: Vec<u8>,
}

#[derive(Debug, Clone)]
pub(crate) struct TintColorSpace {
    pub(crate) num_inputs: usize,
    pub(crate) alternate: ColorSpaceKind,
    pub(crate) tint_fn: Option<PdfFunction>,
}

#[derive(Debug, Clone)]
pub(crate) enum PdfFunction {
    Sampled {
        domain: Vec<(f32, f32)>,
        range: Vec<(f32, f32)>,
        size: Vec<usize>,
        bits_per_sample: u8,
        encode: Vec<(f32, f32)>,
        decode: Vec<(f32, f32)>,
        samples: Vec<u8>,
    },
    Exponential {
        domain: (f32, f32),
        range: Option<Vec<(f32, f32)>>,
        c0: Vec<f32>,
        c1: Vec<f32>,
        n: f32,
    },
    Stitching {
        domain: (f32, f32),
        range: Option<Vec<(f32, f32)>>,
        functions: Vec<PdfFunction>,
        bounds: Vec<f32>,
        encode: Vec<(f32, f32)>,
    },
    PostScript {
        domain: Vec<(f32, f32)>,
        range: Vec<(f32, f32)>,
        code: Vec<PsToken>,
    },
}

#[derive(Debug, Clone)]
pub(crate) enum PsToken {
    Num(f32),
    Op(String),
    Proc(Vec<PsToken>),
}

impl ColorSpaceKind {
    pub(crate) fn num_components(&self) -> Option<usize> {
        match self {
            ColorSpaceKind::DeviceGray
            | ColorSpaceKind::Indexed(_)
            | ColorSpaceKind::Separation(_) => Some(1),
            ColorSpaceKind::DeviceRgb | ColorSpaceKind::Lab { .. } => Some(3),
            ColorSpaceKind::DeviceCmyk => Some(4),
            ColorSpaceKind::DeviceN(t) => Some(t.num_inputs),
            ColorSpaceKind::Pattern | ColorSpaceKind::Unknown => None,
        }
    }

    pub(crate) fn is_unsupported_or_pattern(&self) -> bool {
        matches!(self, ColorSpaceKind::Pattern | ColorSpaceKind::Unknown)
    }

    /// Evaluates the ISO 32000-1 §8.6.8 initial color when a color space is selected via `cs`/`CS`.
    pub(crate) fn initial_srgb(&self) -> Option<[f32; 3]> {
        match self {
            ColorSpaceKind::DeviceGray | ColorSpaceKind::DeviceRgb | ColorSpaceKind::DeviceCmyk => {
                Some([0.0, 0.0, 0.0])
            }
            ColorSpaceKind::Lab { white_point, range } => {
                let a0 = 0.0f32.clamp(range[0], range[1]);
                let b0 = 0.0f32.clamp(range[2], range[3]);
                Some(lab_to_srgb(0.0, a0, b0, *white_point, *range))
            }
            ColorSpaceKind::Indexed(_) => color_components_to_srgb(&[0.0], self),
            ColorSpaceKind::Separation(_) => color_components_to_srgb(&[1.0], self),
            ColorSpaceKind::DeviceN(t) => {
                let ones = vec![1.0f32; t.num_inputs];
                color_components_to_srgb(&ones, self)
            }
            ColorSpaceKind::Pattern | ColorSpaceKind::Unknown => None,
        }
    }
}

pub(crate) fn classify_color_space(
    val: &CosValue,
    reader: &PdfDocumentReader,
    pdf: &[u8],
) -> ColorSpaceKind {
    parse_color_space(val, reader, pdf, 0)
}

fn parse_color_space(
    val: &CosValue,
    reader: &PdfDocumentReader,
    pdf: &[u8],
    depth: usize,
) -> ColorSpaceKind {
    if depth >= MAX_CS_DEPTH {
        return ColorSpaceKind::Unknown;
    }
    match val {
        CosValue::Name(n) => match n.as_str() {
            "DeviceCMYK" | "CMYK" => ColorSpaceKind::DeviceCmyk,
            "DeviceRGB" | "RGB" => ColorSpaceKind::DeviceRgb,
            "DeviceGray" | "G" => ColorSpaceKind::DeviceGray,
            "Pattern" => ColorSpaceKind::Pattern,
            _ => ColorSpaceKind::Unknown,
        },
        CosValue::Array(arr) => match arr.first().and_then(|v| v.as_name()) {
            Some("ICCBased") => {
                let n = arr
                    .get(1)
                    .and_then(|v| reader.resolve(pdf, v))
                    .and_then(|s| match s {
                        CosValue::Stream { dict, .. } => dict.get("N").and_then(|v| v.as_int()),
                        CosValue::Dict(dict) => dict.get("N").and_then(|v| v.as_int()),
                        _ => None,
                    })
                    .unwrap_or(3);
                match n {
                    4 => ColorSpaceKind::DeviceCmyk,
                    1 => ColorSpaceKind::DeviceGray,
                    3 => ColorSpaceKind::DeviceRgb,
                    _ => ColorSpaceKind::Unknown,
                }
            }
            Some("CalRGB") => ColorSpaceKind::DeviceRgb,
            Some("CalGray") => ColorSpaceKind::DeviceGray,
            Some("Lab") => {
                let dict = arr
                    .get(1)
                    .and_then(|v| reader.resolve(pdf, v))
                    .and_then(|v| v.into_dict());
                let mut white_point = D65_WHITE_POINT;
                let mut range = [-100.0f32, 100.0, -100.0, 100.0];
                if let Some(d) = dict {
                    if let Some(wp) = d
                        .get("WhitePoint")
                        .and_then(|v| reader.resolve(pdf, v))
                        .and_then(|v| v.as_array().map(|a| a.to_vec()))
                    {
                        if wp.len() >= 3 {
                            let xw = wp[0].as_f32().unwrap_or(D65_WHITE_POINT[0]);
                            let yw = wp[1].as_f32().unwrap_or(D65_WHITE_POINT[1]);
                            let zw = wp[2].as_f32().unwrap_or(D65_WHITE_POINT[2]);
                            if xw > 0.0
                                && yw > 0.0
                                && zw > 0.0
                                && xw.is_finite()
                                && yw.is_finite()
                                && zw.is_finite()
                            {
                                white_point = [xw, yw, zw];
                            }
                        }
                    }
                    if let Some(r) = d
                        .get("Range")
                        .and_then(|v| reader.resolve(pdf, v))
                        .and_then(|v| v.as_array().map(|a| a.to_vec()))
                    {
                        if r.len() >= 4 {
                            let r0 = r[0].as_f32().unwrap_or(-100.0);
                            let r1 = r[1].as_f32().unwrap_or(100.0);
                            let r2 = r[2].as_f32().unwrap_or(-100.0);
                            let r3 = r[3].as_f32().unwrap_or(100.0);
                            if r0.is_finite()
                                && r1.is_finite()
                                && r2.is_finite()
                                && r3.is_finite()
                                && r0 <= r1
                                && r2 <= r3
                            {
                                range = [r0, r1, r2, r3];
                            }
                        }
                    }
                }
                ColorSpaceKind::Lab { white_point, range }
            }
            Some("Indexed") | Some("I") => {
                if arr.len() < 4 {
                    return ColorSpaceKind::Unknown;
                }
                let Some(base_val) = reader.resolve(pdf, &arr[1]) else {
                    return ColorSpaceKind::Unknown;
                };
                let base = parse_color_space(&base_val, reader, pdf, depth + 1);
                if base.is_unsupported_or_pattern() || matches!(base, ColorSpaceKind::Indexed(_)) {
                    return ColorSpaceKind::Unknown;
                }
                let Some(hival_i64) = reader.resolve(pdf, &arr[2]).and_then(|v| v.as_int()) else {
                    return ColorSpaceKind::Unknown;
                };
                if !(0..=255).contains(&hival_i64) {
                    return ColorSpaceKind::Unknown;
                }
                let hival = hival_i64 as usize;
                let Some(lookup_val) = reader.resolve(pdf, &arr[3]) else {
                    return ColorSpaceKind::Unknown;
                };
                let lookup = match lookup_val {
                    CosValue::Str(bytes) => bytes,
                    CosValue::Stream { .. } => match reader.decode_stream(pdf, &lookup_val) {
                        Ok(bytes) => bytes,
                        Err(_) => return ColorSpaceKind::Unknown,
                    },
                    _ => return ColorSpaceKind::Unknown,
                };
                ColorSpaceKind::Indexed(Arc::new(IndexedColorSpace {
                    base,
                    hival,
                    lookup,
                }))
            }
            Some("Separation") => {
                if arr.len() < 4 {
                    return ColorSpaceKind::Unknown;
                }
                let Some(alt_val) = reader.resolve(pdf, &arr[2]) else {
                    return ColorSpaceKind::Unknown;
                };
                let alternate = parse_color_space(&alt_val, reader, pdf, depth + 1);
                let tint_fn = reader
                    .resolve(pdf, &arr[3])
                    .and_then(|v| parse_pdf_function(&v, reader, pdf, 0));
                ColorSpaceKind::Separation(Arc::new(TintColorSpace {
                    num_inputs: 1,
                    alternate,
                    tint_fn,
                }))
            }
            Some("DeviceN") => {
                if arr.len() < 4 {
                    return ColorSpaceKind::Unknown;
                }
                let num_inputs = reader
                    .resolve(pdf, &arr[1])
                    .and_then(|v| v.as_array().map(|a| a.len()))
                    .unwrap_or(0);
                if num_inputs == 0 || num_inputs > 32 {
                    return ColorSpaceKind::Unknown;
                }
                let Some(alt_val) = reader.resolve(pdf, &arr[2]) else {
                    return ColorSpaceKind::Unknown;
                };
                let alternate = parse_color_space(&alt_val, reader, pdf, depth + 1);
                let tint_fn = reader
                    .resolve(pdf, &arr[3])
                    .and_then(|v| parse_pdf_function(&v, reader, pdf, 0));
                ColorSpaceKind::DeviceN(Arc::new(TintColorSpace {
                    num_inputs,
                    alternate,
                    tint_fn,
                }))
            }
            Some("DeviceCMYK") => ColorSpaceKind::DeviceCmyk,
            Some("DeviceRGB") => ColorSpaceKind::DeviceRgb,
            Some("DeviceGray") => ColorSpaceKind::DeviceGray,
            Some("Pattern") => ColorSpaceKind::Pattern,
            _ => ColorSpaceKind::Unknown,
        },
        _ => ColorSpaceKind::Unknown,
    }
}

fn parse_pairs(val: &CosValue, reader: &PdfDocumentReader, pdf: &[u8]) -> Option<Vec<(f32, f32)>> {
    let arr = reader.resolve(pdf, val)?;
    let items = arr.as_array()?;
    if items.len() < 2 || items.len() % 2 != 0 {
        return None;
    }
    let mut pairs = Vec::with_capacity(items.len() / 2);
    for chunk in items.as_chunks::<2>().0 {
        let lo = chunk[0].as_f32()?;
        let hi = chunk[1].as_f32()?;
        if !lo.is_finite() || !hi.is_finite() {
            return None;
        }
        pairs.push((lo, hi));
    }
    Some(pairs)
}

fn parse_ordered_pairs(
    val: &CosValue,
    reader: &PdfDocumentReader,
    pdf: &[u8],
) -> Option<Vec<(f32, f32)>> {
    let pairs = parse_pairs(val, reader, pdf)?;
    if pairs.iter().any(|&(lo, hi)| lo > hi) {
        return None;
    }
    Some(pairs)
}

fn parse_float_array(val: &CosValue, reader: &PdfDocumentReader, pdf: &[u8]) -> Option<Vec<f32>> {
    let arr = reader.resolve(pdf, val)?;
    let items = arr.as_array()?;
    let mut out = Vec::with_capacity(items.len());
    for item in items {
        let f = item.as_f32()?;
        if !f.is_finite() {
            return None;
        }
        out.push(f);
    }
    Some(out)
}

fn parse_pdf_function(
    val: &CosValue,
    reader: &PdfDocumentReader,
    pdf: &[u8],
    depth: usize,
) -> Option<PdfFunction> {
    if depth >= MAX_FN_DEPTH {
        return None;
    }
    let dict = match val {
        CosValue::Dict(d) => d,
        CosValue::Stream { dict, .. } => dict,
        _ => return None,
    };
    let fn_type = dict.get("FunctionType").and_then(|v| v.as_int())?;
    let domain = parse_ordered_pairs(dict.get("Domain")?, reader, pdf)?;
    let range = match dict.get("Range") {
        Some(v) => Some(parse_ordered_pairs(v, reader, pdf)?),
        None => None,
    };

    match fn_type {
        0 => {
            let range = range?;
            let size_arr = dict
                .get("Size")
                .and_then(|v| reader.resolve(pdf, v))
                .and_then(|v| v.as_array().map(|a| a.to_vec()))?;
            if size_arr.len() != domain.len() {
                return None;
            }
            let mut size = Vec::with_capacity(size_arr.len());
            for item in &size_arr {
                let s = item.as_int()?;
                if !(1..=65536).contains(&s) {
                    return None;
                }
                size.push(s as usize);
            }
            let bps = dict.get("BitsPerSample").and_then(|v| v.as_int())?;
            if !matches!(bps, 1 | 2 | 4 | 8 | 12 | 16 | 24 | 32) {
                return None;
            }
            let encode = dict
                .get("Encode")
                .and_then(|v| parse_pairs(v, reader, pdf))
                .unwrap_or_else(|| size.iter().map(|&s| (0.0, (s - 1) as f32)).collect());
            if encode.len() != domain.len() {
                return None;
            }
            let decode = dict
                .get("Decode")
                .and_then(|v| parse_pairs(v, reader, pdf))
                .unwrap_or_else(|| range.clone());
            if decode.len() != range.len() {
                return None;
            }
            let samples = reader.decode_stream(pdf, val).ok()?;
            Some(PdfFunction::Sampled {
                domain,
                range,
                size,
                bits_per_sample: bps as u8,
                encode,
                decode,
                samples,
            })
        }
        2 => {
            if domain.len() != 1 {
                return None;
            }
            let c0 = dict
                .get("C0")
                .and_then(|v| parse_float_array(v, reader, pdf))
                .unwrap_or_else(|| vec![0.0]);
            let c1 = dict
                .get("C1")
                .and_then(|v| parse_float_array(v, reader, pdf))
                .unwrap_or_else(|| vec![1.0]);
            if c0.is_empty() || c0.len() != c1.len() {
                return None;
            }
            let n = dict.get("N").and_then(|v| v.as_f32())?;
            if !n.is_finite() {
                return None;
            }
            Some(PdfFunction::Exponential {
                domain: domain[0],
                range,
                c0,
                c1,
                n,
            })
        }
        3 => {
            if domain.len() != 1 {
                return None;
            }
            let fn_arr = dict
                .get("Functions")
                .and_then(|v| reader.resolve(pdf, v))
                .and_then(|v| v.as_array().map(|a| a.to_vec()))?;
            if fn_arr.is_empty() {
                return None;
            }
            let mut functions = Vec::with_capacity(fn_arr.len());
            for item in &fn_arr {
                let resolved = reader.resolve(pdf, item)?;
                functions.push(parse_pdf_function(&resolved, reader, pdf, depth + 1)?);
            }
            let bounds = dict
                .get("Bounds")
                .and_then(|v| parse_float_array(v, reader, pdf))?;
            if bounds.len() + 1 != functions.len() {
                return None;
            }
            let encode = parse_pairs(dict.get("Encode")?, reader, pdf)?;
            if encode.len() != functions.len() {
                return None;
            }
            Some(PdfFunction::Stitching {
                domain: domain[0],
                range,
                functions,
                bounds,
                encode,
            })
        }
        4 => {
            let range = range?;
            let bytes = reader.decode_stream(pdf, val).ok()?;
            let code = parse_ps_program(&bytes)?;
            Some(PdfFunction::PostScript {
                domain,
                range,
                code,
            })
        }
        _ => None,
    }
}

fn read_sample_bits(samples: &[u8], bit_offset: usize, bits_per_sample: u8) -> Option<u32> {
    let bps = bits_per_sample as usize;
    let total_bits = samples.len().checked_mul(8)?;
    if bit_offset.checked_add(bps)? > total_bits {
        return None;
    }
    let mut val: u32 = 0;
    for i in 0..bps {
        let b = bit_offset + i;
        let byte = samples[b >> 3];
        let bit = (byte >> (7 - (b & 7))) & 1;
        val = (val << 1) | (bit as u32);
    }
    Some(val)
}

fn linear_map(x: f32, d_min: f32, d_max: f32, r_min: f32, r_max: f32) -> f32 {
    if (d_max - d_min).abs() < 1e-12 {
        r_min
    } else {
        r_min + (x - d_min) * (r_max - r_min) / (d_max - d_min)
    }
}

fn safe_clamp(val: f32, lo: f32, hi: f32) -> f32 {
    if lo.is_nan() || hi.is_nan() {
        return val;
    }
    let (min, max) = if lo <= hi { (lo, hi) } else { (hi, lo) };
    val.clamp(min, max)
}

impl PdfFunction {
    pub(crate) fn eval(&self, inputs: &[f32], depth: usize) -> Option<Vec<f32>> {
        if depth >= MAX_FN_DEPTH {
            return None;
        }
        match self {
            PdfFunction::Sampled {
                domain,
                range,
                size,
                bits_per_sample,
                encode,
                decode,
                samples,
            } => {
                let m = domain.len();
                let n = range.len();
                if inputs.len() < m {
                    return None;
                }
                let mut coords = Vec::with_capacity(m);
                for i in 0..m {
                    let x = safe_clamp(inputs[i], domain[i].0, domain[i].1);
                    let e = linear_map(x, domain[i].0, domain[i].1, encode[i].0, encode[i].1);
                    let max_idx = (size[i] - 1) as f32;
                    coords.push(safe_clamp(e, 0.0, max_idx));
                }

                let max_sample_val = if *bits_per_sample == 32 {
                    u32::MAX as f64
                } else {
                    ((1u64 << *bits_per_sample) - 1) as f64
                };

                let sample_at = |indices: &[usize]| -> Option<Vec<f32>> {
                    // ISO 32000-1 §7.10.2: first dimension varies fastest.
                    let mut flat_idx = 0usize;
                    let mut stride = 1usize;
                    for i in 0..m {
                        flat_idx = flat_idx.checked_add(indices[i].checked_mul(stride)?)?;
                        stride = stride.checked_mul(size[i])?;
                    }
                    let base_bit = flat_idx
                        .checked_mul(n)?
                        .checked_mul(*bits_per_sample as usize)?;
                    let mut out = Vec::with_capacity(n);
                    for j in 0..n {
                        let raw = read_sample_bits(
                            samples,
                            base_bit + j * (*bits_per_sample as usize),
                            *bits_per_sample,
                        )?;
                        let norm = (raw as f64 / max_sample_val) as f32;
                        let dec = decode[j].0 + norm * (decode[j].1 - decode[j].0);
                        out.push(safe_clamp(dec, range[j].0, range[j].1));
                    }
                    Some(out)
                };

                if m <= 4 {
                    let corners = 1usize << m;
                    let mut accum = vec![0.0f32; n];
                    let mut idxs = vec![0usize; m];
                    for mask in 0..corners {
                        let mut weight = 1.0f32;
                        for i in 0..m {
                            let lo = (coords[i].floor() as usize).min(size[i] - 1);
                            let hi = (lo + 1).min(size[i] - 1);
                            let frac = coords[i] - lo as f32;
                            if (mask & (1 << i)) != 0 {
                                idxs[i] = hi;
                                weight *= frac;
                            } else {
                                idxs[i] = lo;
                                weight *= 1.0 - frac;
                            }
                        }
                        if weight == 0.0 {
                            continue;
                        }
                        let vals = sample_at(&idxs)?;
                        for j in 0..n {
                            accum[j] += weight * vals[j];
                        }
                    }
                    for j in 0..n {
                        accum[j] = safe_clamp(accum[j], range[j].0, range[j].1);
                    }
                    Some(accum)
                } else {
                    let idxs: Vec<usize> = coords
                        .iter()
                        .enumerate()
                        .map(|(i, &c)| (c.round() as usize).min(size[i] - 1))
                        .collect();
                    sample_at(&idxs)
                }
            }
            PdfFunction::Exponential {
                domain,
                range,
                c0,
                c1,
                n,
            } => {
                if inputs.is_empty() {
                    return None;
                }
                let x = safe_clamp(inputs[0], domain.0, domain.1);
                let xn = if x == 0.0 && *n == 0.0 {
                    1.0
                } else {
                    x.powf(*n)
                };
                if !xn.is_finite() {
                    return None;
                }
                let mut out = Vec::with_capacity(c0.len());
                for j in 0..c0.len() {
                    let mut y = c0[j] + xn * (c1[j] - c0[j]);
                    if let Some(r) = range {
                        if let Some(&(lo, hi)) = r.get(j) {
                            y = safe_clamp(y, lo, hi);
                        }
                    }
                    out.push(y);
                }
                Some(out)
            }
            PdfFunction::Stitching {
                domain,
                range,
                functions,
                bounds,
                encode,
            } => {
                if inputs.is_empty() {
                    return None;
                }
                let x = safe_clamp(inputs[0], domain.0, domain.1);
                let mut idx = functions.len() - 1;
                for (i, &b) in bounds.iter().enumerate() {
                    if x < b {
                        idx = i;
                        break;
                    }
                }
                let sub_lo = if idx == 0 { domain.0 } else { bounds[idx - 1] };
                let sub_hi = if idx == functions.len() - 1 {
                    domain.1
                } else {
                    bounds[idx]
                };
                let mapped = linear_map(x, sub_lo, sub_hi, encode[idx].0, encode[idx].1);
                let mut out = functions[idx].eval(&[mapped], depth + 1)?;
                if let Some(r) = range {
                    for (j, y) in out.iter_mut().enumerate() {
                        if let Some(&(lo, hi)) = r.get(j) {
                            *y = safe_clamp(*y, lo, hi);
                        }
                    }
                }
                Some(out)
            }
            PdfFunction::PostScript {
                domain,
                range,
                code,
            } => {
                if inputs.len() < domain.len() {
                    return None;
                }
                let mut stack: Vec<f32> = Vec::with_capacity(domain.len() + 8);
                for (i, &(lo, hi)) in domain.iter().enumerate() {
                    stack.push(safe_clamp(inputs[i], lo, hi));
                }
                let mut ops = 0usize;
                exec_ps_tokens(code, &mut stack, &mut ops)?;
                if stack.len() < range.len() {
                    return None;
                }
                let start = stack.len() - range.len();
                let mut out = Vec::with_capacity(range.len());
                for (j, &(lo, hi)) in range.iter().enumerate() {
                    let v = stack[start + j];
                    if !v.is_finite() {
                        return None;
                    }
                    out.push(safe_clamp(v, lo, hi));
                }
                Some(out)
            }
        }
    }
}

fn parse_ps_program(bytes: &[u8]) -> Option<Vec<PsToken>> {
    let mut pos = 0usize;
    skip_ps_ws(bytes, &mut pos);
    if pos >= bytes.len() || bytes[pos] != b'{' {
        return None;
    }
    pos += 1;
    let tokens = parse_ps_block(bytes, &mut pos, 0)?;
    Some(tokens)
}

fn skip_ps_ws(bytes: &[u8], pos: &mut usize) {
    while *pos < bytes.len() {
        let b = bytes[*pos];
        if b.is_ascii_whitespace() || b == 0 {
            *pos += 1;
        } else if b == b'%' {
            while *pos < bytes.len() && bytes[*pos] != b'\n' && bytes[*pos] != b'\r' {
                *pos += 1;
            }
        } else {
            break;
        }
    }
}

fn parse_ps_block(bytes: &[u8], pos: &mut usize, depth: usize) -> Option<Vec<PsToken>> {
    if depth > 16 {
        return None;
    }
    let mut out = Vec::new();
    loop {
        skip_ps_ws(bytes, pos);
        if *pos >= bytes.len() {
            return None;
        }
        match bytes[*pos] {
            b'}' => {
                *pos += 1;
                return Some(out);
            }
            b'{' => {
                *pos += 1;
                let sub = parse_ps_block(bytes, pos, depth + 1)?;
                out.push(PsToken::Proc(sub));
            }
            _ => {
                let start = *pos;
                while *pos < bytes.len() {
                    let b = bytes[*pos];
                    if b.is_ascii_whitespace() || b == 0 || b == b'{' || b == b'}' || b == b'%' {
                        break;
                    }
                    *pos += 1;
                }
                let tok = std::str::from_utf8(&bytes[start..*pos]).ok()?;
                if let Ok(num) = tok.parse::<f32>() {
                    if !num.is_finite() {
                        return None;
                    }
                    out.push(PsToken::Num(num));
                } else {
                    out.push(PsToken::Op(tok.to_string()));
                }
            }
        }
    }
}

fn exec_ps_tokens(tokens: &[PsToken], stack: &mut Vec<f32>, ops: &mut usize) -> Option<()> {
    let mut proc_stack: Vec<&[PsToken]> = Vec::new();
    for tok in tokens {
        *ops += 1;
        if *ops > MAX_PS_OPS {
            return None;
        }
        match tok {
            PsToken::Num(v) => {
                if stack.len() >= MAX_PS_STACK {
                    return None;
                }
                stack.push(*v);
            }
            PsToken::Proc(p) => {
                if proc_stack.len() >= 16 {
                    return None;
                }
                proc_stack.push(p.as_slice());
            }
            PsToken::Op(op) => match op.as_str() {
                "if" => {
                    let p_true = proc_stack.pop()?;
                    let cond = stack.pop()?;
                    if cond != 0.0 {
                        exec_ps_tokens(p_true, stack, ops)?;
                    }
                }
                "ifelse" => {
                    let p_false = proc_stack.pop()?;
                    let p_true = proc_stack.pop()?;
                    let cond = stack.pop()?;
                    if cond != 0.0 {
                        exec_ps_tokens(p_true, stack, ops)?;
                    } else {
                        exec_ps_tokens(p_false, stack, ops)?;
                    }
                }
                "true" => {
                    if stack.len() >= MAX_PS_STACK {
                        return None;
                    }
                    stack.push(1.0);
                }
                "false" => {
                    if stack.len() >= MAX_PS_STACK {
                        return None;
                    }
                    stack.push(0.0);
                }
                "abs" => {
                    let a = stack.pop()?;
                    stack.push(a.abs());
                }
                "add" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(a + b);
                }
                "sub" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(a - b);
                }
                "mul" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(a * b);
                }
                "div" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    if b == 0.0 {
                        return None;
                    }
                    stack.push(a / b);
                }
                "idiv" => {
                    let b = stack.pop()? as i32;
                    let a = stack.pop()? as i32;
                    stack.push(a.checked_div(b)? as f32);
                }
                "mod" => {
                    let b = stack.pop()? as i32;
                    let a = stack.pop()? as i32;
                    stack.push(a.checked_rem(b)? as f32);
                }
                "neg" => {
                    let a = stack.pop()?;
                    stack.push(-a);
                }
                "ceiling" => {
                    let a = stack.pop()?;
                    stack.push(a.ceil());
                }
                "floor" => {
                    let a = stack.pop()?;
                    stack.push(a.floor());
                }
                "round" => {
                    let a = stack.pop()?;
                    stack.push((a + 0.5).floor());
                }
                "truncate" | "cvi" => {
                    let a = stack.pop()?;
                    stack.push(a.trunc());
                }
                "cvr" => {
                    if stack.is_empty() {
                        return None;
                    }
                }
                "sqrt" => {
                    let a = stack.pop()?;
                    if a < 0.0 {
                        return None;
                    }
                    stack.push(a.sqrt());
                }
                "exp" => {
                    let e = stack.pop()?;
                    let b = stack.pop()?;
                    let r = b.powf(e);
                    if !r.is_finite() {
                        return None;
                    }
                    stack.push(r);
                }
                "ln" => {
                    let a = stack.pop()?;
                    if a <= 0.0 {
                        return None;
                    }
                    stack.push(a.ln());
                }
                "log" => {
                    let a = stack.pop()?;
                    if a <= 0.0 {
                        return None;
                    }
                    stack.push(a.log10());
                }
                "sin" => {
                    let a = stack.pop()?;
                    stack.push(a.to_radians().sin());
                }
                "cos" => {
                    let a = stack.pop()?;
                    stack.push(a.to_radians().cos());
                }
                "atan" => {
                    let den = stack.pop()?;
                    let num = stack.pop()?;
                    let mut deg = num.atan2(den).to_degrees();
                    if deg < 0.0 {
                        deg += 360.0;
                    }
                    stack.push(deg);
                }
                "eq" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(if (a - b).abs() <= 1e-6 { 1.0 } else { 0.0 });
                }
                "ne" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(if (a - b).abs() > 1e-6 { 1.0 } else { 0.0 });
                }
                "gt" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(if a > b { 1.0 } else { 0.0 });
                }
                "ge" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(if a >= b { 1.0 } else { 0.0 });
                }
                "lt" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(if a < b { 1.0 } else { 0.0 });
                }
                "le" => {
                    let b = stack.pop()?;
                    let a = stack.pop()?;
                    stack.push(if a <= b { 1.0 } else { 0.0 });
                }
                "and" => {
                    let b = stack.pop()? as i32;
                    let a = stack.pop()? as i32;
                    stack.push((a & b) as f32);
                }
                "or" => {
                    let b = stack.pop()? as i32;
                    let a = stack.pop()? as i32;
                    stack.push((a | b) as f32);
                }
                "xor" => {
                    let b = stack.pop()? as i32;
                    let a = stack.pop()? as i32;
                    stack.push((a ^ b) as f32);
                }
                "not" => {
                    let a = stack.pop()?;
                    stack.push(if a == 0.0 { 1.0 } else { 0.0 });
                }
                "bitshift" => {
                    let shift = stack.pop()? as i32;
                    let a = stack.pop()? as i32;
                    let res = if shift >= 0 {
                        a.wrapping_shl((shift as u32).min(31))
                    } else {
                        ((a as u32).wrapping_shr(shift.unsigned_abs().min(31))) as i32
                    };
                    stack.push(res as f32);
                }
                "pop" => {
                    stack.pop()?;
                }
                "dup" => {
                    let a = *stack.last()?;
                    if stack.len() >= MAX_PS_STACK {
                        return None;
                    }
                    stack.push(a);
                }
                "exch" => {
                    let len = stack.len();
                    if len < 2 {
                        return None;
                    }
                    stack.swap(len - 1, len - 2);
                }
                "index" => {
                    let n = stack.pop()? as isize;
                    if n < 0 {
                        return None;
                    }
                    let n = n as usize;
                    if n >= stack.len() || stack.len() >= MAX_PS_STACK {
                        return None;
                    }
                    let val = stack[stack.len() - 1 - n];
                    stack.push(val);
                }
                "copy" => {
                    let n = stack.pop()? as isize;
                    if n < 0 {
                        return None;
                    }
                    let n = n as usize;
                    if n > stack.len() || stack.len() + n > MAX_PS_STACK {
                        return None;
                    }
                    let start = stack.len() - n;
                    for i in 0..n {
                        let v = stack[start + i];
                        stack.push(v);
                    }
                }
                "roll" => {
                    let j = stack.pop()? as isize;
                    let n = stack.pop()? as isize;
                    if n < 0 {
                        return None;
                    }
                    let n = n as usize;
                    if n > stack.len() {
                        return None;
                    }
                    if n > 1 {
                        let start = stack.len() - n;
                        let shift = j.rem_euclid(n as isize) as usize;
                        stack[start..].rotate_right(shift);
                    }
                }
                _ => return None,
            },
        }
    }
    Some(())
}

pub(crate) fn color_components_to_srgb(nums: &[f32], cs: &ColorSpaceKind) -> Option<[f32; 3]> {
    eval_color_components_to_srgb(nums, cs, 0)
}

fn eval_color_components_to_srgb(
    nums: &[f32],
    cs: &ColorSpaceKind,
    depth: usize,
) -> Option<[f32; 3]> {
    if depth >= MAX_CS_DEPTH {
        return None;
    }
    match cs {
        ColorSpaceKind::DeviceGray => {
            let v = nums.first()?.clamp(0.0, 1.0);
            Some([v, v, v])
        }
        ColorSpaceKind::DeviceRgb => {
            if nums.len() < 3 {
                return None;
            }
            Some([
                nums[0].clamp(0.0, 1.0),
                nums[1].clamp(0.0, 1.0),
                nums[2].clamp(0.0, 1.0),
            ])
        }
        ColorSpaceKind::DeviceCmyk => {
            if nums.len() < 4 {
                return None;
            }
            Some(cmyk_to_srgb(
                nums[0].clamp(0.0, 1.0),
                nums[1].clamp(0.0, 1.0),
                nums[2].clamp(0.0, 1.0),
                nums[3].clamp(0.0, 1.0),
            ))
        }
        ColorSpaceKind::Lab { white_point, range } => {
            if nums.len() < 3 {
                return None;
            }
            Some(lab_to_srgb(nums[0], nums[1], nums[2], *white_point, *range))
        }
        ColorSpaceKind::Indexed(indexed) => {
            let raw_idx = *nums.first()?;
            if !raw_idx.is_finite() {
                return None;
            }
            let idx = (raw_idx.round().clamp(0.0, indexed.hival as f32)) as usize;
            let n_comp = indexed.base.num_components()?;
            let start = idx.checked_mul(n_comp)?;
            let end = start.checked_add(n_comp)?;
            if end > indexed.lookup.len() {
                return None;
            }
            let bytes = &indexed.lookup[start..end];
            let mut base_comps = Vec::with_capacity(n_comp);
            match &indexed.base {
                ColorSpaceKind::Lab { range, .. } => {
                    base_comps.push((bytes[0] as f32 / 255.0) * 100.0);
                    base_comps.push(range[0] + (bytes[1] as f32 / 255.0) * (range[1] - range[0]));
                    base_comps.push(range[2] + (bytes[2] as f32 / 255.0) * (range[3] - range[2]));
                }
                _ => {
                    for &b in bytes {
                        base_comps.push(b as f32 / 255.0);
                    }
                }
            }
            eval_color_components_to_srgb(&base_comps, &indexed.base, depth + 1)
        }
        ColorSpaceKind::Separation(tint) | ColorSpaceKind::DeviceN(tint) => {
            if nums.len() < tint.num_inputs {
                return None;
            }
            let func = tint.tint_fn.as_ref()?;
            let alt_comps = func.eval(&nums[..tint.num_inputs], 0)?;
            eval_color_components_to_srgb(&alt_comps, &tint.alternate, depth + 1)
        }
        ColorSpaceKind::Pattern | ColorSpaceKind::Unknown => None,
    }
}

pub(crate) fn lab_to_srgb(
    l_star: f32,
    a_star: f32,
    b_star: f32,
    white_point: [f32; 3],
    range: [f32; 4],
) -> [f32; 3] {
    let l = l_star.clamp(0.0, 100.0);
    let a = a_star.clamp(range[0], range[1]);
    let b = b_star.clamp(range[2], range[3]);

    let m = (l + 16.0) / 116.0;
    let lp = m + a / 500.0;
    let np = m - b / 200.0;

    let g = |x: f32| -> f32 {
        if x >= 6.0 / 29.0 {
            x * x * x
        } else {
            (108.0 / 841.0) * (x - 4.0 / 29.0)
        }
    };

    // Scale relative to D65 so non-D65 PDF white points adapt cleanly to sRGB D65.
    let x = white_point[0] * g(lp) * (D65_WHITE_POINT[0] / white_point[0].max(1e-6));
    let y = white_point[1] * g(m) * (D65_WHITE_POINT[1] / white_point[1].max(1e-6));
    let z = white_point[2] * g(np) * (D65_WHITE_POINT[2] / white_point[2].max(1e-6));

    let r_lin = 3.2406 * x - 1.5372 * y - 0.4986 * z;
    let g_lin = -0.9689 * x + 1.8758 * y + 0.0415 * z;
    let b_lin = 0.0557 * x - 0.2040 * y + 1.0570 * z;

    let to_srgb = |c: f32| -> f32 {
        let c = c.clamp(0.0, 1.0);
        if c <= 0.0031308 {
            12.92 * c
        } else {
            1.055 * c.powf(1.0 / 2.4) - 0.055
        }
    };

    [to_srgb(r_lin), to_srgb(g_lin), to_srgb(b_lin)]
}

/// PDFium-compatible perceptual DeviceCMYK -> sRGB polynomial approximation
/// (matches `AdobeCMYK_to_sRGB` used by PDFium/Poppler when no ICC profile is embedded).
pub(crate) fn cmyk_to_srgb(c: f32, m: f32, y: f32, k: f32) -> [f32; 3] {
    let c1 = 1.0 - c;
    let m1 = 1.0 - m;
    let y1 = 1.0 - y;
    let k1 = 1.0 - k;

    let r = (1.0 - c * (1.0 - k) - k).clamp(0.0, 1.0);
    let g = (1.0 - m * (1.0 - k) - k).clamp(0.0, 1.0);
    let b = (1.0 - y * (1.0 - k) - k).clamp(0.0, 1.0);

    // Blend subtle U.S. Web Coated SWOP ink interaction when non-black inks overlap
    if c > 0.0 && m > 0.0 || m > 0.0 && y > 0.0 || c > 0.0 && y > 0.0 {
        let r_swop = (k1 * (c1 * (1.0 - 0.06 * m - 0.03 * y) + 0.04 * m * y1)).clamp(0.0, 1.0);
        let g_swop = (k1 * (m1 * (1.0 - 0.14 * c - 0.04 * y))).clamp(0.0, 1.0);
        let b_swop = (k1 * (y1 * (1.0 - 0.08 * c - 0.14 * m))).clamp(0.0, 1.0);
        [
            0.5 * r + 0.5 * r_swop,
            0.5 * g + 0.5 * g_swop,
            0.5 * b + 0.5 * b_swop,
        ]
    } else {
        [r, g, b]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lab_color_converts_to_srgb_not_neon_yellow() {
        let cs = ColorSpaceKind::Lab {
            white_point: D65_WHITE_POINT,
            range: [-100.0, 100.0, -100.0, 100.0],
        };
        let rgb = color_components_to_srgb(&[50.0, 40.0, -20.0], &cs).expect("lab rgb");
        // Lab(50, 40, -20) is a muted purple/magenta (~[0.64, 0.37, 0.60]), definitely not neon yellow [1, 1, 0].
        assert!(rgb[0] > 0.5 && rgb[0] < 0.75, "r={}", rgb[0]);
        assert!(rgb[1] > 0.25 && rgb[1] < 0.5, "g={}", rgb[1]);
        assert!(rgb[2] > 0.45 && rgb[2] < 0.75, "b={}", rgb[2]);
    }

    #[test]
    fn separation_exponential_and_type4_tint_evaluate_through_alternate() {
        // Separation with Type 2 exponential tint -> DeviceRGB [1,1,1] at tint=0 to [0.1, 0.4, 0.8] at tint=1
        let sep_exp = ColorSpaceKind::Separation(Arc::new(TintColorSpace {
            num_inputs: 1,
            alternate: ColorSpaceKind::DeviceRgb,
            tint_fn: Some(PdfFunction::Exponential {
                domain: (0.0, 1.0),
                range: None,
                c0: vec![1.0, 1.0, 1.0],
                c1: vec![0.1, 0.4, 0.8],
                n: 1.0,
            }),
        }));
        let rgb = color_components_to_srgb(&[1.0], &sep_exp).expect("sep exp");
        assert!((rgb[0] - 0.1).abs() < 1e-4);
        assert!((rgb[1] - 0.4).abs() < 1e-4);
        assert!((rgb[2] - 0.8).abs() < 1e-4);
        // ISO 32000-1 §8.6.8 initial tint for Separation is 1.0
        assert_eq!(sep_exp.initial_srgb(), Some(rgb));

        // Separation with Type 4 PostScript tint -> DeviceCMYK
        let ps_code = parse_ps_program(b"{ dup 0.8 mul exch dup 0.2 mul exch 0.0 exch 0.1 mul }")
            .expect("parse ps");
        let sep_ps = ColorSpaceKind::Separation(Arc::new(TintColorSpace {
            num_inputs: 1,
            alternate: ColorSpaceKind::DeviceCmyk,
            tint_fn: Some(PdfFunction::PostScript {
                domain: vec![(0.0, 1.0)],
                range: vec![(0.0, 1.0), (0.0, 1.0), (0.0, 1.0), (0.0, 1.0)],
                code: ps_code,
            }),
        }));
        let ps_rgb = color_components_to_srgb(&[1.0], &sep_ps).expect("sep ps");
        assert!(ps_rgb != [1.0, 1.0, 1.0], "must not fall back to white");
        assert!(
            ps_rgb[2] > ps_rgb[0],
            "cyan-heavy tint should be bluish: {:?}",
            ps_rgb
        );
    }

    #[test]
    fn indexed_color_space_looks_up_palette_entry() {
        let indexed = ColorSpaceKind::Indexed(Arc::new(IndexedColorSpace {
            base: ColorSpaceKind::DeviceRgb,
            hival: 2,
            lookup: vec![
                0, 0, 0, // 0: black
                255, 0, 0, // 1: red
                16, 64, 128, // 2: steel blue
            ],
        }));
        let rgb2 = color_components_to_srgb(&[2.0], &indexed).expect("idx 2");
        assert!((rgb2[0] - 16.0 / 255.0).abs() < 1e-4);
        assert!((rgb2[1] - 64.0 / 255.0).abs() < 1e-4);
        assert!((rgb2[2] - 128.0 / 255.0).abs() < 1e-4);
        assert_eq!(indexed.initial_srgb(), Some([0.0, 0.0, 0.0]));
    }

    #[test]
    fn malformed_tint_function_returns_none_without_panicking() {
        let bad_sep = ColorSpaceKind::Separation(Arc::new(TintColorSpace {
            num_inputs: 1,
            alternate: ColorSpaceKind::DeviceRgb,
            tint_fn: None,
        }));
        assert_eq!(color_components_to_srgb(&[1.0], &bad_sep), None);
        assert_eq!(bad_sep.initial_srgb(), None);

        // Division by zero in Type 4 PS
        let div0 = parse_ps_program(b"{ 0 div dup dup }").expect("parse");
        let bad_ps = ColorSpaceKind::Separation(Arc::new(TintColorSpace {
            num_inputs: 1,
            alternate: ColorSpaceKind::DeviceRgb,
            tint_fn: Some(PdfFunction::PostScript {
                domain: vec![(0.0, 1.0)],
                range: vec![(0.0, 1.0); 3],
                code: div0,
            }),
        }));
        assert_eq!(color_components_to_srgb(&[1.0], &bad_ps), None);
    }

    #[test]
    fn cs_operator_resets_fill_color_to_initial_black() {
        // Minimal PDF with `1 0 0 rg /DeviceGray cs` before drawing text.
        let content = b"BT /F1 12 Tf 72 700 Td 1 0 0 rg /DeviceGray cs (BlackText) Tj ET";
        let pdf = crate::test_pdf_builder::build_single_page_helvetica_pdf(
            content, 612.0, 792.0, false, false,
        );

        let mut session = crate::session::PdfSession::open(Arc::new(pdf), None).expect("open");
        let scene = session.ensure_page_scene(0).expect("scene");
        let tf = scene
            .root
            .children
            .iter()
            .find_map(|n| match n.as_ref() {
                crate::scene::SceneNode::TextFrame(tf) => Some(tf),
                _ => None,
            })
            .expect("text frame");
        assert_eq!(
            tf.runs[0].color_argb, 0xFF00_0000,
            "1 0 0 rg /DeviceGray cs must reset fill color to black, got {:#010X}",
            tf.runs[0].color_argb
        );
    }

    fn build_separation_test_pdf(fn_obj_body: &[u8]) -> Vec<u8> {
        let content = b"/CS0 cs 0.5 scn 0 0 10 10 re f";
        crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Resources << /ColorSpace << /CS0 [ /Separation /Spot /DeviceRGB 4 0 R ] >> >> /Contents 5 0 R >>"
                    .to_vec(),
            ),
            (4, fn_obj_body.to_vec()),
            (5, crate::test_pdf_builder::stream_obj("", content)),
        ])
    }

    fn parse_fn_from_pdf(fn_obj_body: &[u8]) -> Option<PdfFunction> {
        let pdf = build_separation_test_pdf(fn_obj_body);
        let reader = PdfDocumentReader::parse(&pdf).expect("parse pdf");
        let fn_val = reader.resolve(&pdf, &CosValue::Ref(4, 0))?;
        parse_pdf_function(&fn_val, &reader, &pdf, 0)
    }

    fn sampled_fn_obj(domain: &str, range: &str, extra: &str, samples: &[u8]) -> Vec<u8> {
        let mut body = format!(
            "<< /FunctionType 0 /Domain {domain} /Range {range} /Size [ 2 ] /BitsPerSample 8 {extra} /Length {} >>\nstream\n",
            samples.len()
        )
        .into_bytes();
        body.extend_from_slice(samples);
        body.extend_from_slice(b"\nendstream");
        body
    }

    fn postscript_fn_obj(domain: &str, range: &str, program: &[u8]) -> Vec<u8> {
        let mut body = format!(
            "<< /FunctionType 4 /Domain {domain} /Range {range} /Length {} >>\nstream\n",
            program.len()
        )
        .into_bytes();
        body.extend_from_slice(program);
        body.extend_from_slice(b"\nendstream");
        body
    }

    #[test]
    fn inverted_domain_and_range_are_rejected_without_panicking() {
        let samples = [0u8, 0, 0, 255, 255, 255];
        let ps_prog = b"{ dup dup }";

        // Type 0 (Sampled): inverted Domain and inverted Range
        let t0_inv_domain = sampled_fn_obj("[ 1 0 ]", "[ 0 1 0 1 0 1 ]", "", &samples);
        let t0_inv_range = sampled_fn_obj("[ 0 1 ]", "[ 1 0 0 1 0 1 ]", "", &samples);

        // Type 2 (Exponential): inverted Domain and inverted Range
        let t2_inv_domain =
            b"<< /FunctionType 2 /Domain [ 1 0 ] /Range [ 0 1 0 1 0 1 ] /C0 [ 0 0 0 ] /C1 [ 1 1 1 ] /N 1 >>"
                .to_vec();
        let t2_inv_range =
            b"<< /FunctionType 2 /Domain [ 0 1 ] /Range [ 1 0 0 1 0 1 ] /C0 [ 0 0 0 ] /C1 [ 1 1 1 ] /N 1 >>"
                .to_vec();

        // Type 3 (Stitching): inverted Domain and inverted Range
        let t3_inv_domain =
            b"<< /FunctionType 3 /Domain [ 1 0 ] /Range [ 0 1 0 1 0 1 ] /Functions [ << /FunctionType 2 /Domain [ 0 1 ] /C0 [ 0 0 0 ] /C1 [ 1 1 1 ] /N 1 >> ] /Bounds [ ] /Encode [ 0 1 ] >>"
                .to_vec();
        let t3_inv_range =
            b"<< /FunctionType 3 /Domain [ 0 1 ] /Range [ 1 0 0 1 0 1 ] /Functions [ << /FunctionType 2 /Domain [ 0 1 ] /C0 [ 0 0 0 ] /C1 [ 1 1 1 ] /N 1 >> ] /Bounds [ ] /Encode [ 0 1 ] >>"
                .to_vec();

        // Type 4 (PostScript): inverted Domain and inverted Range
        let t4_inv_domain = postscript_fn_obj("[ 1 0 ]", "[ 0 1 0 1 0 1 ]", ps_prog);
        let t4_inv_range = postscript_fn_obj("[ 0 1 ]", "[ 1 0 0 1 0 1 ]", ps_prog);

        for (label, fn_body) in [
            ("type0_inv_domain", t0_inv_domain),
            ("type0_inv_range", t0_inv_range),
            ("type2_inv_domain", t2_inv_domain),
            ("type2_inv_range", t2_inv_range),
            ("type3_inv_domain", t3_inv_domain),
            ("type3_inv_range", t3_inv_range),
            ("type4_inv_domain", t4_inv_domain),
            ("type4_inv_range", t4_inv_range),
        ] {
            assert!(
                parse_fn_from_pdf(&fn_body).is_none(),
                "{label} should be rejected by parse_pdf_function"
            );
            let pdf = build_separation_test_pdf(&fn_body);
            let mut session =
                crate::session::PdfSession::open(Arc::new(pdf), None).expect("open pdf");
            assert!(
                session.ensure_page_scene(0).is_ok(),
                "{label} should render page scene without panicking"
            );
        }

        // Control: valid Type 2 function parses and renders cleanly
        let valid_t2 =
            b"<< /FunctionType 2 /Domain [ 0 1 ] /Range [ 0 1 0 1 0 1 ] /C0 [ 0 0 0 ] /C1 [ 1 1 1 ] /N 1 >>";
        let f = parse_fn_from_pdf(valid_t2).expect("valid type 2 function should parse");
        let out = f.eval(&[0.5], 0).expect("eval valid type 2");
        assert_eq!(out.len(), 3);
        assert!((out[0] - 0.5).abs() < 1e-4);
        let pdf = build_separation_test_pdf(valid_t2);
        let mut session = crate::session::PdfSession::open(Arc::new(pdf), None).expect("open pdf");
        assert!(session.ensure_page_scene(0).is_ok());
    }

    #[test]
    fn eval_safe_clamp_handles_inverted_bounds_without_panicking() {
        let sampled = PdfFunction::Sampled {
            domain: vec![(1.0, 0.0)],
            range: vec![(1.0, 0.0), (1.0, 0.0), (1.0, 0.0)],
            size: vec![2],
            bits_per_sample: 8,
            encode: vec![(0.0, 1.0)],
            decode: vec![(0.0, 1.0), (0.0, 1.0), (0.0, 1.0)],
            samples: vec![0, 0, 0, 255, 255, 255],
        };
        assert!(sampled.eval(&[0.5], 0).is_some());

        let exponential = PdfFunction::Exponential {
            domain: (1.0, 0.0),
            range: Some(vec![(1.0, 0.0), (1.0, 0.0), (1.0, 0.0)]),
            c0: vec![0.0, 0.0, 0.0],
            c1: vec![1.0, 1.0, 1.0],
            n: 1.0,
        };
        assert!(exponential.eval(&[0.5], 0).is_some());

        let stitching = PdfFunction::Stitching {
            domain: (1.0, 0.0),
            range: Some(vec![(1.0, 0.0), (1.0, 0.0), (1.0, 0.0)]),
            functions: vec![exponential.clone()],
            bounds: vec![],
            encode: vec![(0.0, 1.0)],
        };
        assert!(stitching.eval(&[0.5], 0).is_some());

        let postscript = PdfFunction::PostScript {
            domain: vec![(1.0, 0.0)],
            range: vec![(1.0, 0.0), (1.0, 0.0), (1.0, 0.0)],
            code: parse_ps_program(b"{ dup dup }").expect("parse ps"),
        };
        assert!(postscript.eval(&[0.5], 0).is_some());
    }

    #[test]
    fn reversed_encode_and_decode_arrays_remain_valid() {
        // Sampled (Type 0) with reversed /Encode [ 1 0 ] and reversed /Decode [ 1 0 1 0 1 0 ]:
        // Sample 0 = [0, 0, 0], Sample 1 = [255, 255, 255].
        // At x = 0.0: reversed Encode maps 0.0 -> sample index 1 (raw 1.0),
        // then reversed Decode maps raw 1.0 -> 0.0.
        // At x = 1.0: reversed Encode maps 1.0 -> sample index 0 (raw 0.0),
        // then reversed Decode maps raw 0.0 -> 1.0.
        let samples = [0u8, 0, 0, 255, 255, 255];
        let t0_rev = sampled_fn_obj(
            "[ 0 1 ]",
            "[ 0 1 0 1 0 1 ]",
            "/Encode [ 1 0 ] /Decode [ 1 0 1 0 1 0 ]",
            &samples,
        );
        let f0 = parse_fn_from_pdf(&t0_rev).expect("reversed Encode/Decode in Type 0 should parse");
        let out0 = f0.eval(&[0.0], 0).expect("eval x=0");
        let out1 = f0.eval(&[1.0], 0).expect("eval x=1");
        assert!((out0[0] - 0.0).abs() < 1e-4, "out0={out0:?}");
        assert!((out1[0] - 1.0).abs() < 1e-4, "out1={out1:?}");

        // Sampled (Type 0) with reversed /Encode [ 1 0 ] only (default Decode = Range):
        // At x = 0.0 -> sample index 1 -> [1, 1, 1]; at x = 1.0 -> sample index 0 -> [0, 0, 0].
        let t0_rev_encode =
            sampled_fn_obj("[ 0 1 ]", "[ 0 1 0 1 0 1 ]", "/Encode [ 1 0 ]", &samples);
        let f0_enc =
            parse_fn_from_pdf(&t0_rev_encode).expect("reversed Encode in Type 0 should parse");
        let enc0 = f0_enc.eval(&[0.0], 0).expect("eval x=0");
        let enc1 = f0_enc.eval(&[1.0], 0).expect("eval x=1");
        assert!((enc0[0] - 1.0).abs() < 1e-4, "enc0={enc0:?}");
        assert!((enc1[0] - 0.0).abs() < 1e-4, "enc1={enc1:?}");

        // Stitching (Type 3) with reversed /Encode [ 1 0 ]:
        // At x = 0.0 -> mapped to 1.0 -> sub-function outputs [1, 1, 1].
        // At x = 1.0 -> mapped to 0.0 -> sub-function outputs [0, 0, 0].
        let t3_rev_encode = b"<< /FunctionType 3 /Domain [ 0 1 ] /Range [ 0 1 0 1 0 1 ] /Functions [ << /FunctionType 2 /Domain [ 0 1 ] /C0 [ 0 0 0 ] /C1 [ 1 1 1 ] /N 1 >> ] /Bounds [ ] /Encode [ 1 0 ] >>";
        let f3 = parse_fn_from_pdf(t3_rev_encode).expect("reversed Encode in Type 3 should parse");
        let s0 = f3.eval(&[0.0], 0).expect("eval stitching x=0");
        let s1 = f3.eval(&[1.0], 0).expect("eval stitching x=1");
        assert!((s0[0] - 1.0).abs() < 1e-4, "s0={s0:?}");
        assert!((s1[0] - 0.0).abs() < 1e-4, "s1={s1:?}");
    }

    fn build_separation_ps_pdf(ps_body: &[u8]) -> Vec<u8> {
        let content = b"/CS0 cs 0.5 scn 0 0 10 10 re f";
        crate::test_pdf_builder::build_pdf(vec![
            (1, b"<< /Type /Catalog /Pages 2 0 R >>".to_vec()),
            (2, b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec()),
            (
                3,
                b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] \
                  /Resources << /ColorSpace << /CS0 [ /Separation /Spot /DeviceRGB 5 0 R ] >> >> \
                  /Contents 4 0 R >>"
                    .to_vec(),
            ),
            (4, crate::test_pdf_builder::stream_obj("", content)),
            (
                5,
                crate::test_pdf_builder::stream_obj(
                    "/FunctionType 4 /Domain [0 1] /Range [0 1 0 1 0 1]",
                    ps_body,
                ),
            ),
        ])
    }

    #[test]
    fn ps_idiv_mod_and_bitshift_overflow_do_not_panic_in_page_scene() {
        for ps_body in [
            b"{ pop -2147483648 -1 idiv 0 0 }".as_slice(),
            b"{ pop -2147483648 -1 mod 0 0 }".as_slice(),
            b"{ pop 1 -2147483648 bitshift 0 0 }".as_slice(),
        ] {
            let pdf_bytes = build_separation_ps_pdf(ps_body);
            let mut session =
                crate::session::PdfSession::open(Arc::new(pdf_bytes), None).expect("open");
            let _ = session.ensure_page_scene(0);
        }
    }

    #[test]
    fn ps_idiv_mod_and_bitshift_edge_cases_and_valid_evaluation() {
        let make_sep = |ps: &[u8]| {
            let code = parse_ps_program(ps).expect("parse ps");
            ColorSpaceKind::Separation(Arc::new(TintColorSpace {
                num_inputs: 1,
                alternate: ColorSpaceKind::DeviceRgb,
                tint_fn: Some(PdfFunction::PostScript {
                    domain: vec![(0.0, 1.0)],
                    range: vec![(0.0, 1.0); 3],
                    code,
                }),
            }))
        };

        // Overflowing idiv / mod (including float values saturating to i32::MIN) return None
        for ps in [
            b"{ pop -2147483648 -1 idiv 0 0 }".as_slice(),
            b"{ pop -1e20 -1 idiv 0 0 }".as_slice(),
            b"{ pop 1 0 idiv 0 0 }".as_slice(),
            b"{ pop -2147483648 -1 mod 0 0 }".as_slice(),
            b"{ pop -1e20 -1 mod 0 0 }".as_slice(),
            b"{ pop 1 0 mod 0 0 }".as_slice(),
        ] {
            let sep = make_sep(ps);
            assert_eq!(color_components_to_srgb(&[0.5], &sep), None);
        }

        // bitshift with i32::MIN evaluates cleanly without overflowing negation
        let bitshift_min = make_sep(b"{ pop 1 -2147483648 bitshift 0 0 }");
        assert_eq!(
            color_components_to_srgb(&[0.5], &bitshift_min),
            Some([0.0, 0.0, 0.0])
        );

        // Valid idiv, mod, and bitshift operations continue to evaluate accurately:
        // R = (7 idiv 2) / 10 = 0.3, G = (7 mod 4) / 10 = 0.3, B = (8 -1 bitshift) / 10 = 0.4
        let valid = make_sep(b"{ pop 7 2 idiv 10 div 7 4 mod 10 div 8 -1 bitshift 10 div }");
        let rgb = color_components_to_srgb(&[0.5], &valid).expect("valid ps tint");
        assert!((rgb[0] - 0.3).abs() < 1e-4, "r={}", rgb[0]);
        assert!((rgb[1] - 0.3).abs() < 1e-4, "g={}", rgb[1]);
        assert!((rgb[2] - 0.4).abs() < 1e-4, "b={}", rgb[2]);
    }
}
