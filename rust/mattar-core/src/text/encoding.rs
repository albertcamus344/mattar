pub(super) fn mac_expert_glyph_name(code: u8) -> Option<&'static str> {
    let name = MAC_EXPERT_GLYPH_NAMES.get(usize::from(code.checked_sub(0x20)?))?;
    (!name.is_empty()).then_some(*name)
}

// ISO 32000-1 Annex D.4, ordered by character code starting at 0x20.
#[rustfmt::skip]
const MAC_EXPERT_GLYPH_NAMES: [&str; 224] = [
    "space", "exclamsmall", "Hungarumlautsmall", "centoldstyle", "dollaroldstyle", "dollarsuperior",
    "ampersandsmall", "Acutesmall", "parenleftsuperior", "parenrightsuperior", "twodotenleader",
    "onedotenleader", "comma", "hyphen", "period", "fraction", "zerooldstyle", "oneoldstyle",
    "twooldstyle", "threeoldstyle", "fouroldstyle", "fiveoldstyle", "sixoldstyle", "sevenoldstyle",
    "eightoldstyle", "nineoldstyle", "colon", "semicolon", "", "threequartersemdash", "",
    "questionsmall", "", "", "", "", "Ethsmall", "", "", "onequarter", "onehalf", "threequarters",
    "oneeighth", "threeeighths", "fiveeighths", "seveneighths", "onethird", "twothirds", "", "", "",
    "", "", "", "ff", "fi", "fl", "ffi", "ffl", "parenleftinferior", "", "parenrightinferior",
    "Circumflexsmall", "hypheninferior", "Gravesmall", "Asmall", "Bsmall", "Csmall", "Dsmall",
    "Esmall", "Fsmall", "Gsmall", "Hsmall", "Ismall", "Jsmall", "Ksmall", "Lsmall", "Msmall",
    "Nsmall", "Osmall", "Psmall", "Qsmall", "Rsmall", "Ssmall", "Tsmall", "Usmall", "Vsmall",
    "Wsmall", "Xsmall", "Ysmall", "Zsmall", "colonmonetary", "onefitted", "rupiah", "Tildesmall",
    "", "", "asuperior", "centsuperior", "", "", "", "", "Aacutesmall", "Agravesmall",
    "Acircumflexsmall", "Adieresissmall", "Atildesmall", "Aringsmall", "Ccedillasmall",
    "Eacutesmall", "Egravesmall", "Ecircumflexsmall", "Edieresissmall", "Iacutesmall",
    "Igravesmall", "Icircumflexsmall", "Idieresissmall", "Ntildesmall", "Oacutesmall",
    "Ogravesmall", "Ocircumflexsmall", "Odieresissmall", "Otildesmall", "Uacutesmall",
    "Ugravesmall", "Ucircumflexsmall", "Udieresissmall", "", "eightsuperior", "fourinferior",
    "threeinferior", "sixinferior", "eightinferior", "seveninferior", "Scaronsmall", "",
    "centinferior", "twoinferior", "", "Dieresissmall", "", "Caronsmall", "Scaronsmall",
    "fiveinferior", "", "commainferior", "periodinferior", "Yacutesmall", "", "dollarinferior", "",
    "", "Thornsmall", "", "nineinferior", "zeroinferior", "Zcaronsmall", "AEsmall", "Oslashsmall",
    "questiondownsmall", "oneinferior", "asuperior", "", "", "", "", "", "", "Cedillasmall", "", "",
    "", "", "", "OEsmall", "figuredash", "hyphensuperior", "", "", "", "", "exclamdownsmall", "",
    "Ydieresissmall", "", "onesuperior", "twosuperior", "threesuperior", "foursuperior",
    "fivesuperior", "sixsuperior", "sevensuperior", "ninesuperior", "zerosuperior", "", "esuperior",
    "rsuperior", "", "", "", "isuperior", "ssuperior", "dsuperior", "", "", "", "", "", "lsuperior",
    "Ogoneksmall", "Brevesmall", "Macronsmall", "bsuperior", "nsuperior", "msuperior",
    "commasuperior", "periodsuperior", "Dotaccentsmall", "Ringsmall", "", "", "", "",
];
