package dev.kaushik.gmailsummarizer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.encryption.*
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import dev.kaushik.gmailsummarizer.core.attachments.LocalExtractor
import dev.kaushik.gmailsummarizer.core.attachments.PasswordCandidates
import dev.kaushik.gmailsummarizer.core.domain.*
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.*
import org.apache.poi.poifs.crypt.*
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.*
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Entirely synthetic fixtures. These tests never connect to mail or LLM services. */
@RunWith(AndroidJUnit4::class) class AttachmentCompatibilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val extractor = LocalExtractor()
    @Before fun initializePdfBox() { PDFBoxResourceLoader.init(context) }
    private fun pdf(password: String? = null, text: Boolean = true): ByteArray = PDDocument().use { document ->
        val page = PDPage(); document.addPage(page)
        if (text) PDPageContentStream(document, page).use { stream -> stream.beginText(); stream.setFont(PDType1Font.HELVETICA, 12f); stream.newLineAtOffset(30f, 700f); stream.showText("Synthetic invoice 0012"); stream.endText() }
        if (password != null) document.protect(StandardProtectionPolicy("synthetic-owner", password, AccessPermission()).apply { encryptionKeyLength = 128; isPreferAES = true })
        ByteArrayOutputStream().also { document.save(it) }.toByteArray()
    }
    private fun office(): ByteArray = ByteArrayOutputStream().also { output -> ZipOutputStream(output).use { zip ->
        zip.putNextEntry(ZipEntry("word/document.xml")); zip.write("<w:p xmlns:w='test'><w:t>Synthetic invoice 0012</w:t></w:p>".toByteArray()); zip.closeEntry()
    } }.toByteArray()
    private suspend fun extract(name: String, bytes: ByteArray, passwords: List<String> = emptyList()) = extractor.extract(AttachmentInput(name, bytes, passwords, null), ExtractionBudget())
    @Test fun plainEncryptedWrongPasswordAndNoTextPdf() = runBlocking {
        assertTrue(extract("plain.pdf", pdf()).text.contains("Synthetic invoice"))
        val protected = pdf("synthetic-password")
        assertEquals(ExtractionStatus.ProtectedNoCandidates, extract("protected.pdf", protected).status)
        assertEquals(ExtractionStatus.PasswordNotFound, extract("protected.pdf", protected, listOf("wrong")).status)
        assertTrue(extract("protected.pdf", protected, listOf("wrong", "synthetic-password")).text.contains("0012"))
        assertEquals(ExtractionStatus.Empty, extract("scanned-like-no-text.pdf", pdf(text = false)).status)
        assertEquals(ExtractionStatus.Corrupt, extract("broken.pdf", byteArrayOf(1, 2, 3)).status)
    }
    @Test fun standardAndAgileOfficeDecryptionRuntimeGate() = runBlocking {
        for (mode in listOf(EncryptionMode.standard, EncryptionMode.agile)) {
            val bytes = POIFSFileSystem().use { fs ->
                val encryptor = EncryptionInfo(mode).encryptor
                encryptor.confirmPassword("synthetic-password")
                encryptor.getDataStream(fs).use { it.write(office()) }
                ByteArrayOutputStream().also { fs.writeFilesystem(it) }.toByteArray()
            }
            val result = extract("${mode.name}.docx", bytes, listOf("wrong", "synthetic-password"))
            assertEquals("Android Office runtime gate: $mode", ExtractionStatus.Ok, result.status)
            assertTrue(result.text.contains("0012"))
            assertEquals(ExtractionStatus.PasswordNotFound, extract("${mode.name}.docx", bytes, listOf("wrong")).status)
        }
    }
    @Test fun zipCryptoAndAesArchivesRuntimeGate() = runBlocking {
        for (method in listOf(EncryptionMethod.ZIP_STANDARD, EncryptionMethod.AES)) {
            val file = File(context.cacheDir, "synthetic-${UUID.randomUUID()}.zip")
            try {
                ZipFile(file, "synthetic-password".toCharArray()).use { zip ->
                    zip.addStream(ByteArrayInputStream("Synthetic archive 0012".toByteArray()), ZipParameters().apply {
                        fileNameInZip = "invoice.txt"; isEncryptFiles = true; encryptionMethod = method; aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    })
                }
                val result = extract("archive.zip", file.readBytes(), listOf("wrong", "synthetic-password"))
                assertEquals("Android ZIP runtime gate: $method", ExtractionStatus.Ok, result.status)
                assertTrue(result.text.contains("0012"))
            } finally { file.delete() }
        }
    }
    @Test fun generatedTemplatesOpenProtectedFiles() = runBlocking {
        val fields = mapOf("pan" to "aBcDe1234F", "dob" to "03-02-2001", "name" to "Asha Rao")
        var templates = emptyList<String>()
        val filled = mutableSetOf<String>()
        for (key in fields.keys) { filled += key; templates = PasswordCandidates.withTemplatesFor(templates, filled, key) }
        val profile = PasswordProfile(fields = fields, templates = templates)
        val candidates = PasswordCandidates.generate(profile, "bank@example.com", "statement.pdf")
        for (password in listOf("ABCDE1234F03022001", "abcde1234f0302", "Asha0302", "AshaAbcde1234f", "03022001ASHA")) {
            assertTrue("candidate missing: $password", password in candidates)
            val result = extract("statement.pdf", pdf(password), candidates)
            assertEquals("pdf opened with $password", ExtractionStatus.Ok, result.status)
            assertTrue(result.text.contains("0012"))
        }
        assertEquals(ExtractionStatus.PasswordNotFound, extract("statement.pdf", pdf("unrelated-secret"), candidates).status)
    }
}
