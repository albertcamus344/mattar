# User Guide

## Navigation

Mattar has four main tabs (bottom navigation bar on phones, navigation rail on tablets and wide screens):

- **Home:** Recent documents, sort options (`Name`, `Date modified`, `Size`, `Pages`), list/grid toggle, search, and quick actions.
- **Create:** Start a blank or template document (`Blank`, `Lined`, `Grid`, `Cornell`, `Dotted`, `Checklist`), scan paper pages, convert files, turn up to 20 images into a PDF, or merge PDFs.
- **Files:** Full document library with sorting, list/grid layout, favorites, custom folders, 30-day Trash (restore or permanently delete), duplicate, merge, compress, and import from device storage.
- **Tools:** Organized catalog of document utilities (tracks up to four recently used tools).

Opening a PDF or sharing images from another app (`VIEW`, `SEND`, or `SEND_MULTIPLE`) shows an import sheet to merge, import separately, or convert shared images into a PDF. Importing a file that already exists in the library lets you open the edited copy or import a fresh copy.

## Viewer modes

- **Read:** Switch between open documents with multi-document tabs, scroll continuously or page-by-page horizontally, enable Reflow mode or per-page view-only margin trim, switch page theme (`Day`, `Sepia`, `Night`), zoom/pan, fill interactive AcroForm fields, follow links, jump to page, search, view bookmarks/comments, print, share, or open document properties.
- **Edit:**
  - `Select`: Select, move, resize, rotate, replace, or delete images, and select, move, recolor, or delete vector shapes.
  - `Text`: Tap BMP Latin, Greek, or Cyrillic text to edit words, formatting, alignment, or box width; add new text blocks. Complex scripts and supplementary Unicode stay read-only.
  - `Redact`: Mark text or regions for removal. Saving after redaction rewrites the document to strip removed content.
- **Annotate:** `Select`, `Highlight`, `Underline`, `Strikeout`, `Pen`, `Highlighter`, `FreeText`, `Shape`, `Rectangle`, `Circle`, `Arrow`, `Line`, `Note`, and `Stamp`, with contextual styling (color, stroke/fill, opacity) on placed annotations.
- **Sign:** Place and move interactive `Signature`, `Initials`, `Date`, `Text`, `Check`, `Cross`, `Dot`, `Circle`, and `Line` form marks, or fill AcroForm fields.
- **Organize:** Opens the page organizer to reorder, rotate, duplicate, insert (blank, PDF pages, or images), extract, or delete pages.

## Document scanner

Available from **Create → Scan**. Auto-scan captures once a page quad stabilizes (`SEARCHING`, `ALIGNING`, `HOLD_STEADY`, `CAPTURING`). In review, adjust pages with:

- **Filters:** `Original`, `Enhanced Color`, `B&W Document`, `Grayscale`, `Whiteboard`, `Warm Paper`.
- **Crop:** Fine-tune detected page corners and rotation.
- **Clean:** Shadow/background cleanup.
- **Flatten:** Perspective/page-curl dewarping.
- **Fingers:** Finger-removal inpainting near page edges.

## Tools

- **Pages:** `Organize`, `Crop`, `Merge`, `Split`.
- **Optimize:** `Compress` (`Light`, `Balanced`, `Maximum`; DPI presets `300`/`150`/`96`; optional metadata removal).
- **Convert:** `Convert` (`docx`, `csv`, `txt`, `png`, `jpg`, permanent flattened PDF), `Images` (photos to PDF), `Scan text` (offline multi-script OCR for Latin, Chinese, Japanese, Korean, and Devanagari — text extraction or searchable PDF).
- **Security:** `Protect` (password encryption), `Unlock` (remove password protection), `Redact` (pattern/keyword or on-page redaction), `Watermark` (text or image watermarks with opacity, standard page numbering, and Bates numbering).
- **Sign:** `Sign` (PKCS#12 certificate or local self-signed certificate).

## Saving and settings

- **New editor-first documents** (blank/template pages) open immediately in the editor without prompting for a filename. Tapping **Save** opens the Android system save picker and links the chosen file for future saves.
- **Finished outputs** (scans, images-to-PDF, merge, split, extract, and copy tools) prompt for a destination file or folder when created.
- **Settings** (accessible from the top bar) includes:
  - *Appearance:* Theme (`System`, `Light`, `Dark`, `AMOLED`), Dynamic color (Android 12+), Accent color (Ocean, Emerald, Violet, Amber, Coral, Slate — disabled when Dynamic color is active), Reduce motion.
  - *Documents & editor:* Default page size (`A4`, `US Letter`), Library layout (Home and Files list/grid), Default opening mode (`Read`, `Edit`, `Annotate`, `Sign`), Auto-save edits (on by default), Saved signatures.
  - *About:* Version, Report a bug, Changelog dialog.
