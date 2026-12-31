package com.mattar.app.data

import android.content.Context
import android.graphics.BitmapFactory
import com.mattar.app.pdf.PdfBoxMemory
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import java.io.ByteArrayInputStream
import java.io.File

internal object WelcomePdfGenerator {
    const val FILE_NAME = "Welcome.pdf"
    const val PAGE_COUNT = 3

    private const val PAGE_W = 595.28f
    private const val PAGE_H = 841.89f
    private const val MARGIN = 56f
    private const val CONTENT_W = PAGE_W - MARGIN * 2f
    private const val PROSE_W = 438f
    private const val KAPPA = 0.55228475f

    private const val SAMPLE_SCAN_RAW_ASSET = "sample/sample_scan_raw.jpg"
    private const val SAMPLE_SCAN_CLEAN_ASSET = "sample/sample_scan_clean.jpg"

    // Plain document inks (no UI framework palette).
    private val WHITE = Rgb(1f, 1f, 1f)
    private val INK = Rgb(0.133f, 0.133f, 0.133f) // #222222
    private val GRAY = Rgb(0.349f, 0.349f, 0.349f) // #595959
    private val BORDER = Rgb(0.60f, 0.60f, 0.60f) // #999999
    private val IMAGE_BORDER = Rgb(0.80f, 0.80f, 0.80f) // #CCCCCC
    private val LINK_BLUE = Rgb(0.067f, 0.333f, 0.800f) // #1155CC
    private val HIGHLIGHT_YELLOW = Rgb(1f, 0.922f, 0.400f) // #FFEB66
    private val NOTE_AMBER = Rgb(0.945f, 0.769f, 0.059f) // #F1C40F
    private val MARK_RED = Rgb(0.839f, 0.231f, 0.141f) // App icon vermilion only
    private val MARK_FOLD = Rgb(0.957f, 0.776f, 0.714f)
    private val MARK_PAPER = Rgb(1f, 0.984f, 0.969f)

    private data class Rgb(val r: Float, val g: Float, val b: Float)

    private data class FontSet(
        val regular: PDFont,
        val bold: PDFont,
    )

    fun write(context: Context, outFile: File, scratchDir: File): Int {
        PdfBoxMemory.createDocument(tempDir = scratchDir).use { doc ->
            val info = doc.documentInformation
            info.title = "Welcome"
            info.author = "Mattar"

            val fonts = loadFonts(context, doc)
            val rawScan = loadAssetJpeg(context, doc, SAMPLE_SCAN_RAW_ASSET)
            val cleanScan = loadAssetJpeg(context, doc, SAMPLE_SCAN_CLEAN_ASSET)

            val page1 = PDPage(PDRectangle.A4).also(doc::addPage)
            val page2 = PDPage(PDRectangle.A4).also(doc::addPage)
            val page3 = PDPage(PDRectangle.A4).also(doc::addPage)

            val acroForm = createAcroForm(doc)

            drawPage1(doc, page1, page2, page3, fonts)
            drawPage2(doc, page2, fonts, rawScan, cleanScan)
            drawPage3(doc, page3, fonts, acroForm)

            // Real PDF document outline (bookmarks / table of contents)
            val outline = PDDocumentOutline()
            outline.addLast(outlineItem("Welcome to Mattar", page1))
            outline.addLast(outlineItem("Scanning a paper letter", page2))
            outline.addLast(outlineItem("Sample form and other tools", page3))
            doc.documentCatalog.documentOutline = outline

            doc.save(outFile)
        }
        return PAGE_COUNT
    }

    private fun outlineItem(title: String, page: PDPage): PDOutlineItem =
        PDOutlineItem().apply {
            this.title = title
            destination = PDPageFitDestination().apply { this.page = page }
        }

    private fun loadFonts(context: Context, doc: PDDocument): FontSet {
        val loaded = runCatching {
            // Embed full Liberation Sans tables (embedSubset = false) so editing can type any character.
            val regular = context.assets.open("fonts/LiberationSans-Regular.ttf").use { PDType0Font.load(doc, it, false) }
            val bold = context.assets.open("fonts/LiberationSans-Bold.ttf").use { PDType0Font.load(doc, it, false) }
            FontSet(regular = regular, bold = bold)
        }.getOrNull()
        return loaded ?: FontSet(
            regular = PDType1Font.HELVETICA,
            bold = PDType1Font.HELVETICA_BOLD,
        )
    }

    private fun loadAssetJpeg(context: Context, doc: PDDocument, assetPath: String): Pair<PDImageXObject, Float>? =
        runCatching {
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val aspect = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                bounds.outWidth.toFloat() / bounds.outHeight.toFloat()
            } else {
                0.707f
            }
            JPEGFactory.createFromStream(doc, ByteArrayInputStream(bytes)) to aspect
        }.getOrNull()

    private fun createAcroForm(doc: PDDocument): PDAcroForm {
        val form = PDAcroForm(doc)
        val resources = PDResources()
        resources.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
        resources.put(COSName.getPDFName("ZaDb"), PDType1Font.ZAPF_DINGBATS)
        form.defaultResources = resources
        form.defaultAppearance = "/Helv 10 Tf 0.133 0.133 0.133 rg"
        form.needAppearances = false
        doc.documentCatalog.acroForm = form
        return form
    }

    // ---------------------------------------------------------------------------------------------
    // Page 1: Opening note with editable text, a real highlight + sticky note, and internal links
    // ---------------------------------------------------------------------------------------------

    private fun drawPage1(
        doc: PDDocument,
        page: PDPage,
        page2: PDPage,
        page3: PDPage,
        fonts: FontSet,
    ) {
        val h = PAGE_H
        var highlightRect: PDRectangle? = null
        var noteY = 0f

        PDPageContentStream(doc, page).use { cs ->
            fillRect(cs, 0f, 0f, PAGE_W, h, WHITE)

            drawMattarMark(cs, MARGIN, h - 76f, 22f)
            drawText(cs, fonts.bold, 22f, "Welcome to Mattar", MARGIN + 32f, h - 72.5f, INK)

            // Editable multi-line intro paragraph (single block used by RustPdfBridgeTest)
            var y = h - 126f
            setFill(cs, INK)
            cs.beginText()
            cs.setFont(fonts.regular, 11f)
            cs.setLeading(16.8f)
            cs.newLineAtOffset(MARGIN, y)
            cs.showText("Open a PDF from your device, scan paper pages, or create a new document.")
            cs.newLine()
            cs.showText("Use the bottom-right split button for Edit, Annotate, or Sign; tap the title or menu for Pages.")
            cs.endText()

            y -= 56f
            y = drawParagraph(
                cs,
                fonts.regular,
                10.5f,
                16f,
                "Try editing the paragraph above first. Open Edit mode, keep Select active to tap those two lines and change wording, font style, size, color, or alignment with undo, or choose Add text to place a new text box.",
                MARGIN,
                y,
                PROSE_W,
                INK,
            )

            // Paragraph containing a real PDF highlight annotation and a margin sticky note
            y -= 18f
            val hlPrefix = "This sentence already has a "
            val hlPhrase = "PDF highlight annotation"
            val hlLine1 = "$hlPrefix$hlPhrase attached to it, with a note in the margin."
            val hlLine2 = "Tap the highlight to change or remove it, or open the note icon to read the comment."

            val hlX = MARGIN + textWidth(fonts.regular, 10.5f, hlPrefix)
            val hlW = textWidth(fonts.regular, 10.5f, hlPhrase)
            highlightRect = PDRectangle(hlX - 1.5f, y - 3f, hlW + 3f, 13f)
            noteY = y + 3f

            drawText(cs, fonts.regular, 10.5f, hlLine1, MARGIN, y, INK)
            drawText(cs, fonts.regular, 10.5f, hlLine2, MARGIN, y - 16f, INK)
            y -= 54f

            y = drawParagraph(
                cs,
                fonts.regular,
                10.5f,
                16f,
                "The same viewer supports continuous scrolling or single-page mode, Day, Sepia, and Night page themes, bookmarks, outline entries, and full-text search across your library.",
                MARGIN,
                y,
                PROSE_W,
                GRAY,
            )

            y -= 28f
            drawText(cs, fonts.bold, 11f, "In this file", MARGIN, y, INK)
            y -= 20f

            val link1Text = "Page 2: Scanning a paper letter"
            drawText(cs, fonts.regular, 10.5f, link1Text, MARGIN, y, LINK_BLUE)
            val link1W = textWidth(fonts.regular, 10.5f, link1Text)
            drawLine(cs, MARGIN, y - 1.8f, MARGIN + link1W, y - 1.8f, LINK_BLUE, 0.55f)
            addInternalLink(page, page2, PDRectangle(MARGIN, y - 3f, link1W, 13f))
            y -= 20f

            val link2Text = "Page 3: Sample form and other tools"
            drawText(cs, fonts.regular, 10.5f, link2Text, MARGIN, y, LINK_BLUE)
            val link2W = textWidth(fonts.regular, 10.5f, link2Text)
            drawLine(cs, MARGIN, y - 1.8f, MARGIN + link2W, y - 1.8f, LINK_BLUE, 0.55f)
            addInternalLink(page, page3, PDRectangle(MARGIN, y - 3f, link2W, 13f))
            y -= 22f

            drawParagraph(
                cs,
                fonts.regular,
                9.8f,
                14.8f,
                "You can also open the outline panel in the viewer menu to jump directly to any section, or delete this document from your library when you no longer need it.",
                MARGIN,
                y,
                PROSE_W,
                GRAY,
            )

            drawPageNumber(cs, fonts, "1")
        }

        highlightRect?.let { rect ->
            addHighlightAnnotation(doc, page, rect)
        }
        addStickyNote(
            doc = doc,
            page = page,
            centerX = MARGIN + PROSE_W + 24f,
            centerY = noteY,
            contents = "Highlights and comments are stored as standard PDF annotations, so other PDF readers can open them too.",
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Page 2: Real Wikimedia Commons CC0 letter before and after Mattar scanner cleanup
    // ---------------------------------------------------------------------------------------------

    private fun drawPage2(
        doc: PDDocument,
        page: PDPage,
        fonts: FontSet,
        rawScan: Pair<PDImageXObject, Float>?,
        cleanScan: Pair<PDImageXObject, Float>?,
    ) {
        val h = PAGE_H

        PDPageContentStream(doc, page).use { cs ->
            fillRect(cs, 0f, 0f, PAGE_W, h, WHITE)

            drawText(cs, fonts.bold, 18f, "Scanning a paper letter", MARGIN, h - 72f, INK)

            var y = h - 104f
            y = drawParagraph(
                cs,
                fonts.regular,
                10.5f,
                15.8f,
                "Open Scan from the Home screen or the Create tab to photograph paper documents or import images from your gallery. Page detection, perspective flattening, shadow cleanup, and finger removal all run on your device.",
                MARGIN,
                y,
                CONTENT_W,
                INK,
            )

            val aspect = rawScan?.second ?: cleanScan?.second ?: 0.712f
            val photoH = 318f
            val photoW = (photoH * aspect).coerceAtMost(228f)
            val gap = CONTENT_W - photoW * 2f
            val leftX = MARGIN
            val rightX = MARGIN + photoW + gap
            val photoY = y - 24f - photoH

            if (rawScan != null) {
                cs.drawImage(rawScan.first, leftX, photoY, photoW, photoH)
            }
            strokeRect(cs, leftX, photoY, photoW, photoH, IMAGE_BORDER, 0.6f)

            if (cleanScan != null) {
                cs.drawImage(cleanScan.first, rightX, photoY, photoW, photoH)
            }
            strokeRect(cs, rightX, photoY, photoW, photoH, IMAGE_BORDER, 0.6f)

            // Captions aligned directly beneath their own respective images
            val capY = photoY - 16f
            drawText(cs, fonts.bold, 8.8f, "Original photo", leftX, capY, INK)
            drawText(cs, fonts.regular, 8.3f, "1995 municipal letter, uneven room lighting.", leftX, capY - 12f, GRAY)

            drawText(cs, fonts.bold, 8.8f, "Processed in Mattar", rightX, capY, INK)
            drawText(cs, fonts.regular, 8.3f, "Clean and Enhanced Color filter.", rightX, capY - 12f, GRAY)

            drawText(
                cs,
                fonts.regular,
                7.6f,
                "Source: Wikimedia Commons, CC0 1.0 public domain (Prefeitura Municipal de Tibagi, Brazil).",
                leftX,
                capY - 30f,
                GRAY,
            )

            drawParagraph(
                cs,
                fonts.regular,
                10.2f,
                15.6f,
                "The scanner waits for page edges to settle before snapping. In review you can drag corners, rotate by 90 degrees, flatten curved pages, remove fingers near the edge, or switch between Original, Enhanced Color, B&W Document, Grayscale, Whiteboard, and Warm Paper.",
                MARGIN,
                capY - 62f,
                CONTENT_W,
                INK,
            )

            drawPageNumber(cs, fonts, "2")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Page 3: Real interactive AcroForm fields + plain tool reference & clickable source link
    // ---------------------------------------------------------------------------------------------

    private fun drawPage3(
        doc: PDDocument,
        page: PDPage,
        fonts: FontSet,
        acroForm: PDAcroForm,
    ) {
        val h = PAGE_H

        PDPageContentStream(doc, page).use { cs ->
            fillRect(cs, 0f, 0f, PAGE_W, h, WHITE)

            drawText(cs, fonts.bold, 18f, "Try filling a form", MARGIN, h - 72f, INK)

            var y = h - 102f
            y = drawParagraph(
                cs,
                fonts.regular,
                10.5f,
                15.6f,
                "The fields below are interactive PDF form controls. Tap them in Read or Sign mode to type, toggle a checkbox, or place a signature above the line.",
                MARGIN,
                y,
                PROSE_W,
                INK,
            )

            // Row 1: Full name & Date (real PDTextFields)
            val row1LabelY = y - 14f
            val fieldH = 22f
            val nameW = 240f
            val dateX = MARGIN + nameW + 24f
            val dateW = 140f
            val fieldY1 = row1LabelY - 6f - fieldH
            drawText(cs, fonts.regular, 8.8f, "Full name", MARGIN, row1LabelY, GRAY)
            drawText(cs, fonts.regular, 8.8f, "Date", dateX, row1LabelY, GRAY)
            addTextField(doc, page, acroForm, "full_name", "Full name", PDRectangle(MARGIN, fieldY1, nameW, fieldH), multiline = false)
            addTextField(doc, page, acroForm, "date", "Date", PDRectangle(dateX, fieldY1, dateW, fieldH), multiline = false)

            // Row 2: Notes multiline PDTextField
            val notesLabelY = fieldY1 - 18f
            val notesH = 44f
            val notesY = notesLabelY - 6f - notesH
            drawText(cs, fonts.regular, 8.8f, "Notes", MARGIN, notesLabelY, GRAY)
            addTextField(doc, page, acroForm, "notes", "Notes", PDRectangle(MARGIN, notesY, nameW + 24f + dateW, notesH), multiline = true)

            // Row 3: Real PDCheckBox controls
            val cb1Y = notesY - 28f
            addCheckBox(doc, page, acroForm, "tried_edit", "Tried editing text on page 1", PDRectangle(MARGIN, cb1Y, 13f, 13f))
            drawText(cs, fonts.regular, 9.8f, "Tried editing text on page 1", MARGIN + 21f, cb1Y + 3f, INK)

            val cb2X = MARGIN + 210f
            addCheckBox(doc, page, acroForm, "tried_sign", "Tried signing or annotating", PDRectangle(cb2X, cb1Y, 13f, 13f))
            drawText(cs, fonts.regular, 9.8f, "Tried signing or annotating", cb2X + 21f, cb1Y + 3f, INK)

            // Plain signature line for placing a drawn/typed mark in Sign mode
            val sigLineY = cb1Y - 46f
            drawLine(cs, MARGIN, sigLineY, MARGIN + 250f, sigLineY, BORDER, 0.7f)
            drawText(cs, fonts.regular, 8.2f, "Signature (use Sign mode to place a signature above this line)", MARGIN, sigLineY - 13f, GRAY)

            // Plain prose reference (no forced 3x3 grid, no merged "&" slogan headings)
            var ty = sigLineY - 58f
            drawText(cs, fonts.bold, 13f, "Other tools", MARGIN, ty, INK)
            ty -= 24f

            val toolNotes = listOf(
                "Organize" to " reorders, rotates, duplicates, inserts, extracts, and deletes pages.",
                "Crop, Merge, Split, and Compress" to " are in the Tools tab. Compress includes 300, 150, and 96 DPI presets with optional metadata removal.",
                "Convert" to " exports to .docx, .csv, .txt, .png, .jpg, or a flattened PDF. Images combines up to 20 photos into a PDF. Scan text runs offline Latin OCR with ML Kit.",
                "Protect" to " adds password encryption. Redact rewrites the PDF on save to strip removed content. Watermark adds text watermarks or Bates numbering. Digital certificate applies a PKCS#12 or local self-signed certificate.",
            )
            toolNotes.forEach { (lead, rest) ->
                ty = drawLabeledParagraph(cs, fonts, 9.9f, 15f, lead, rest, MARGIN, ty, PROSE_W)
                ty -= 12f
            }

            ty -= 14f
            drawText(cs, fonts.bold, 13f, "Files and source", MARGIN, ty, INK)
            ty -= 22f
            ty = drawParagraph(
                cs,
                fonts.regular,
                9.9f,
                15f,
                "Blank and template documents open straight in the editor and ask where to save the first time you tap Save. Later saves update that same file. The app requests only camera and notification permissions and strips internet permissions completely.",
                MARGIN,
                ty,
                PROSE_W,
                INK,
            )

            ty -= 14f
            val repoPrefix = "Source code and signed releases (Apache License 2.0): "
            val repoLabel = "github.com/albertcamus344/mattar"
            drawText(cs, fonts.regular, 9.8f, repoPrefix, MARGIN, ty, GRAY)
            val repoX = MARGIN + textWidth(fonts.regular, 9.8f, repoPrefix)
            drawText(cs, fonts.regular, 9.8f, repoLabel, repoX, ty, LINK_BLUE)
            val repoW = textWidth(fonts.regular, 9.8f, repoLabel)
            drawLine(cs, repoX, ty - 1.5f, repoX + repoW, ty - 1.5f, LINK_BLUE, 0.5f)
            addUriLink(page, "https://github.com/albertcamus344/mattar", PDRectangle(repoX, ty - 3f, repoW, 13f))

            drawText(cs, fonts.regular, 9.6f, "You can report bugs from Settings under Report a bug.", MARGIN, ty - 17f, GRAY)

            drawPageNumber(cs, fonts, "3")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // PDF interactive elements (annotations, links, AcroForm controls)
    // ---------------------------------------------------------------------------------------------

    private fun addHighlightAnnotation(doc: PDDocument, page: PDPage, rect: PDRectangle) {
        val annot = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
        annot.rectangle = rect
        annot.quadPoints = floatArrayOf(
            rect.lowerLeftX,
            rect.upperRightY,
            rect.upperRightX,
            rect.upperRightY,
            rect.lowerLeftX,
            rect.lowerLeftY,
            rect.upperRightX,
            rect.lowerLeftY,
        )
        annot.color = PDColor(floatArrayOf(HIGHLIGHT_YELLOW.r, HIGHLIGHT_YELLOW.g, HIGHLIGHT_YELLOW.b), PDDeviceRGB.INSTANCE)
        annot.constantOpacity = 0.55f
        annot.isPrinted = true

        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, rect.width, rect.height)
        PDPageContentStream(doc, appStream).use { cs ->
            val gs = PDExtendedGraphicsState().apply {
                nonStrokingAlphaConstant = 0.55f
                blendMode = com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode.MULTIPLY
            }
            cs.setGraphicsStateParameters(gs)
            cs.setNonStrokingColor(HIGHLIGHT_YELLOW.r, HIGHLIGHT_YELLOW.g, HIGHLIGHT_YELLOW.b)
            cs.addRect(0f, 0f, rect.width, rect.height)
            cs.fill()
        }
        annot.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appStream) }
        page.annotations.add(annot)
    }

    private fun addStickyNote(
        doc: PDDocument,
        page: PDPage,
        centerX: Float,
        centerY: Float,
        contents: String,
    ) {
        val size = 18f
        val rect = PDRectangle(centerX - size / 2f, centerY - size / 2f, size, size)
        val annot = PDAnnotationText().apply {
            rectangle = rect
            this.contents = contents
            name = PDAnnotationText.NAME_COMMENT
            color = PDColor(floatArrayOf(NOTE_AMBER.r, NOTE_AMBER.g, NOTE_AMBER.b), PDDeviceRGB.INSTANCE)
            isPrinted = true
        }
        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, size, size)
        PDPageContentStream(doc, appStream).use { cs ->
            cs.setNonStrokingColor(NOTE_AMBER.r, NOTE_AMBER.g, NOTE_AMBER.b)
            cs.setStrokingColor(0.55f, 0.42f, 0.02f)
            cs.setLineWidth(0.9f)
            cs.addRect(1.5f, 2.5f, size - 3f, size - 4f)
            cs.fillAndStroke()
            cs.setStrokingColor(0.42f, 0.32f, 0.02f)
            cs.setLineWidth(0.8f)
            cs.moveTo(4.5f, size - 6f)
            cs.lineTo(size - 4.5f, size - 6f)
            cs.moveTo(4.5f, size - 9.5f)
            cs.lineTo(size - 4.5f, size - 9.5f)
            cs.moveTo(4.5f, size - 13f)
            cs.lineTo(size - 7.5f, size - 13f)
            cs.stroke()
        }
        annot.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appStream) }
        page.annotations.add(annot)
    }

    private fun addInternalLink(sourcePage: PDPage, targetPage: PDPage, rect: PDRectangle) {
        val link = PDAnnotationLink().apply {
            rectangle = rect
            borderStyle = PDBorderStyleDictionary().apply { width = 0f }
            action = PDActionGoTo().apply {
                destination = PDPageFitDestination().apply { page = targetPage }
            }
        }
        sourcePage.annotations.add(link)
    }

    private fun addUriLink(page: PDPage, url: String, rect: PDRectangle) {
        val link = PDAnnotationLink().apply {
            rectangle = rect
            borderStyle = PDBorderStyleDictionary().apply { width = 0f }
            action = PDActionURI().apply { uri = url }
        }
        page.annotations.add(link)
    }

    private fun addTextField(
        doc: PDDocument,
        page: PDPage,
        acroForm: PDAcroForm,
        name: String,
        alternateName: String,
        rect: PDRectangle,
        multiline: Boolean,
    ) {
        val field = PDTextField(acroForm).apply {
            partialName = name
            this.alternateFieldName = alternateName
            isMultiline = multiline
            defaultAppearance = "/Helv 10 Tf 0.133 0.133 0.133 rg"
        }
        val widget = field.widgets.first()
        widget.rectangle = rect
        widget.page = page
        widget.isPrinted = true
        widget.cosObject.setItem(
            COSName.MK,
            COSDictionary().apply {
                setItem(COSName.BG, rgbArray(1f, 1f, 1f))
                setItem(COSName.BC, rgbArray(BORDER.r, BORDER.g, BORDER.b))
            },
        )
        widget.borderStyle = PDBorderStyleDictionary().apply {
            width = 0.9f
            style = PDBorderStyleDictionary.STYLE_SOLID
        }
        val appStream = PDAppearanceStream(doc)
        appStream.resources = PDResources()
        appStream.bBox = PDRectangle(0f, 0f, rect.width, rect.height)
        PDPageContentStream(doc, appStream).use { cs ->
            cs.setNonStrokingColor(1f, 1f, 1f)
            cs.setStrokingColor(BORDER.r, BORDER.g, BORDER.b)
            cs.setLineWidth(0.9f)
            cs.addRect(0.45f, 0.45f, rect.width - 0.9f, rect.height - 0.9f)
            cs.fillAndStroke()
        }
        widget.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appStream) }
        page.annotations.add(widget)
        acroForm.fields.add(field)
    }

    private fun addCheckBox(
        doc: PDDocument,
        page: PDPage,
        acroForm: PDAcroForm,
        name: String,
        alternateName: String,
        rect: PDRectangle,
    ) {
        val field = PDCheckBox(acroForm).apply {
            partialName = name
            this.alternateFieldName = alternateName
            unCheck()
        }
        val widget = field.widgets.first()
        widget.rectangle = rect
        widget.page = page
        widget.isPrinted = true
        widget.borderStyle = PDBorderStyleDictionary().apply {
            width = 0.9f
            style = PDBorderStyleDictionary.STYLE_SOLID
        }

        val offStream = PDAppearanceStream(doc).apply {
            resources = PDResources()
            bBox = PDRectangle(0f, 0f, rect.width, rect.height)
        }
        PDPageContentStream(doc, offStream).use { cs ->
            cs.setNonStrokingColor(1f, 1f, 1f)
            cs.setStrokingColor(BORDER.r, BORDER.g, BORDER.b)
            cs.setLineWidth(0.9f)
            cs.addRect(0.45f, 0.45f, rect.width - 0.9f, rect.height - 0.9f)
            cs.fillAndStroke()
        }

        val onStream = PDAppearanceStream(doc).apply {
            resources = PDResources()
            bBox = PDRectangle(0f, 0f, rect.width, rect.height)
        }
        PDPageContentStream(doc, onStream).use { cs ->
            cs.setNonStrokingColor(1f, 1f, 1f)
            cs.setStrokingColor(INK.r, INK.g, INK.b)
            cs.setLineWidth(0.8f)
            cs.addRect(0.4f, 0.4f, rect.width - 0.8f, rect.height - 0.8f)
            cs.fillAndStroke()
            cs.setStrokingColor(INK.r, INK.g, INK.b)
            cs.setLineWidth(1.5f)
            cs.setLineCapStyle(1)
            cs.setLineJoinStyle(1)
            cs.moveTo(rect.width * 0.22f, rect.height * 0.50f)
            cs.lineTo(rect.width * 0.42f, rect.height * 0.28f)
            cs.lineTo(rect.width * 0.78f, rect.height * 0.72f)
            cs.stroke()
        }

        val states = COSDictionary().apply {
            setItem(COSName.OFF, offStream)
            setItem(COSName.YES, onStream)
        }
        val ap = PDAppearanceDictionary()
        ap.cosObject.setItem(COSName.N, states)
        widget.appearance = ap
        widget.cosObject.setItem(COSName.AS, COSName.OFF)
        field.cosObject.setItem(COSName.V, COSName.OFF)
        page.annotations.add(widget)
        acroForm.fields.add(field)
    }

    private fun rgbArray(r: Float, g: Float, b: Float): COSArray = COSArray().apply {
        add(com.tom_roush.pdfbox.cos.COSFloat(r))
        add(com.tom_roush.pdfbox.cos.COSFloat(g))
        add(com.tom_roush.pdfbox.cos.COSFloat(b))
    }

    // ---------------------------------------------------------------------------------------------
    // Drawing primitives
    // ---------------------------------------------------------------------------------------------

    private fun drawPageNumber(cs: PDPageContentStream, fonts: FontSet, label: String) {
        drawRightText(cs, fonts.regular, 8.5f, label, PAGE_W - MARGIN, 36f, GRAY)
    }

    private fun drawParagraph(
        cs: PDPageContentStream,
        font: PDFont,
        fontSize: Float,
        leading: Float,
        text: String,
        x: Float,
        startY: Float,
        maxWidth: Float,
        color: Rgb,
    ): Float {
        val lines = wrapText(font, fontSize, text, maxWidth)
        if (lines.isEmpty()) return startY
        setFill(cs, color)
        cs.beginText()
        cs.setFont(font, fontSize)
        cs.setLeading(leading)
        cs.newLineAtOffset(x, startY)
        lines.forEachIndexed { idx, line ->
            cs.showText(line)
            if (idx < lines.lastIndex) cs.newLine()
        }
        cs.endText()
        return startY - lines.size * leading
    }

    private fun drawLabeledParagraph(
        cs: PDPageContentStream,
        fonts: FontSet,
        fontSize: Float,
        leading: Float,
        boldLead: String,
        rest: String,
        x: Float,
        startY: Float,
        maxWidth: Float,
    ): Float {
        val combined = "$boldLead$rest"
        val words = combined.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val lines = mutableListOf<String>()
        var current = words.firstOrNull() ?: return startY
        for (word in words.drop(1)) {
            val candidate = "$current $word"
            val approxBold = boldLead.length.coerceAtMost(candidate.length)
            val width = if (lines.isEmpty() && approxBold > 0) {
                val leadPart = candidate.substring(0, approxBold)
                val tailPart = candidate.substring(approxBold)
                textWidth(fonts.bold, fontSize, leadPart) + textWidth(fonts.regular, fontSize, tailPart)
            } else {
                textWidth(fonts.regular, fontSize, candidate)
            }
            if (width <= maxWidth) {
                current = candidate
            } else {
                lines.add(current)
                current = word
            }
        }
        lines.add(current)

        var y = startY
        lines.forEachIndexed { idx, line ->
            if (idx == 0 && line.startsWith(boldLead)) {
                drawText(cs, fonts.bold, fontSize, boldLead, x, y, INK)
                val tail = line.removePrefix(boldLead)
                if (tail.isNotEmpty()) {
                    drawText(cs, fonts.regular, fontSize, tail, x + textWidth(fonts.bold, fontSize, boldLead), y, INK)
                }
            } else {
                drawText(cs, fonts.regular, fontSize, line, x, y, INK)
            }
            y -= leading
        }
        return y
    }

    private fun drawMattarMark(cs: PDPageContentStream, x: Float, y: Float, size: Float) {
        fillRoundedRect(cs, x, y, size, size, size * 0.22f, MARK_RED)
        val s = size / 108f
        val zoom = 1.45f

        fun px(vx: Float): Float = x + size / 2f + (vx - 54f) * s * zoom

        fun py(vy: Float): Float = y + size / 2f + (54f - vy) * s * zoom

        setFill(cs, MARK_PAPER)
        cs.moveTo(px(40.2f), py(32f))
        cs.lineTo(px(61f), py(32f))
        cs.lineTo(px(72f), py(43f))
        cs.lineTo(px(72f), py(71.8f))
        cs.curveTo(px(72f), py(74.12f), px(70.12f), py(76f), px(67.8f), py(76f))
        cs.lineTo(px(40.2f), py(76f))
        cs.curveTo(px(37.88f), py(76f), px(36f), py(74.12f), px(36f), py(71.8f))
        cs.lineTo(px(36f), py(36.2f))
        cs.curveTo(px(36f), py(33.88f), px(37.88f), py(32f), px(40.2f), py(32f))
        cs.closePath()
        cs.fill()

        setFill(cs, MARK_FOLD)
        cs.moveTo(px(61f), py(32f))
        cs.lineTo(px(61f), py(43f))
        cs.lineTo(px(72f), py(43f))
        cs.closePath()
        cs.fill()

        val rx = px(41.5f)
        val ry = py(63.2f)
        val rw = px(66.5f) - rx
        val rh = py(47f) - ry
        fillRoundedRect(cs, rx, ry, rw, rh, rw * 0.14f, MARK_RED)

        setStroke(cs, WHITE, size * 0.048f)
        cs.setLineCapStyle(1)
        cs.setLineJoinStyle(1)
        cs.moveTo(px(45.8f), py(59.2f))
        cs.lineTo(px(47.8f), py(52.2f))
        cs.curveTo(px(48.2f), py(50.8f), px(49.6f), py(50.6f), px(50.4f), py(51.9f))
        cs.lineTo(px(52.3f), py(55.3f))
        cs.curveTo(px(52.9f), py(56.5f), px(53.5f), py(56.8f), px(54f), py(56.8f))
        cs.curveTo(px(54.5f), py(56.8f), px(55.1f), py(56.5f), px(55.7f), py(55.3f))
        cs.lineTo(px(57.6f), py(51.9f))
        cs.curveTo(px(58.4f), py(50.6f), px(59.8f), py(50.8f), px(60.2f), py(52.2f))
        cs.lineTo(px(62.2f), py(59.2f))
        cs.stroke()
    }

    private fun wrapText(font: PDFont, fontSize: Float, text: String, maxWidth: Float): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        var current = words.first()
        for (word in words.drop(1)) {
            val candidate = "$current $word"
            if (textWidth(font, fontSize, candidate) <= maxWidth) {
                current = candidate
            } else {
                lines.add(current)
                current = word
            }
        }
        lines.add(current)
        return lines
    }

    private fun textWidth(font: PDFont, fontSize: Float, text: String): Float =
        runCatching { font.getStringWidth(text) / 1000f * fontSize }.getOrDefault(text.length * fontSize * 0.5f)

    private fun drawText(cs: PDPageContentStream, font: PDFont, size: Float, text: String, x: Float, y: Float, color: Rgb) {
        setFill(cs, color)
        cs.beginText()
        cs.setFont(font, size)
        cs.newLineAtOffset(x, y)
        cs.showText(text)
        cs.endText()
    }

    private fun drawRightText(cs: PDPageContentStream, font: PDFont, size: Float, text: String, rightX: Float, y: Float, color: Rgb) {
        drawText(cs, font, size, text, rightX - textWidth(font, size, text), y, color)
    }

    private fun setFill(cs: PDPageContentStream, color: Rgb) {
        cs.setNonStrokingColor(color.r, color.g, color.b)
    }

    private fun setStroke(cs: PDPageContentStream, color: Rgb, width: Float) {
        cs.setStrokingColor(color.r, color.g, color.b)
        cs.setLineWidth(width)
    }

    private fun fillRect(cs: PDPageContentStream, x: Float, y: Float, w: Float, h: Float, color: Rgb) {
        setFill(cs, color)
        cs.addRect(x, y, w, h)
        cs.fill()
    }

    private fun strokeRect(cs: PDPageContentStream, x: Float, y: Float, w: Float, h: Float, color: Rgb, width: Float) {
        setStroke(cs, color, width)
        cs.addRect(x, y, w, h)
        cs.stroke()
    }

    private fun drawLine(cs: PDPageContentStream, x1: Float, y1: Float, x2: Float, y2: Float, color: Rgb, width: Float) {
        setStroke(cs, color, width)
        cs.moveTo(x1, y1)
        cs.lineTo(x2, y2)
        cs.stroke()
    }

    private fun fillRoundedRect(cs: PDPageContentStream, x: Float, y: Float, w: Float, h: Float, radius: Float, color: Rgb) {
        val r = radius.coerceAtMost(minOf(w, h) / 2f).coerceAtLeast(0f)
        val c = r * KAPPA
        setFill(cs, color)
        cs.moveTo(x + r, y)
        cs.lineTo(x + w - r, y)
        cs.curveTo(x + w - r + c, y, x + w, y + r - c, x + w, y + r)
        cs.lineTo(x + w, y + h - r)
        cs.curveTo(x + w, y + h - r + c, x + w - r + c, y + h, x + w - r, y + h)
        cs.lineTo(x + r, y + h)
        cs.curveTo(x + r - c, y + h, x, y + h - r + c, x, y + h - r)
        cs.lineTo(x, y + r)
        cs.curveTo(x, y + r - c, x + r - c, y, x + r, y)
        cs.closePath()
        cs.fill()
    }
}
