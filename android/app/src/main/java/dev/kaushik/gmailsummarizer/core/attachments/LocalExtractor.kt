package dev.kaushik.gmailsummarizer.core.attachments

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import dev.kaushik.gmailsummarizer.core.domain.*
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.coroutines.ensureActive
import net.lingala.zip4j.io.inputstream.ZipInputStream
import org.apache.poi.poifs.crypt.Decryptor
import org.apache.poi.poifs.crypt.EncryptionInfo
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.jsoup.Jsoup
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import javax.xml.parsers.SAXParserFactory
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

class LocalExtractor @Inject constructor() : AttachmentExtractor {
    companion object { val SUPPORTED_EXTENSIONS = setOf("txt", "csv", "md", "html", "htm", "pdf", "docx", "xlsx", "pptx", "zip") }
    override suspend fun extract(input: AttachmentInput, budget: ExtractionBudget): AttachmentText {
        val diagnostic = AppLog.begin(LogEvent.ATTACHMENT_EXTRACT)
        try {
            coroutineContext.ensureActive()
            val deadline = minOf(System.nanoTime() + 30_000_000_000, budget.deadline)
            fun done(text: String) = AttachmentText(input.filename, text.cappedCodePoints(input.cap), if (text.isBlank()) ExtractionStatus.Empty else ExtractionStatus.Ok, input.cap != null && text.codePointCount(0, text.length) > input.cap)
            return (try {
                budget.check()
                require(input.bytes.size <= 25 * 1024 * 1024)
                val ext = input.filename.substringAfterLast('.', "").lowercase()
                when (ext) {
                    "txt", "csv", "md" -> done(input.bytes.toString(Charsets.UTF_8))
                    "html", "htm" -> done(Jsoup.parse(input.bytes.toString(Charsets.UTF_8)).apply { select("script,style,head").remove() }.text())
                    "pdf" -> pdf(input, deadline)
                    "docx", "xlsx", "pptx" -> {
                        val bytes = if (input.bytes.take(4) == listOf(0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte())) decryptOffice(input, deadline) else input.bytes
                        if (bytes == null) AttachmentText(input.filename, status = if (input.passwords.isEmpty()) ExtractionStatus.ProtectedNoCandidates else ExtractionStatus.PasswordNotFound)
                        else done(readOffice(bytes, ext, budget, deadline))
                    }
                    "zip" -> if (input.depth >= 2) AttachmentText(input.filename, status = ExtractionStatus.BudgetExceeded) else archive(input, budget, deadline)
                    else -> AttachmentText(input.filename, status = ExtractionStatus.UnsupportedType)
                }
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (failure: AppFailure) { AttachmentText(input.filename, status = if (failure.code == "EXTRACTION_TIMEOUT") ExtractionStatus.TimedOut else ExtractionStatus.BudgetExceeded) }
            catch (_: OutOfMemoryError) { AttachmentText(input.filename, status = ExtractionStatus.BudgetExceeded) }
            catch (_: LinkageError) { AttachmentText(input.filename, status = ExtractionStatus.UnsupportedEncryption) }
            catch (_: Exception) { AttachmentText(input.filename, status = ExtractionStatus.Corrupt) }).also { AppLog.extraction(it.status) }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    private fun time(deadline: Long) { if (System.nanoTime() > deadline) throw AppFailure("EXTRACTION_TIMEOUT", "Extraction time budget reached.") }
    private fun pdf(input: AttachmentInput, deadline: Long): AttachmentText {
        val passwordDeadline = minOf(deadline, System.nanoTime() + 15_000_000_000)
        for (password in listOf("") + input.passwords.take(PasswordCandidates.MAX_CANDIDATES)) {
            time(passwordDeadline)
            try {
                PDDocument.load(input.bytes, password).use { document ->
                    val text = StringBuilder()
                    val stripper = PDFTextStripper()
                    for (page in 1..minOf(document.numberOfPages, 100)) {
                        time(deadline)
                        stripper.startPage = page; stripper.endPage = page
                        text.append(stripper.getText(document))
                        if (text.length > 2_000_000) throw AppFailure("EXTRACTION_BUDGET", "PDF text budget reached.")
                    }
                    val all = text.toString()
                    val capped = all.cappedCodePoints(input.cap)
                    return AttachmentText(input.filename, capped, if (all.isBlank()) ExtractionStatus.Empty else ExtractionStatus.Ok, capped != all || document.numberOfPages > 100)
                }
            } catch (_: InvalidPasswordException) { /* Try only locally generated candidates. */ }
        }
        return AttachmentText(input.filename, status = if (input.passwords.isEmpty()) ExtractionStatus.ProtectedNoCandidates else ExtractionStatus.PasswordNotFound)
    }
    private fun decryptOffice(input: AttachmentInput, deadline: Long): ByteArray? {
        POIFSFileSystem(ByteArrayInputStream(input.bytes)).use { fs ->
            val decryptor = Decryptor.getInstance(EncryptionInfo(fs))
            val stop = minOf(deadline, System.nanoTime() + 15_000_000_000)
            for (password in listOf("") + input.passwords.take(PasswordCandidates.MAX_CANDIDATES)) {
                time(stop)
                if (decryptor.verifyPassword(password)) return decryptor.getDataStream(fs).use { boundedRead(it, 25 * 1024 * 1024) }
            }
        }
        return null
    }
    private fun readOffice(bytes: ByteArray, ext: String, budget: ExtractionBudget, deadline: Long): String {
        val output = StringBuilder()
        var count = 0
        var expanded = 0L
        java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                time(deadline)
                val entry = zip.nextEntry ?: break
                if (++count > 2500) throw AppFailure("EXTRACTION_BUDGET", "Office entry budget reached.")
                safePath(entry.name)
                if (entry.isDirectory) continue
                val relevant = when (ext) {
                    "docx" -> Regex("word/document[^/]*\\.xml").matches(entry.name)
                    "xlsx" -> Regex("xl/(sharedStrings[^/]*|worksheets/[^/]+)\\.xml").matches(entry.name)
                    else -> Regex("ppt/slides/slide[^/]*\\.xml").matches(entry.name)
                }
                // Read even ignored entries through the byte budget; ZipInputStream.closeEntry can otherwise inflate without limits.
                val data = boundedRead(zip, 25 * 1024 * 1024) { n -> expanded += n; budget.check(n); time(deadline); if (expanded > 50L * 1024 * 1024) throw AppFailure("EXTRACTION_BUDGET", "Office expansion budget reached.") }
                if (relevant) output.append(secureXml(data)).append('\n')
                if (output.length > 2_000_000) throw AppFailure("EXTRACTION_BUDGET", "Office text budget reached.")
            }
        }
        return output.toString()
    }
    private suspend fun archive(input: AttachmentInput, budget: ExtractionBudget, deadline: Long): AttachmentText {
        val good = linkedMapOf<String, AttachmentText>()
        var protected = false
        val passwordStop = minOf(deadline, System.nanoTime() + 15_000_000_000)
        for (password in listOf("") + input.passwords.take(PasswordCandidates.MAX_CANDIDATES)) {
            coroutineContext.ensureActive(); time(passwordStop)
            try {
                ZipInputStream(ByteArrayInputStream(input.bytes), password.toCharArray()).use { zip ->
                    var members = 0; var expanded = 0L
                    while (true) {
                        time(deadline); budget.check()
                        val entry = zip.nextEntry ?: break
                        safePath(entry.fileName)
                        if (entry.isDirectory) continue
                        if (++members > 10 || ++budget.inspected > 100) throw AppFailure("EXTRACTION_BUDGET", "Archive entry budget reached.")
                        val data = boundedRead(zip, 25 * 1024 * 1024) { n ->
                            expanded += n; budget.check(n); time(deadline)
                            if (expanded > 50L * 1024 * 1024) throw AppFailure("EXTRACTION_BUDGET", "Archive output budget reached.")
                        }
                        if (entry.fileName !in good) good[entry.fileName] = extract(input.copy(filename = entry.fileName, bytes = data, depth = input.depth + 1), budget)
                    }
                }
                protected = false
                break
            } catch (failure: net.lingala.zip4j.exception.ZipException) {
                if (failure.type == net.lingala.zip4j.exception.ZipException.Type.WRONG_PASSWORD) protected = true else throw failure
            }
        }
        if (good.isEmpty()) return AttachmentText(input.filename, status = if (protected) { if (input.passwords.isEmpty()) ExtractionStatus.ProtectedNoCandidates else ExtractionStatus.PasswordNotFound } else ExtractionStatus.Empty)
        val text = good.values.joinToString("\n\n") { "${it.filename} [${it.status}]\n${it.text}" } + if (protected) "\nSome archive members remain protected." else ""
        return AttachmentText(input.filename, text.cappedCodePoints(input.cap), if (protected) { if (input.passwords.isEmpty()) ExtractionStatus.ProtectedNoCandidates else ExtractionStatus.PasswordNotFound } else good.values.firstOrNull { it.status !in setOf(ExtractionStatus.Ok, ExtractionStatus.Empty) }?.status ?: ExtractionStatus.Ok, text != text.cappedCodePoints(input.cap) || good.values.any { it.truncated })
    }
}
fun safePath(name: String) {
    require(!name.startsWith('/') && !name.startsWith('\\') && !Regex("^[A-Za-z]:").containsMatchIn(name) && name.replace('\\', '/').split('/').none { it == ".." }) { "Unsafe archive path" }
}
fun boundedRead(stream: InputStream, max: Int, onRead: (Int) -> Unit = {}): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var count = 0
    while (true) {
        val n = stream.read(buffer)
        if (n < 0) break
        count += n; onRead(n)
        if (count > max) throw AppFailure("EXTRACTION_BUDGET", "Decoded byte budget reached.")
        output.write(buffer, 0, n)
    }
    return output.toByteArray()
}
fun secureXml(bytes: ByteArray): String {
    // Android's Expat SAX implementation does not implement every Xerces feature.
    // Decode before parsing and reject declarations independently of parser features.
    val charset = when {
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
        bytes.size >= 2 && bytes[0] == '<'.code.toByte() && bytes[1] == 0.toByte() -> Charsets.UTF_16LE
        bytes.size >= 2 && bytes[0] == 0.toByte() && bytes[1] == '<'.code.toByte() -> Charsets.UTF_16BE
        else -> Charsets.UTF_8
    }
    val xml = bytes.toString(charset).removePrefix("\uFEFF")
    require(!Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(xml)) { "XML declarations are not allowed." }
    val factory = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }
    val text = StringBuilder()
    factory.newSAXParser().parse(InputSource(java.io.StringReader(xml)), object : DefaultHandler() {
        override fun characters(ch: CharArray, start: Int, length: Int) { text.append(ch, start, length) }
        override fun endElement(uri: String?, localName: String?, qName: String?) { if (localName in setOf("p", "t", "row", "v")) text.append(' ') }
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw org.xml.sax.SAXException("External resources are forbidden.")
    })
    return text.toString()
}
