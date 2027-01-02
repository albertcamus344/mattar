package com.mattar.app.pdf

import com.mattar.app.model.AcroFormFieldInfo
import com.mattar.app.model.DocumentMetadata
import com.mattar.app.model.PdfFreeTextAnnotation
import com.mattar.app.model.PdfImageBlock
import com.mattar.app.model.PdfInkAnnotation
import com.mattar.app.model.PdfLinkAnnotation
import com.mattar.app.model.PdfNoteAnnotation
import com.mattar.app.model.PdfOutlineItem
import com.mattar.app.model.PdfShapeAnnotation
import com.mattar.app.model.PdfStampAnnotation
import com.mattar.app.model.PdfTextMarkupAnnotation
import com.mattar.app.model.PdfTrackedFormMark
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.File

/**
 * Metadata and content domains that can be refreshed independently after a page-scoped edit.
 */
enum class EditorRefreshDomain {
    TEXT,
    IMAGES,
    INK,
    SHAPES,
    STAMPS,
    NOTES,
    MARKUPS,
    FREE_TEXT,
    FORMS,
    FORM_MARKS,
    VECTORS,
    ;

    companion object {
        val ALL: Set<EditorRefreshDomain> = entries.toSet()
        val ANNOTATION_DOMAINS: Set<EditorRefreshDomain> = setOf(INK, SHAPES, STAMPS, NOTES, MARKUPS, FREE_TEXT)
        val PDFBOX_DOMAINS: Set<EditorRefreshDomain> = setOf(IMAGES, INK, SHAPES, STAMPS, NOTES, MARKUPS, FREE_TEXT, FORMS, FORM_MARKS)
    }
}

/**
 * Snapshot of all PDFBox-extracted non-text editor metadata loaded from a single
 * memory-capped [PDDocument] parse.
 */
data class EditorMetadataSnapshot(
    val imageBlocks: List<PdfImageBlock> = emptyList(),
    val inkAnnotations: List<PdfInkAnnotation> = emptyList(),
    val shapeAnnotations: List<PdfShapeAnnotation> = emptyList(),
    val stampAnnotations: List<PdfStampAnnotation> = emptyList(),
    val noteAnnotations: List<PdfNoteAnnotation> = emptyList(),
    val markupAnnotations: List<PdfTextMarkupAnnotation> = emptyList(),
    val freeTextAnnotations: List<PdfFreeTextAnnotation> = emptyList(),
    val formFields: List<AcroFormFieldInfo> = emptyList(),
    val trackedFormMarks: List<PdfTrackedFormMark> = emptyList(),
    val outlineItems: List<PdfOutlineItem> = emptyList(),
    val documentMetadata: DocumentMetadata = DocumentMetadata(),
    val linkAnnotations: List<PdfLinkAnnotation> = emptyList(),
)

/**
 * Lightweight snapshot of all annotation domains (notes, markups, inks, shapes, stamps, and free-text)
 * loaded in a single memory-capped [PDDocument] parse without full editor hydration.
 */
data class AnnotationMetadataSnapshot(
    val inkAnnotations: List<PdfInkAnnotation> = emptyList(),
    val shapeAnnotations: List<PdfShapeAnnotation> = emptyList(),
    val stampAnnotations: List<PdfStampAnnotation> = emptyList(),
    val noteAnnotations: List<PdfNoteAnnotation> = emptyList(),
    val markupAnnotations: List<PdfTextMarkupAnnotation> = emptyList(),
    val freeTextAnnotations: List<PdfFreeTextAnnotation> = emptyList(),
)

/**
 * Splices [refreshed] items for [editedPages] into [existing] while preserving ascending page order.
 */
internal fun <T> splicePageItems(
    existing: List<T>,
    refreshed: List<T>,
    editedPages: Set<Int>,
    pageIndexOf: (T) -> Int,
): List<T> {
    if (editedPages.isEmpty()) return existing
    val refreshedByPage = refreshed.groupBy(pageIndexOf)
    val sortedEditedPages = editedPages.sorted()
    val result = ArrayList<T>(existing.size + refreshed.size)
    var editedCursor = 0

    for (item in existing) {
        val itemPage = pageIndexOf(item)
        if (itemPage in editedPages) {
            continue
        }
        while (editedCursor < sortedEditedPages.size && sortedEditedPages[editedCursor] < itemPage) {
            refreshedByPage[sortedEditedPages[editedCursor]]?.let(result::addAll)
            editedCursor++
        }
        result.add(item)
    }
    while (editedCursor < sortedEditedPages.size) {
        refreshedByPage[sortedEditedPages[editedCursor]]?.let(result::addAll)
        editedCursor++
    }
    return result
}

/**
 * Loads all non-text editor metadata domains (images, ink, shapes, stamps, sticky notes,
 * text markups, AcroForm fields, outline, and document properties) in a single memory-capped
 * [PdfBoxMemory.load] pass with per-domain fault isolation.
 */
class EditorMetadataLoader internal constructor(
    private val documentLoader: (File) -> PDDocument,
    private val extractImages: (PDDocument) -> List<PdfImageBlock>,
    private val extractInk: (PDDocument) -> List<PdfInkAnnotation>,
    private val extractShapes: (PDDocument) -> List<PdfShapeAnnotation>,
    private val extractStamps: (PDDocument) -> List<PdfStampAnnotation>,
    private val extractFormFields: (PDDocument) -> List<AcroFormFieldInfo>,
    private val extractImagesForPages: (PDDocument, Set<Int>) -> List<PdfImageBlock> = { doc, pages ->
        extractImages(doc).filter { it.pageIndex in pages }
    },
    private val extractInkForPages: (PDDocument, Set<Int>) -> List<PdfInkAnnotation> = { doc, pages ->
        extractInk(doc).filter { it.pageIndex in pages }
    },
    private val extractShapesForPages: (PDDocument, Set<Int>) -> List<PdfShapeAnnotation> = { doc, pages ->
        extractShapes(doc).filter { it.pageIndex in pages }
    },
    private val extractStampsForPages: (PDDocument, Set<Int>) -> List<PdfStampAnnotation> = { doc, pages ->
        extractStamps(doc).filter { it.pageIndex in pages }
    },
    private val extractFormFieldsForPages: (PDDocument, Set<Int>) -> List<AcroFormFieldInfo> = { doc, pages ->
        extractFormFields(doc).filter { it.pageIndex in pages }
    },
    private val extractNotes: (PDDocument) -> List<PdfNoteAnnotation> = { emptyList() },
    private val extractMarkups: (PDDocument) -> List<PdfTextMarkupAnnotation> = { emptyList() },
    private val extractNotesForPages: (PDDocument, Set<Int>) -> List<PdfNoteAnnotation> = { doc, pages ->
        extractNotes(doc).filter { it.pageIndex in pages }
    },
    private val extractMarkupsForPages: (PDDocument, Set<Int>) -> List<PdfTextMarkupAnnotation> = { doc, pages ->
        extractMarkups(doc).filter { it.pageIndex in pages }
    },
    private val extractFreeText: (PDDocument) -> List<PdfFreeTextAnnotation> = { emptyList() },
    private val extractFreeTextForPages: (PDDocument, Set<Int>) -> List<PdfFreeTextAnnotation> = { doc, pages ->
        extractFreeText(doc).filter { it.pageIndex in pages }
    },
    private val extractTrackedFormMarks: (PDDocument) -> List<PdfTrackedFormMark> = { emptyList() },
    private val extractTrackedFormMarksForPages: (PDDocument, Set<Int>) -> List<PdfTrackedFormMark> = { doc, pages ->
        extractTrackedFormMarks(doc).filter { it.pageIndex in pages }
    },
    private val extractOutline: (PDDocument) -> List<PdfOutlineItem> = { emptyList() },
    private val extractDocumentMetadata: (PDDocument) -> DocumentMetadata = { DocumentMetadata() },
    private val extractLinks: (PDDocument) -> List<PdfLinkAnnotation> = { emptyList() },
    private val extractUnifiedAnnotations: ((PDDocument, Set<Int>, Set<EditorRefreshDomain>) -> AnnotationMetadataSnapshot)? = null,
    private val extractUnifiedAnnotationsWithLinks: ((PDDocument) -> PdfDocumentOperations.UnifiedAnnotationExtraction)? = null,
) {
    constructor(
        contentEngine: PdfBoxContentEngine,
        advancedEngine: PdfDocumentOperations,
        documentLoader: (File) -> PDDocument = { file -> PdfBoxMemory.load(file) },
    ) : this(
        documentLoader = documentLoader,
        extractImages = { doc -> contentEngine.extractImageBlocks(doc) },
        extractInk = { doc -> advancedEngine.extractInkAnnotations(doc) },
        extractShapes = { doc -> advancedEngine.extractShapeAnnotations(doc) },
        extractStamps = { doc -> advancedEngine.extractStampAnnotations(doc) },
        extractFormFields = { doc -> advancedEngine.getAcroFormFields(doc) },
        extractImagesForPages = { doc, pages -> contentEngine.extractImageBlocks(doc, pages) },
        extractInkForPages = { doc, pages -> advancedEngine.extractInkAnnotations(doc, pages) },
        extractShapesForPages = { doc, pages -> advancedEngine.extractShapeAnnotations(doc, pages) },
        extractStampsForPages = { doc, pages -> advancedEngine.extractStampAnnotations(doc, pages) },
        extractFormFieldsForPages = { doc, pages -> advancedEngine.getAcroFormFields(doc, pages) },
        extractNotes = { doc -> advancedEngine.extractNoteAnnotations(doc) },
        extractMarkups = { doc -> advancedEngine.extractTextMarkupAnnotations(doc) },
        extractNotesForPages = { doc, pages -> advancedEngine.extractNoteAnnotations(doc, pages) },
        extractMarkupsForPages = { doc, pages -> advancedEngine.extractTextMarkupAnnotations(doc, pages) },
        extractFreeText = { doc -> advancedEngine.extractFreeTextAnnotations(doc) },
        extractFreeTextForPages = { doc, pages -> advancedEngine.extractFreeTextAnnotations(doc, pages) },
        extractTrackedFormMarks = { doc -> advancedEngine.extractTrackedFormMarks(doc) },
        extractTrackedFormMarksForPages = { doc, pages -> advancedEngine.extractTrackedFormMarks(doc, pages) },
        extractOutline = { doc -> advancedEngine.extractOutline(doc) },
        extractDocumentMetadata = { doc -> advancedEngine.getMetadata(doc) },
        extractLinks = { doc -> advancedEngine.extractLinkAnnotations(doc) },
        extractUnifiedAnnotations = { doc, pages, domains ->
            advancedEngine.extractAnnotations(doc, pages, domains)
        },
        extractUnifiedAnnotationsWithLinks = { doc ->
            advancedEngine.extractAnnotationsWithLinks(
                doc = doc,
                pageIndices = (0 until doc.numberOfPages).toSet(),
                domains = EditorRefreshDomain.ANNOTATION_DOMAINS,
                includeLinks = true,
            )
        },
    )

    fun load(file: File): EditorMetadataSnapshot {
        return runCatching {
            documentLoader(file).use { doc ->
                extract(doc)
            }
        }.getOrDefault(EditorMetadataSnapshot())
    }

    fun loadOutline(file: File): List<PdfOutlineItem> {
        return runCatching {
            documentLoader(file).use { doc ->
                extractOutline(doc)
            }
        }.getOrDefault(emptyList())
    }

    fun loadDocumentMetadata(file: File): DocumentMetadata {
        return runCatching {
            documentLoader(file).use { doc ->
                extractDocumentMetadata(doc)
            }
        }.getOrDefault(DocumentMetadata())
    }

    fun loadAnnotations(file: File): AnnotationMetadataSnapshot {
        return runCatching {
            documentLoader(file).use { doc ->
                extractAnnotations(doc)
            }
        }.getOrDefault(AnnotationMetadataSnapshot())
    }

    fun extractAnnotations(doc: PDDocument): AnnotationMetadataSnapshot {
        val unified = extractUnifiedAnnotations
        if (unified != null) {
            return runCatching {
                unified(doc, (0 until doc.numberOfPages).toSet(), EditorRefreshDomain.ANNOTATION_DOMAINS)
            }.getOrDefault(AnnotationMetadataSnapshot())
        }
        return AnnotationMetadataSnapshot(
            inkAnnotations = runCatching { extractInk(doc) }.getOrDefault(emptyList()),
            shapeAnnotations = runCatching { extractShapes(doc) }.getOrDefault(emptyList()),
            stampAnnotations = runCatching { extractStamps(doc) }.getOrDefault(emptyList()),
            noteAnnotations = runCatching { extractNotes(doc) }.getOrDefault(emptyList()),
            markupAnnotations = runCatching { extractMarkups(doc) }.getOrDefault(emptyList()),
            freeTextAnnotations = runCatching { extractFreeText(doc) }.getOrDefault(emptyList()),
        )
    }

    fun extract(doc: PDDocument): EditorMetadataSnapshot {
        val unifiedWithLinks = extractUnifiedAnnotationsWithLinks
        val (annotations, links) = if (unifiedWithLinks != null) {
            val combined = runCatching { unifiedWithLinks(doc) }
                .getOrDefault(PdfDocumentOperations.UnifiedAnnotationExtraction())
            combined.annotations to combined.linkAnnotations
        } else {
            extractAnnotations(doc) to runCatching { extractLinks(doc) }.getOrDefault(emptyList())
        }
        return EditorMetadataSnapshot(
            imageBlocks = runCatching { extractImages(doc) }.getOrDefault(emptyList()),
            inkAnnotations = annotations.inkAnnotations,
            shapeAnnotations = annotations.shapeAnnotations,
            stampAnnotations = annotations.stampAnnotations,
            noteAnnotations = annotations.noteAnnotations,
            markupAnnotations = annotations.markupAnnotations,
            freeTextAnnotations = annotations.freeTextAnnotations,
            formFields = runCatching { extractFormFields(doc) }.getOrDefault(emptyList()),
            trackedFormMarks = runCatching { extractTrackedFormMarks(doc) }.getOrDefault(emptyList()),
            outlineItems = runCatching { extractOutline(doc) }.getOrDefault(emptyList()),
            documentMetadata = runCatching { extractDocumentMetadata(doc) }.getOrDefault(DocumentMetadata()),
            linkAnnotations = links,
        )
    }

    fun loadPages(
        file: File,
        pageIndices: Set<Int>,
        domains: Set<EditorRefreshDomain>,
    ): EditorMetadataSnapshot {
        val pdfBoxDomains = domains.intersect(EditorRefreshDomain.PDFBOX_DOMAINS)
        if (pageIndices.isEmpty() || pdfBoxDomains.isEmpty()) {
            return EditorMetadataSnapshot()
        }
        return runCatching {
            documentLoader(file).use { doc ->
                extractPages(doc, pageIndices, pdfBoxDomains)
            }
        }.getOrDefault(EditorMetadataSnapshot())
    }

    fun extractPages(
        doc: PDDocument,
        pageIndices: Set<Int>,
        domains: Set<EditorRefreshDomain>,
    ): EditorMetadataSnapshot {
        if (pageIndices.isEmpty()) return EditorMetadataSnapshot()
        val requestedAnnotationDomains = domains.intersect(EditorRefreshDomain.ANNOTATION_DOMAINS)
        val unified = extractUnifiedAnnotations
        val annotations = if (unified != null) {
            if (requestedAnnotationDomains.isNotEmpty()) {
                runCatching {
                    unified(doc, pageIndices, requestedAnnotationDomains)
                }.getOrDefault(AnnotationMetadataSnapshot())
            } else {
                AnnotationMetadataSnapshot()
            }
        } else {
            AnnotationMetadataSnapshot(
                inkAnnotations = if (EditorRefreshDomain.INK in domains) {
                    runCatching { extractInkForPages(doc, pageIndices) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                },
                shapeAnnotations = if (EditorRefreshDomain.SHAPES in domains) {
                    runCatching { extractShapesForPages(doc, pageIndices) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                },
                stampAnnotations = if (EditorRefreshDomain.STAMPS in domains) {
                    runCatching { extractStampsForPages(doc, pageIndices) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                },
                noteAnnotations = if (EditorRefreshDomain.NOTES in domains) {
                    runCatching { extractNotesForPages(doc, pageIndices) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                },
                markupAnnotations = if (EditorRefreshDomain.MARKUPS in domains) {
                    runCatching { extractMarkupsForPages(doc, pageIndices) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                },
                freeTextAnnotations = if (EditorRefreshDomain.FREE_TEXT in domains) {
                    runCatching { extractFreeTextForPages(doc, pageIndices) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                },
            )
        }
        return EditorMetadataSnapshot(
            imageBlocks = if (EditorRefreshDomain.IMAGES in domains) {
                runCatching { extractImagesForPages(doc, pageIndices) }.getOrDefault(emptyList())
            } else {
                emptyList()
            },
            inkAnnotations = annotations.inkAnnotations,
            shapeAnnotations = annotations.shapeAnnotations,
            stampAnnotations = annotations.stampAnnotations,
            noteAnnotations = annotations.noteAnnotations,
            markupAnnotations = annotations.markupAnnotations,
            freeTextAnnotations = annotations.freeTextAnnotations,
            formFields = if (EditorRefreshDomain.FORMS in domains) {
                runCatching { extractFormFieldsForPages(doc, pageIndices) }.getOrDefault(emptyList())
            } else {
                emptyList()
            },
            trackedFormMarks = if (EditorRefreshDomain.FORM_MARKS in domains) {
                runCatching { extractTrackedFormMarksForPages(doc, pageIndices) }.getOrDefault(emptyList())
            } else {
                emptyList()
            },
        )
    }
}
