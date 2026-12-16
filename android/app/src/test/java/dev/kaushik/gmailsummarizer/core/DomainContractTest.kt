package dev.kaushik.gmailsummarizer.core

import dev.kaushik.gmailsummarizer.background.*
import dev.kaushik.gmailsummarizer.core.attachments.*
import dev.kaushik.gmailsummarizer.core.digest.*
import dev.kaushik.gmailsummarizer.core.domain.*
import dev.kaushik.gmailsummarizer.core.llm.*
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DomainContractTest {
    @Test fun unicodeCapsPreserveCodePointsAndUnlimited() {
        assertEquals("a😀", "a😀b".cappedCodePoints(2))
        assertEquals("a😀b", "a😀b".cappedCodePoints(null))
        assertEquals("", "😀".cappedCodePoints(0))
    }
    @Test fun explicitUnlimitedDiffersFromInheritedDefault() {
        val defaults = Processing()
        val account = Account(email = "a@example.com", overrides = defaults.copy(bodyChars = null))
        assertNull((account.overrides ?: defaults).bodyChars)
        assertEquals(3000, (account.copy(overrides = null).overrides ?: defaults).bodyChars)
    }
    @Test fun invalidCategoriesAndZeroCapsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { Processing(maxEmails = 0).validate() }
        assertThrows(IllegalArgumentException::class.java) { Processing(categories = listOf(Category(name = "Bills", description = ""), Category(name = "bills", description = ""))).validate() }
        assertThrows(IllegalArgumentException::class.java) { Processing(userPrompt = "{emails}").validate() }
    }
    @Test fun passwordOrderAndLeadingZeros() {
        val profile = PasswordProfile(fields = mapOf("pan" to "AbC", "account_last4" to "0012", "dob" to "2001-02-03", "name" to "É-Asha 9", "mobile" to "+91 90000 00123", "customKey" to "007"), literals = listOf("global", "rule"), templates = listOf("{PAN}", "{account_last4}", "{missing}", "{customKey}"), rules = listOf(PasswordRule("bank", listOf("rule"), listOf("{dob_ddmmyyyy}"))))
        assertEquals(listOf("rule", "03022001", "global", "ABC", "0012", "007"), PasswordCandidates.generate(profile, "BANK@example.com", "statement.pdf"))
        val fields = PasswordCandidates.fields(profile)
        assertEquals("Asha", fields["name4"])
        assertEquals("00123", fields["mobile_last5"])
        assertEquals("9000000123", fields["mobile"])
        assertTrue(PasswordCandidates.generate(null, "bank", "file").isEmpty())
    }
    @Test fun dobFormatsProduceSameCandidateAndInvalidDateIsSkipped() {
        listOf("03-02-2001", "03/02/2001", "2001-02-03", "03022001").forEach { value ->
            assertEquals(listOf("03022001"), PasswordCandidates.generate(PasswordProfile(fields = mapOf("dob" to value), templates = listOf("{dob_ddmmyyyy}")), "", ""))
        }
        assertTrue(PasswordCandidates.generate(PasswordProfile(fields = mapOf("dob" to "31-02-2001"), templates = listOf("{dob_ddmmyyyy}")), "", "").isEmpty())
    }
    @Test fun templatesStartEmptyAndGrowAsFieldsAreFilled() {
        assertTrue(PasswordProfile().templates.isEmpty())
        var t = PasswordCandidates.withTemplatesFor(emptyList(), setOf("pan"), "pan")
        assertEquals(listOf("{pan}", "{PAN}", "{pan_lower}", "{pan_title}"), t)
        t = PasswordCandidates.withTemplatesFor(t, setOf("pan", "dob"), "dob")
        assertTrue(t.containsAll(listOf("{dob_ddmmyyyy}", "{PAN}{dob_ddmmyyyy}", "{dob_ddmmyyyy}{PAN}", "{pan_lower}{dob_ddmm}", "{pan_title}{dob_yyyy}")))
        assertFalse("{PAN}{pan_lower}" in t)
        assertEquals(t, PasswordCandidates.withTemplatesFor(t, setOf("pan", "dob"), "dob"))
        assertTrue(t.indexOf("{dob_ddmmyyyy}") < t.indexOf("{PAN}{dob_ddmmyyyy}"))
        val cases = PasswordProfile(fields = mapOf("pan" to "aBcDe1234F", "dob" to "03-02-2001"), templates = t)
        val out = PasswordCandidates.generate(cases, "", "")
        assertTrue(out.containsAll(listOf("aBcDe1234F", "ABCDE1234F", "abcde1234f", "Abcde1234f", "ABCDE1234F03022001", "abcde1234f0302")))
        t = PasswordCandidates.withTemplatesFor(t, setOf("pan", "dob", "name"), "name")
        assertTrue(t.containsAll(listOf("{NAME4}", "{name4_lower}", "{name4_title}", "{NAME}", "{NAME4}{dob_ddmm}", "{PAN}{NAME4}")))
        assertFalse("{PAN}{name4_lower}" in t)
        assertEquals(listOf("{PAN}"), PasswordCandidates.withoutTemplatesFor(listOf("{PAN}", "{customKey}", "{CUSTOMKEY}x"), "customKey"))
    }
    @Test fun passwordCandidatesAreBounded() {
        assertEquals(PasswordCandidates.MAX_CANDIDATES, PasswordCandidates.generate(PasswordProfile(literals = (1..400).map(Int::toString)), "", "").size)
    }
    @Test fun endpointNormalizationAndSecretUrlRejection() {
        assertEquals("https://example.com/gateway/v1/messages", messagesEndpoint("https://example.com/gateway/v1/").toString())
        assertEquals("https://example.com/v1/messages", messagesEndpoint("https://example.com/v1/messages/").toString())
        assertThrows(IllegalArgumentException::class.java) { messagesEndpoint("http://example.com") }
        assertThrows(IllegalArgumentException::class.java) { messagesEndpoint("https://secret@example.com") }
        assertThrows(IllegalArgumentException::class.java) { messagesEndpoint("https://example.com/?key=secret") }
    }
    @Test fun responseCoverageUnknownAndDuplicateIds() {
        val json = """{"overview":"Overview","highlights":[],"emails":[{"id":1,"category":"Unknown","summary":"First","key_points":[],"amounts":[],"deadlines":[],"action_required":true},{"id":1,"category":"Financial","summary":"Duplicate"},{"id":999}]}"""
        val result = validateDigest(json, linkedSetOf(1, 2), setOf("Financial"))
        assertEquals(listOf(1, 2), result.emails.map { it.id })
        assertEquals("Uncategorized", result.emails.first().category)
        assertEquals("First", result.emails.first().summary)
        assertTrue(result.issues.map { it.code }.containsAll(listOf("UNKNOWN_CATEGORY", "UNKNOWN_ID", "DUPLICATE_ID", "MISSING_ENTRY")))
    }
    @Test fun modelJsonWrappedInFenceOrProseIsAccepted() {
        assertEquals("a", parseRoot("```json\n{\"overview\":\"a\"}\n```")["overview"]!!.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertEquals("a", parseRoot("Here is the digest: {\"overview\":\"a\"} Hope this helps.")["overview"]!!.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertThrows(AppFailure::class.java) { parseRoot("no json here") }
    }
    @Test fun repeatedActionEmailsCollapseIntoOneLine() {
        fun mail(id: Int, sender: String, subject: String) = ParsedMail(id, MailReference("a", "INBOX", 1, id.toLong(), "p$id"), sender, subject, 0, "")
        val source = listOf(mail(1, "aadhaar@uidai.gov.in", "Aadhaar XXXX 0569: Authentication  Successful"), mail(2, "alerts@bank.example", "UPI debit"),
            mail(3, "AADHAAR@uidai.gov.in", "Aadhaar XXXX 0569: Authentication Successful"), mail(4, "aadhaar@uidai.gov.in", "Aadhaar XXXX 0569: Authentication Successful"),
            mail(5, "other@example.invalid", "Not actionable"))
        val summary = SummaryResponse("o", emptyList(), source.map { SummaryEntry(it.id, "Financial", "s", action_required = it.id != 5) })
        assertEquals(listOf("Aadhaar XXXX 0569: Authentication Successful (3 emails)", "UPI debit"), actionLines(summary, source))
    }
    @Test fun lockedAttachmentWithoutProfileOffersPasswordShortcut() {
        val mail = ParsedMail(1, MailReference("a", "INBOX", 1, 1, "p1"), "s@example.invalid", "Statement", 0, "")
        val locked = attention(listOf(Issue("ATTACHMENT_ProtectedNoCandidates", "locked", 1)), listOf(mail))
        assertTrue(locked.needsPasswordProfile); assertFalse(locked.passwordsFailed)
        val wrong = attention(listOf(Issue("ATTACHMENT_PasswordNotFound", "wrong", 1)), listOf(mail))
        assertTrue(wrong.passwordsFailed); assertFalse(wrong.needsPasswordProfile)
    }
    @Test fun needsAttentionSeparatesProblemsFromCapNotices() {
        fun mail(id: Int, subject: String) = ParsedMail(id, MailReference("a", "INBOX", 1, id.toLong(), "p$id"), "s@example.invalid", subject, 0, "")
        val issues = listOf(
            Issue("BODY_TRUNCATED", "Email body content cap applied.", 1), Issue("BODY_TRUNCATED", "Email body content cap applied.", 2),
            Issue("ATTACHMENT_TRUNCATED", "trimmed", 2),
            Issue("ATTACHMENT_ProtectedNoCandidates", attachmentIssueText("statement.pdf", ExtractionStatus.ProtectedNoCandidates), 3),
            Issue("MISSING_ENTRY", "Model omitted a valid summary; placeholder included.", 1),
        )
        val result = attention(issues, listOf(mail(1, "Zerodha"), mail(2, "Bank"), mail(3, "Statement")))
        assertEquals(2, result.problems.size)
        assertTrue(result.problems.first().startsWith("\"Statement\": "))
        assertTrue(result.problems.first().contains("no password profile"))
        assertTrue(result.notice!!.contains("trimmed 2 emails"))
        assertTrue(result.summaryGaps)
        assertTrue(attention(listOf(Issue("BODY_TRUNCATED", "x", 1)), listOf(mail(1, "A"))).problems.isEmpty())
    }
    @Test fun promptTokensIncludeCacheReadsAndWrites() {
        val usage = parseRoot("""{"input_tokens":16,"cache_read_input_tokens":20000,"cache_creation_input_tokens":300}""")
        assertEquals(20316, promptTokens(usage))
        assertEquals(null, promptTokens(null))
    }
    @Test fun invalidBooleanAndStringIdProducePlaceholders() {
        val json = """{"overview":"ok","highlights":[],"emails":[{"id":1,"category":"Financial","summary":"x","key_points":[],"amounts":[],"deadlines":[],"action_required":"false"},{"id":"2"}]}"""
        val result = validateDigest(json, setOf(1, 2), setOf("Financial"))
        assertTrue(result.emails.all { it.category == "Uncategorized" && !it.action_required })
    }
    @Test fun incompleteAndErrorStreamsAreNotCommitted() {
        val parser = SseCollector()
        parser.line("data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":9}}}"); parser.line("")
        assertThrows(AppFailure::class.java) { parser.finish() }
        assertThrows(AppFailure::class.java) { parser.line("data: {\"type\":\"error\"}"); parser.line("") }
    }
    @Test fun sseIgnoresPingsAndPreservesEscapedBracesAndUnicode() {
        val parser = SseCollector()
        listOf(
            """{"type":"message_start","message":{"usage":{"input_tokens":7}}}""",
            """{"type":"ping"}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"brace } 😀"}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"{"}}""",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":5}}""",
            """{"type":"message_stop"}"""
        ).forEach { parser.line("data: $it"); parser.line("") }
        val result = parser.finish()
        assertEquals(7, result.input); assertEquals(5, result.output)
        assertEquals("brace } 😀{", result.text)
    }
    @Test fun llmPromptIncludesOnlyPublicInstructionsAndIntendedSourceContent() {
        val account = Account(email = "owner@example.com", name = "PRIVATE_PROFILE_NAME", credentialRef = "GMAIL_PASSWORD_SECRET", passwordProfileId = "PRIVATE_PAN_PROFILE")
        val llm = LlmProfile(keyRef = "LLM_API_KEY_SECRET")
        val snapshot = RunSnapshot(account, llm, Processing(), RunRequest(account.id))
        val mail = ParsedMail(1, MailReference(account.id, "INBOX", 1, 2, "provider"), "sender@example.invalid", "Subject", 0, "Untrusted literal {emails} and {categories}", listOf(AttachmentText("file.txt", "Intended attachment", ExtractionStatus.Ok)))
        val prompt = summaryUserPrompt(snapshot, listOf(mail))
        assertTrue(prompt.contains("Intended attachment"))
        assertTrue(prompt.contains("Untrusted literal {emails} and {categories}"))
        listOf("PRIVATE_PROFILE_NAME", "GMAIL_PASSWORD_SECRET", "PRIVATE_PAN_PROFILE", "LLM_API_KEY_SECRET").forEach { assertFalse(prompt.contains(it)) }
    }
    @Test fun renderingEscapesSourceAndModelAndDropsRawSourceFromHistory() {
        val account = Account(email = "a@example.com")
        val snapshot = RunSnapshot(account, LlmProfile(), Processing(), RunRequest(account.id))
        val ref = MailReference(account.id, "INBOX", 1, 2, "imap:INBOX:1:2")
        val mail = ParsedMail(1, ref, "<script>sender", "<img src=x onerror=1>", 0, "PRIVATE RAW BODY")
        val digest = DigestRenderer.render("run", snapshot, listOf(mail), SummaryResponse("<script>alert(1)</script>", emptyList(), listOf(SummaryEntry(1, "Financial", "& unsafe"))))
        assertFalse(digest.html.contains("<script>")); assertFalse(digest.html.contains("<img src=x"))
        assertTrue(digest.html.contains("&lt;img")); assertEquals("", digest.source.single().body)
        assertFalse(digest.text.contains("PRIVATE RAW BODY"))
        assertEquals("<run@gmail-summarizer.local>", digest.mimeId)
    }
    @Test fun dstGapOverlapAndNextDateAreCalendarBased() {
        val zone = ZoneId.of("America/New_York")
        assertEquals(Instant.parse("2026-03-08T07:30:00Z"), dailyInstant(LocalDate.parse("2026-03-08"), LocalTime.parse("02:30"), zone))
        assertEquals(Instant.parse("2026-11-01T05:30:00Z"), dailyInstant(LocalDate.parse("2026-11-01"), LocalTime.parse("01:30"), zone))
        val next = nextDaily(Instant.parse("2026-11-01T06:00:00Z"), LocalTime.parse("01:30"), zone)
        assertEquals(LocalDate.parse("2026-11-02"), next.atZone(zone).toLocalDate())
    }
    @Test fun traversalAndExternalEntitiesAreRejected() {
        listOf("../secret", "/root/a", "C:\\x", "nested/../../x").forEach { assertThrows(IllegalArgumentException::class.java) { safePath(it) } }
        assertThrows(Exception::class.java) { secureXml("<!DOCTYPE x [<!ENTITY e SYSTEM 'file:///etc/passwd'>]><x>&e;</x>".toByteArray()) }
        assertEquals("hello", secureXml("<w:p xmlns:w='test'><w:t>hello</w:t></w:p>".toByteArray()).trim())
    }
    @Test fun decodedBytesAndAggregateBudgetsAreEnforced() {
        assertThrows(AppFailure::class.java) { boundedRead(ByteArrayInputStream(ByteArray(20)), 10) }
        val budget = ExtractionBudget()
        assertTrue(budget.admit(25 * 1024 * 1024)); assertTrue(budget.admit(25 * 1024 * 1024)); assertFalse(budget.admit(1))
        assertThrows(AppFailure::class.java) { budget.check(101 * 1024 * 1024) }
    }
    @Test fun plainOfficeAndHtmlExtractionUseLocalAdapters() = runBlocking {
        val bytes = ByteArrayOutputStream().apply { ZipOutputStream(this).use { zip -> zip.putNextEntry(ZipEntry("word/document.xml")); zip.write("<w:p xmlns:w='test'><w:t>Invoice 0012</w:t></w:p>".toByteArray()); zip.closeEntry() } }.toByteArray()
        val extractor = LocalExtractor()
        val office = extractor.extract(AttachmentInput("invoice.docx", bytes, emptyList(), null), ExtractionBudget())
        assertEquals(ExtractionStatus.Ok, office.status); assertTrue(office.text.contains("Invoice 0012"))
        val html = extractor.extract(AttachmentInput("mail.html", "<script>bad()</script><p>Visible</p>".toByteArray(), emptyList(), 3), ExtractionBudget())
        assertEquals("Vis", html.text); assertTrue(html.truncated)
    }
}
