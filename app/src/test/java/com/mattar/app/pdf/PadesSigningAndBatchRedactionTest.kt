package com.mattar.app.pdf

import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.mattar.app.model.PdfRect
import com.mattar.app.pdf.scene.NativeLayerPreviewPdfs
import com.mattar.app.pdf.scene.NativePdfSession
import com.mattar.app.pdf.scene.NativePdfSessionFactory
import com.mattar.app.pdf.scene.NativeRedactionResult
import com.mattar.app.pdf.scene.NativeTextNode
import com.mattar.app.pdf.scene.NativeVectorNode
import com.mattar.app.pdf.scene.RustPdfEditingBackend
import com.mattar.app.pdf.scene.SaveMode
import com.mattar.app.pdf.scene.SceneMutationResult
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.util.Matrix
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x500.style.IETFUtils
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PadesSigningAndBatchRedactionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
    }

    private fun createSimplePdf(name: String = "contract.pdf", text: String = "Contract Agreement 2026"): File {
        val file = tempFolder.newFile(name)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 14f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText(text)
                cs.endText()
            }
            doc.save(file)
        }
        return file
    }

    private fun createComplexPiiPdf(): File {
        val file = tempFolder.newFile("complex_pii.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)

            // Build a Form XObject containing a sensitive SSN
            val form = PDAppearanceStream(doc)
            form.resources = com.tom_roush.pdfbox.pdmodel.PDResources()
            form.bBox = PDRectangle(0f, 0f, 300f, 40f)
            PDPageContentStream(doc, form).use { fcs ->
                fcs.beginText()
                fcs.setFont(PDType1Font.HELVETICA, 12f)
                fcs.newLineAtOffset(4f, 14f)
                fcs.showText("SSN: 123-45-6789")
                fcs.endText()
            }

            PDPageContentStream(doc, page).use { cs ->
                // 1. Regular text line to keep
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 720f)
                cs.showText("Public Header Document")
                cs.endText()

                // 2. Email under a CTM translation transform
                cs.saveGraphicsState()
                cs.transform(Matrix.getTranslateInstance(72f, 640f))
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(0f, 0f)
                cs.showText("alice.secret@example.com")
                cs.endText()
                cs.restoreGraphicsState()

                // 3. Phone number
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 560f)
                cs.showText("(555) 867-5309")
                cs.endText()

                // 4. Form XObject containing SSN placed via CTM
                cs.saveGraphicsState()
                cs.transform(Matrix.getTranslateInstance(72f, 480f))
                cs.drawForm(form)
                cs.restoreGraphicsState()
            }
            doc.save(file)
        }
        return file
    }

    internal companion object {
        fun generateTestPkcs12(
            subjectCn: String = "Jane Doe",
            issuerCn: String = "Test Root CA",
            password: String = "test-pass-123",
        ): ByteArray {
            val provider = PdfSigningSupport.bcProvider
            val keyGen = KeyPairGenerator.getInstance("RSA", provider)
            keyGen.initialize(2048, SecureRandom())

            val now = System.currentTimeMillis()
            val notBefore = Date(now - 60_000L)
            val notAfter = Date(now + 365L * 24L * 60L * 60L * 1000L)

            // Root CA
            val caPair = keyGen.generateKeyPair()
            val caName = X500Name("CN=$issuerCn, O=Test Trust")
            val caBuilder = JcaX509v3CertificateBuilder(
                caName,
                BigInteger.valueOf(1),
                notBefore,
                notAfter,
                caName,
                caPair.public,
            )
            caBuilder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            val caSigner = JcaContentSignerBuilder("SHA256withRSA").setProvider(provider).build(caPair.private)
            val caCert = JcaX509CertificateConverter().setProvider(provider).getCertificate(caBuilder.build(caSigner))

            // Leaf signing certificate
            val leafPair = keyGen.generateKeyPair()
            val leafName = X500Name("CN=$subjectCn, O=Mattar Legal")
            val leafBuilder = JcaX509v3CertificateBuilder(
                caName,
                BigInteger.valueOf(2),
                notBefore,
                notAfter,
                leafName,
                leafPair.public,
            )
            leafBuilder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            val leafCert = JcaX509CertificateConverter().setProvider(provider).getCertificate(leafBuilder.build(caSigner))

            val ks = KeyStore.getInstance("PKCS12", provider)
            ks.load(null, null)
            ks.setKeyEntry("signing", leafPair.private, password.toCharArray(), arrayOf(leafCert, caCert))
            val out = ByteArrayOutputStream()
            ks.store(out, password.toCharArray())
            return out.toByteArray()
        }
    }

    @Test
    fun testSignDocumentWithValidPkcs12ProducesVerifiablePadesSignatureAndClearsSecrets() {
        val srcPdf = createSimplePdf()
        val signedPdf = tempFolder.newFile("signed_p12.pdf")
        val rawP12 = generateTestPkcs12(subjectCn = "Jane Doe", issuerCn = "Test Root CA", password = "secret-p12-password")

        // Inspect certificate metadata first
        val inspectResult = PdfSigningSupport.inspectPkcs12(rawP12, "secret-p12-password".toCharArray())
        assertTrue("Expected Valid inspection result", inspectResult is CertificateInspectionResult.Valid)
        val info = (inspectResult as CertificateInspectionResult.Valid).info
        assertEquals("Jane Doe", info.subjectCn)
        assertEquals("Test Root CA", info.issuerCn)
        assertFalse(info.isExpired)

        val p12BytesForSigning = rawP12.copyOf()
        val passwordChars = "secret-p12-password".toCharArray()
        val engine = PdfDocumentOperations(textBackend = null)
        val ok = engine.signDocument(
            file = srcPdf,
            outputFile = signedPdf,
            config = DigitalCertConfig(
                signerName = "Jane Doe",
                reason = "Contract approval",
                location = "San Francisco, CA",
                pageIndex = 0,
                visualBounds = RectF(360f, 680f, 560f, 740f),
                certificateSource = SigningCertificateSource.Pkcs12(p12BytesForSigning, passwordChars),
            ),
        )

        assertTrue("signDocument with valid .p12 should succeed", ok)
        assertTrue(signedPdf.exists() && signedPdf.length() > 0L)

        // Sensitive buffers must be wiped after saveIncremental completes
        assertTrue("Password CharArray must be zeroed", passwordChars.all { it == '\u0000' })
        assertTrue("PKCS#12 ByteArray must be zeroed", p12BytesForSigning.all { it == 0.toByte() })

        // Verify PDFBox /ByteRange + BouncyCastle CMS SignedData cryptographic integrity
        val signatures = verifyPdfSignatures(signedPdf)
        assertEquals(1, signatures.size)
        val sig = signatures.first()
        assertEquals(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED.name, sig.subFilter)
        assertTrue("Signature /ByteRange must cover entire incremental PDF", sig.coversWholeDocument)
        assertTrue("CMS SignedData cryptographic verification must pass", sig.cmsVerified)
        assertEquals("Jane Doe", sig.subjectCn)
        assertEquals("Test Root CA", sig.issuerCn)

        // Visual stamp must be present and must NOT have invalidated the signature
        val extracted = PDDocument.load(signedPdf).use { PDFTextStripper().getText(it) }
        assertTrue("Visual signature stamp should appear in document", extracted.contains("Digitally Signed by: Jane Doe"))

        // Tampering with 1 byte inside the signed content must break CMS verification
        val tamperedPdf = tempFolder.newFile("tampered_p12.pdf")
        val bytes = signedPdf.readBytes()
        val idx = bytes.indexOf('C'.code.toByte()).takeIf { it in 10 until sig.byteRange[1] } ?: 20
        bytes[idx] = (bytes[idx].toInt() xor 0x01).toByte()
        tamperedPdf.writeBytes(bytes)
        val tamperedSigs = verifyPdfSignatures(tamperedPdf)
        assertEquals(1, tamperedSigs.size)
        assertFalse("Tampered PDF must fail CMS verification", tamperedSigs.first().cmsVerified)
    }

    @Test
    fun testSignDocumentWithWrongPkcs12PasswordFailsCleanly() {
        val srcPdf = createSimplePdf("wrong_pw_src.pdf")
        val signedPdf = tempFolder.newFile("wrong_pw_out.pdf")
        val rawP12 = generateTestPkcs12(password = "correct-password")

        val inspectResult = PdfSigningSupport.inspectPkcs12(rawP12, "wrong-password".toCharArray())
        assertTrue(inspectResult is CertificateInspectionResult.Invalid)
        assertTrue((inspectResult as CertificateInspectionResult.Invalid).isPasswordError)

        val pwChars = "wrong-password".toCharArray()
        val p12Copy = rawP12.copyOf()
        val engine = PdfDocumentOperations(textBackend = null)
        val ok = engine.signDocument(
            file = srcPdf,
            outputFile = signedPdf,
            config = DigitalCertConfig(
                signerName = "Jane Doe",
                certificateSource = SigningCertificateSource.Pkcs12(p12Copy, pwChars),
            ),
        )

        assertFalse("signDocument must fail with wrong .p12 password", ok)
        assertFalse("Failed signing must not leave output file", signedPdf.exists())
        assertTrue("Password must still be zeroed on failure", pwChars.all { it == '\u0000' })
    }

    @Test
    fun testSignDocumentWithLocalSelfSignedKeyProducesVerifiableCmsSignature() {
        val srcPdf = createSimplePdf("self_signed_src.pdf")
        val signedPdf = tempFolder.newFile("self_signed_out.pdf")
        val engine = PdfDocumentOperations(textBackend = null)

        val ok = engine.signDocument(
            file = srcPdf,
            outputFile = signedPdf,
            config = DigitalCertConfig(
                signerName = "Alex Rivera",
                reason = "Personal tamper seal",
                location = "Seattle, WA",
                visualBounds = null,
                certificateSource = SigningCertificateSource.LocalSelfSigned("Alex Rivera"),
            ),
        )

        assertTrue("Self-signed signing should succeed", ok)
        val signatures = verifyPdfSignatures(signedPdf)
        assertEquals(1, signatures.size)
        val sig = signatures.first()
        assertTrue(sig.coversWholeDocument)
        assertTrue("Self-signed CMS signature must cryptographically verify", sig.cmsVerified)
        assertEquals("Alex Rivera", sig.subjectCn)
        assertEquals("Alex Rivera", sig.issuerCn)
    }

    @Test
    fun testBatchRustRedactionPerformsSingleFullOptimizeSaveFor20Matches() {
        val srcPdf = createSimplePdf("batch_20.pdf")
        var redactRegionCalls = 0
        val compileSaveModes = mutableListOf<SaveMode>()
        var sessionCreateCount = 0

        val spyBackend = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory { bytes ->
                sessionCreateCount++
                object : NativePdfSession {
                    override fun pageCount(): Int = 2

                    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

                    override fun promoteNode(pageIndex: Int, nodeId: String) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(bytes, null)

                    override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun replaceText(pageIndex: Int, nodeId: String, newText: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?, timestampMs: Long) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun applyInlineStyle(pageIndex: Int, nodeId: String, startChar: Int, endChar: Int, bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?, fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?, highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

                    override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long): NativeRedactionResult {
                        redactRegionCalls++
                        return NativeRedactionResult(
                            mutation = SceneMutationResult(redactRegionCalls.toLong(), pageIndex, 1, null, true, false, true),
                            strippedNodeCount = 1,
                        )
                    }

                    override fun compileSave(mode: SaveMode): ByteArray {
                        compileSaveModes.add(mode)
                        return bytes
                    }

                    override fun close() = Unit
                }
            },
        )

        // 20 non-overlapping match regions across 2 pages
        val regions = (0 until 20).map { i ->
            val pageIdx = i / 10
            val y = 50f + (i % 10) * 60f
            pageIdx to PdfRect(72f, y, 220f, y + 18f)
        }

        val result = spyBackend.redactAreasTrue(srcPdf, regions)
        assertTrue("Batch redaction should succeed", result.applied)
        assertEquals(20, result.redactedRegionCount)
        assertEquals(20, result.strippedNodeCount)
        assertEquals("Should open only 1 mattar-core session", 1, sessionCreateCount)
        assertEquals("Should call redactRegion once per non-overlapping match", 20, redactRegionCalls)
        assertEquals("Should perform exactly ONE FULL_OPTIMIZE save", listOf(SaveMode.FULL_OPTIMIZE), compileSaveModes)
        spyBackend.close()
    }

    @Test
    fun testNativeRustBatchPatternRedactionRemovesCtmAndFormXObjectText() {
        val rustBackend = RustPdfEditingBackend.tryCreate()
        assertNotNull("Host native Rust backend must be available when MATTAR_REQUIRE_NATIVE_E2E=1", rustBackend)
        val backend = rustBackend!!

        val pdfFile = createComplexPiiPdf()
        val engine = PdfDocumentOperations(textBackend = backend)
        val regexes = listOf(
            Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}"""),
            Regex("""(\+\d{1,3}[\s-]?)?\(?\d{3}\)?[\s.-]\d{3}[\s.-]\d{4}"""),
            Regex("""\b\d{3}-\d{2}-\d{4}\b"""),
        )

        val matches = engine.findPatternMatches(pdfFile, regexes)
        assertTrue("Should detect email, phone, and Form XObject SSN (found ${matches.size})", matches.size >= 3)

        val regions = matches.map { (pageIdx, rect) ->
            pageIdx to PdfRect(rect.left, rect.top, rect.right, rect.bottom)
        }
        val batchResult = backend.redactAreasTrue(pdfFile, regions)
        assertTrue("Native Rust batch redaction must succeed: ${batchResult.errorMessage}", batchResult.applied)

        // Verify zero residual characters in BOTH PDFBox PDFTextStripper AND Rust text extraction
        val pdfBoxText = PDDocument.load(pdfFile).use { PDFTextStripper().getText(it) }
        val rustText = backend.openIsolatedSession(pdfFile).use { it.extractAllText().joinToString("\n\n") }

        listOf("alice.secret@example.com", "867-5309", "123-45-6789").forEach { secret ->
            assertFalse("PDFTextStripper must not extract redacted text '$secret'", pdfBoxText.contains(secret))
            assertFalse("Rust extraction must not extract redacted text '$secret'", rustText.contains(secret))
        }
        assertTrue("Unredacted header text should remain intact", pdfBoxText.contains("Public Header Document"))
        backend.close()
    }

    @Test
    fun testBatchRedactionPreservesOverlappingLShapedAndStaggeredBoxes() {
        val srcPdf = createSimplePdf("staggered_redaction.pdf")
        val recordedRects = mutableListOf<Pair<Int, PdfRect>>()

        val spyBackend = RustPdfEditingBackend(
            sessionFactory = NativePdfSessionFactory { bytes ->
                object : NativePdfSession {
                    override fun pageCount(): Int = 1

                    override fun listTextNodes(pageIndex: Int): List<NativeTextNode> = emptyList()

                    override fun promoteNode(pageIndex: Int, nodeId: String) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun buildLayerPreviewPdfs(pageIndex: Int) = NativeLayerPreviewPdfs(bytes, null)

                    override fun setSelection(pageIndex: Int, nodeId: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun replaceText(pageIndex: Int, nodeId: String, newText: String, caretIndex: Int, selectionStart: Int?, selectionEnd: Int?, timestampMs: Long) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun applyInlineStyle(pageIndex: Int, nodeId: String, startChar: Int, endChar: Int, bold: Boolean?, italic: Boolean?, underline: Boolean?, colorArgb: Int?, fontSizePt: Float?, timestampMs: Long, strikethrough: Boolean?, fontFamily: String?, highlightColorArgb: Int?, clearHighlight: Boolean, charSpacingPt: Float?, leadingPt: Float?) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun transformNode(pageIndex: Int, nodeId: String, dxPt: Float, dyPt: Float, scaleX: Float, scaleY: Float, timestampMs: Long) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun deleteNode(pageIndex: Int, nodeId: String, timestampMs: Long) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun listVectorNodes(pageIndex: Int): List<NativeVectorNode> = emptyList()

                    override fun recolorVectorNode(pageIndex: Int, nodeId: String, fillArgb: Int?, strokeArgb: Int?, strokeWidthPt: Float?, timestampMs: Long) = SceneMutationResult(1, pageIndex, 0, null, false, false, false)

                    override fun redactRegion(pageIndex: Int, rectPt: PdfRect, fillColorArgb: Int, timestampMs: Long): NativeRedactionResult {
                        recordedRects.add(pageIndex to rectPt)
                        return NativeRedactionResult(
                            mutation = SceneMutationResult(recordedRects.size.toLong(), pageIndex, 1, null, true, false, true),
                            strippedNodeCount = 1,
                        )
                    }

                    override fun compileSave(mode: SaveMode): ByteArray = bytes

                    override fun close() = Unit
                }
            },
        )

        // 1. Overlapping L-shaped / staggered pair must NOT collapse into one enclosing AABB.
        val boxA = PdfRect(50f, 100f, 150f, 140f)
        val boxB = PdfRect(120f, 120f, 220f, 180f)
        val staggeredResult = spyBackend.redactAreasTrue(srcPdf, listOf(0 to boxA, 0 to boxB))
        assertTrue(staggeredResult.applied)
        assertEquals(2, staggeredResult.redactedRegionCount)
        assertEquals(listOf(0 to boxA, 0 to boxB), recordedRects)

        // 2. Exact duplicates and fully contained boxes are deduplicated without losing coverage.
        recordedRects.clear()
        val outer = PdfRect(40f, 200f, 200f, 260f)
        val inner = PdfRect(60f, 210f, 140f, 240f)
        val dedupResult = spyBackend.redactAreasTrue(srcPdf, listOf(0 to outer, 0 to outer, 0 to inner))
        assertTrue(dedupResult.applied)
        assertEquals(3, dedupResult.redactedRegionCount)
        assertEquals(listOf(0 to outer), recordedRects)

        // 3. Strictly collinear horizontal and vertical overlaps merge with zero added area.
        recordedRects.clear()
        val h1 = PdfRect(50f, 300f, 130f, 320f)
        val h2 = PdfRect(110f, 300f, 210f, 320f)
        val v1 = PdfRect(300f, 50f, 340f, 150f)
        val v2 = PdfRect(300f, 120f, 340f, 230f)
        val collinearResult = spyBackend.redactAreasTrue(srcPdf, listOf(0 to h1, 0 to h2, 0 to v1, 0 to v2))
        assertTrue(collinearResult.applied)
        assertEquals(4, collinearResult.redactedRegionCount)
        assertEquals(
            listOf(
                0 to PdfRect(50f, 300f, 210f, 320f),
                0 to PdfRect(300f, 50f, 340f, 230f),
            ),
            recordedRects,
        )
        spyBackend.close()
    }

    @Test
    fun testNativeRustStaggeredOverlappingRedactionPreservesCornerText() {
        val rustBackend = RustPdfEditingBackend.tryCreate()
        assertNotNull("Host native Rust backend must be available when MATTAR_REQUIRE_NATIVE_E2E=1", rustBackend)
        val backend = rustBackend!!

        val pdfFile = File(tempFolder.root, "staggered_corner.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                // Line 1 (visual y ~ 92): LEFT_SECRET on left, KEEP_TOP_RIGHT on right
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("LEFT_SECRET")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(240f, 700f)
                cs.showText("KEEP_TOP_RIGHT")
                cs.endText()

                // Line 2 (visual y ~ 122): KEEP_BOTTOM_LEFT on left, RIGHT_SECRET on right
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 670f)
                cs.showText("KEEP_BOTTOM_LEFT")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(240f, 670f)
                cs.showText("RIGHT_SECRET")
                cs.endText()
            }
            doc.save(pdfFile)
        }

        // Two staggered overlapping rectangles covering LEFT_SECRET (top-left) and RIGHT_SECRET (bottom-right)
        // whose enclosing AABB would also cover KEEP_TOP_RIGHT and KEEP_BOTTOM_LEFT.
        val topLeftRect = PdfRect(68f, 78f, 225f, 112f)
        val bottomRightRect = PdfRect(210f, 108f, 360f, 136f)
        val res = backend.redactAreasTrue(pdfFile, listOf(0 to topLeftRect, 0 to bottomRightRect))
        assertTrue("Staggered redaction must succeed: ${res.errorMessage}", res.applied)

        val extracted = backend.openIsolatedSession(pdfFile).use { it.extractAllText().joinToString("\n\n") }
        assertFalse("LEFT_SECRET must be redacted", extracted.contains("LEFT_SECRET"))
        assertFalse("RIGHT_SECRET must be redacted", extracted.contains("RIGHT_SECRET"))
        assertTrue("KEEP_TOP_RIGHT outside both boxes must survive", extracted.contains("KEEP_TOP_RIGHT"))
        assertTrue("KEEP_BOTTOM_LEFT outside both boxes must survive", extracted.contains("KEEP_BOTTOM_LEFT"))
        backend.close()
    }

    @Test
    fun testNativeRedactTightLeadingConsecutiveLinesPreservesAdjacentWords() {
        val rustBackend = RustPdfEditingBackend.tryCreate()
        assertNotNull("Host native Rust backend must be available when MATTAR_REQUIRE_NATIVE_E2E=1", rustBackend)
        val backend = rustBackend!!

        val pdfFile = File(tempFolder.root, "tight_leading.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                // Two consecutive lines with 12pt font and 12.6pt leading (1.05x <= 1.1x font height)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 700f)
                cs.showText("KeepAlpha a1@test.com KeepBeta")
                cs.endText()

                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 687.4f)
                cs.showText("KeepGamma b2@test.com KeepDelta")
                cs.endText()
            }
            doc.save(pdfFile)
        }

        val engine = PdfDocumentOperations(textBackend = backend)
        val emailRx = listOf(Regex("""[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}"""))
        val details = engine.findPatternMatchDetails(pdfFile, emailRx)
        assertEquals("Should match both tight-leading emails", 2, details.size)
        val sorted = details.sortedBy { it.boundsPt.top }
        assertTrue(
            "Tight-leading consecutive match boxes must not overlap vertically (${sorted[0].boundsPt} vs ${sorted[1].boundsPt})",
            sorted[0].boundsPt.bottom <= sorted[1].boundsPt.top + 0.01f,
        )

        val regions = details.map { d ->
            d.pageIndex to PdfRect(d.boundsPt.left, d.boundsPt.top, d.boundsPt.right, d.boundsPt.bottom)
        }
        val res = backend.redactAreasTrue(pdfFile, regions)
        assertTrue("Tight-leading batch redaction must succeed: ${res.errorMessage}", res.applied)

        val extracted = backend.openIsolatedSession(pdfFile).use { it.extractAllText().joinToString("\n\n") }
        assertFalse("a1@test.com must be redacted", extracted.contains("a1@test.com"))
        assertFalse("b2@test.com must be redacted", extracted.contains("b2@test.com"))
        listOf("KeepAlpha", "KeepBeta", "KeepGamma", "KeepDelta").forEach { word ->
            assertTrue("Adjacent word '$word' must remain intact (got: $extracted)", extracted.contains(word))
        }
        backend.close()
    }

    private data class VerifiedSignatureInfo(
        val subFilter: String?,
        val byteRange: IntArray,
        val coversWholeDocument: Boolean,
        val cmsVerified: Boolean,
        val subjectCn: String?,
        val issuerCn: String?,
    )

    private fun verifyPdfSignatures(pdfFile: File): List<VerifiedSignatureInfo> {
        val pdfBytes = pdfFile.readBytes()
        val provider = BouncyCastleProvider()
        return PDDocument.load(pdfBytes).use { doc ->
            doc.signatureDictionaries.map { sig ->
                val byteRange = sig.byteRange
                val coversWhole = byteRange.size == 4 &&
                    byteRange[0] == 0 &&
                    byteRange[1] > 0 &&
                    byteRange[2] > byteRange[1] &&
                    byteRange[3] > 0 &&
                    (byteRange[2] + byteRange[3] == pdfBytes.size)
                var cmsVerified = false
                var subjectCn: String? = null
                var issuerCn: String? = null
                runCatching {
                    val cms = CMSSignedData(
                        CMSProcessableByteArray(sig.getSignedContent(pdfBytes)),
                        sig.getContents(pdfBytes),
                    )
                    val signer = cms.signerInfos.signers.firstOrNull()
                    if (signer != null) {
                        @Suppress("UNCHECKED_CAST")
                        val certHolder = cms.certificates
                            .getMatches(signer.sid as org.bouncycastle.util.Selector<X509CertificateHolder>)
                            .firstOrNull()
                        if (certHolder != null) {
                            subjectCn = certHolder.subject.getRDNs(BCStyle.CN).firstOrNull()?.first?.value
                                ?.let { IETFUtils.valueToString(it) } ?: certHolder.subject.toString()
                            issuerCn = certHolder.issuer.getRDNs(BCStyle.CN).firstOrNull()?.first?.value
                                ?.let { IETFUtils.valueToString(it) } ?: certHolder.issuer.toString()
                            cmsVerified = signer.verify(
                                JcaSimpleSignerInfoVerifierBuilder().setProvider(provider).build(certHolder),
                            )
                        }
                    }
                }
                VerifiedSignatureInfo(
                    subFilter = sig.subFilter,
                    byteRange = byteRange,
                    coversWholeDocument = coversWhole,
                    cmsVerified = cmsVerified,
                    subjectCn = subjectCn,
                    issuerCn = issuerCn,
                )
            }
        }
    }
}
