package dev.kaushik.gmailsummarizer.core

import dev.kaushik.gmailsummarizer.core.digest.*
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class DigestRendererTest {
    private val account = Account(email = "me@example.com")
    private fun snapshot(categories: List<Category> = defaultCategories()) =
        RunSnapshot(account, LlmProfile(), Processing(categories = categories), RunRequest(account.id), started = 1_800_000_000_000L, zone = "Asia/Kolkata")
    private fun mail(id: Int, subject: String = "Subject $id", sender: String = "s$id@example.invalid", name: String = "", attachments: List<AttachmentText> = emptyList(), issues: List<Issue> = emptyList()) =
        ParsedMail(id, MailReference(account.id, "INBOX", 1, id.toLong(), "p$id"), sender, subject, 0, "RAW BODY $id", attachments, issues, name)
    private fun entry(id: Int, category: String = "Financial", action: Boolean = false, points: List<String> = emptyList(), amounts: List<String> = emptyList(), deadlines: List<String> = emptyList()) =
        SummaryEntry(id, category, "Summary $id", points, amounts, deadlines, action)
    private fun render(source: List<ParsedMail>, entries: List<SummaryEntry>, overview: String = "Overview text", highlights: List<String> = emptyList(), categories: List<Category> = defaultCategories()) =
        DigestRenderer.render("run", snapshot(categories), source, SummaryResponse(overview, highlights, entries))

    @Test fun emptySectionsAreOmitted() {
        val digest = render(listOf(mail(1)), listOf(entry(1)))
        assertFalse(digest.html.contains("Action required")); assertFalse(digest.html.contains("Needs attention")); assertFalse(digest.html.contains(">Highlights<"))
        assertFalse(digest.text.contains("ACTION REQUIRED")); assertFalse(digest.text.contains("NEEDS ATTENTION")); assertFalse(digest.text.contains("HIGHLIGHTS"))
        assertFalse(digest.html.contains("Amounts")); assertFalse(digest.html.contains("Deadlines"))
        assertFalse(digest.html.contains("Educational"))
        assertTrue(digest.html.contains(">Financial<"))
    }

    @Test fun countersAndCategoryCountsAreCorrect() {
        val source = listOf(mail(1), mail(2), mail(3, attachments = listOf(AttachmentText("a.pdf", status = ExtractionStatus.PasswordNotFound)),
            issues = listOf(Issue("ATTACHMENT_PasswordNotFound", attachmentIssueText("a.pdf", ExtractionStatus.PasswordNotFound), 3))))
        val digest = render(source, listOf(entry(1, action = true), entry(2, "Educational"), entry(3)))
        assertTrue(digest.text.contains("3 emails · 1 needs action · 1 needs attention"))
        assertTrue(digest.text.contains("FINANCIAL (2 emails)")); assertTrue(digest.text.contains("EDUCATIONAL (1 email)"))
        assertTrue(digest.html.contains("2 emails")); assertTrue(digest.html.contains("1 email<"))
        assertTrue(digest.subject.endsWith("1 issue(s))"))
        assertTrue(digest.html.contains("Action required (1)")); assertTrue(digest.html.contains("Needs attention (1)"))
    }

    @Test fun actionItemsKeepSenderCategoryAndFoldRepeats() {
        val source = listOf(mail(1, "OTP", "bank@example.invalid", "Bank"), mail(2, "OTP", "BANK@example.invalid", "Bank"), mail(3, "Other", "o@example.invalid"))
        val summary = SummaryResponse("o", emptyList(), listOf(entry(1, action = true), entry(2, action = true), entry(3, "Personal / Action Required", action = true)))
        val items = actionItems(summary, source)
        assertEquals(2, items.size)
        assertEquals(ActionItem("OTP", 2, "bank@example.invalid", "Bank", "Financial"), items[0])
        assertEquals(listOf("OTP (2 emails)", "Other"), actionLines(summary, source))
        val html = DigestRenderer.render("run", snapshot(), source, summary).html
        assertTrue(html.contains("OTP</strong> (2 emails)")); assertTrue(html.contains("Bank &lt;bank@example.invalid&gt;"))
    }

    @Test fun everythingDynamicIsEscaped() {
        val evil = "<script>alert(1)</script>\"'&<img src=x onerror=1>"
        val source = listOf(mail(1, subject = evil, sender = "a@example.invalid", name = evil, attachments = listOf(AttachmentText(evil + ".pdf", status = ExtractionStatus.Corrupt))))
        val digest = DigestRenderer.render("run", snapshot(), source, SummaryResponse(evil, listOf(evil), listOf(entry(1, "Financial", true, listOf(evil), listOf(evil), listOf(evil)).copy(summary = evil))))
        assertFalse(digest.html.contains("<script>")); assertFalse(digest.html.contains("<img src=x")); assertFalse(digest.html.contains("onerror=1>"))
        assertTrue(digest.html.contains("&lt;script&gt;"))
        assertFalse(digest.html.contains("RAW BODY")); assertFalse(digest.text.contains("RAW BODY"))
    }

    @Test fun senderNameRules() {
        assertEquals("HDFC Bank", cleanSenderName("  \"HDFC Bank\" ", "alerts@hdfcbank.bank.in"))
        assertEquals("", cleanSenderName(null, "a@b.example"))
        assertEquals("", cleanSenderName("a@b.example", "a@b.example"))
        assertEquals("", cleanSenderName("support@bank.com", "evil@example.com"))
        assertEquals("", cleanSenderName("Pay <x>", "a@b.example"))
        assertEquals("A B", cleanSenderName("A\r\nB\u202E", "a@b.example"))
        assertEquals(80, cleanSenderName("x".repeat(200), "a@b.example").length)
        val with = render(listOf(mail(1, sender = "alerts@hdfcbank.bank.in", name = "HDFC Bank")), listOf(entry(1)))
        assertTrue(with.text.contains("HDFC Bank <alerts@hdfcbank.bank.in>"))
        assertTrue(with.html.contains("HDFC Bank &lt;<a class=\"gr\" href=\"mailto:alerts@hdfcbank.bank.in\""))
        val without = render(listOf(mail(1, sender = "alerts@hdfcbank.bank.in")), listOf(entry(1)))
        assertTrue(without.text.contains("alerts@hdfcbank.bank.in")); assertFalse(without.text.contains("<alerts@"))
    }

    @Test fun mailtoLinkOnlyForPlainAddresses() {
        val odd = render(listOf(mail(1, sender = "\"><script>@example.invalid")), listOf(entry(1)))
        assertFalse(odd.html.contains("mailto:\"><")); assertFalse(odd.html.contains("<script>"))
        assertFalse(odd.html.contains("href=\"mailto:&quot;"))
        val plain = render(listOf(mail(1, sender = "a.b+c@sub.example.invalid")), listOf(entry(1)))
        assertTrue(plain.html.contains("href=\"mailto:a.b+c@sub.example.invalid\""))
        assertEquals(setOf("mailto"), Regex("href=\"([a-z]+):").findAll(plain.html).map { it.groupValues[1] }.toSet())
        assertFalse(plain.html.contains("http://")); assertFalse(plain.html.contains("https://")); assertFalse(plain.html.contains("<img")); assertFalse(plain.html.contains("<script"))
    }

    @Test fun attachmentLinesShowOnlyProblemsAndMatchStatus() {
        val statuses = ExtractionStatus.values().toList()
        val expected = mapOf(
            ExtractionStatus.ProtectedNoCandidates to "no password profile is set", ExtractionStatus.PasswordNotFound to "none of your saved passwords worked",
            ExtractionStatus.UnsupportedEncryption to "encryption", ExtractionStatus.TooLarge to "size cap", ExtractionStatus.BudgetExceeded to "budget", ExtractionStatus.TimedOut to "too long",
            ExtractionStatus.Corrupt to "damaged", ExtractionStatus.Empty to "no readable text", ExtractionStatus.UnsupportedType to "not supported")
        statuses.forEach { status ->
            val digest = render(listOf(mail(1, attachments = listOf(AttachmentText("file.pdf", status = status)))), listOf(entry(1)))
            if (status == ExtractionStatus.Ok) { assertFalse(digest.html.contains("Attachment:")); assertFalse(digest.text.contains("Attachment:")) }
            else {
                assertTrue("$status html", digest.html.contains("<strong>Attachment:</strong> file.pdf."))
                assertTrue("$status text", digest.text.contains("Attachment: file.pdf."))
                assertTrue("$status reason", digest.text.contains(expected.getValue(status)))
            }
        }
    }

    @Test fun attachmentLinesAreCappedAndNamesCut() {
        val many = (1..6).map { AttachmentText("f$it.pdf", status = ExtractionStatus.PasswordNotFound) } + AttachmentText("fine.pdf", status = ExtractionStatus.Ok)
        val digest = render(listOf(mail(1, attachments = many + AttachmentText("n".repeat(200) + ".pdf", status = ExtractionStatus.Corrupt))), listOf(entry(1)))
        assertEquals(3, Regex("Attachment: ").findAll(digest.text).count())
        assertTrue(digest.text.contains("and 4 more attachments not read"))
        assertFalse(digest.text.contains("fine.pdf"))
        val one = render(listOf(mail(1, attachments = listOf(AttachmentText("n".repeat(200) + ".pdf", status = ExtractionStatus.Corrupt)))), listOf(entry(1)))
        assertFalse(one.text.contains("n".repeat(61)))
    }

    @Test fun amountsAndDeadlinesBoxesFollowTheData() {
        val both = render(listOf(mail(1)), listOf(entry(1, amounts = listOf("Rs 5"), deadlines = listOf("19 Dec")))).html
        assertEquals(2, Regex("class=\"st\"").findAll(both).count()); assertTrue(both.contains("width=\"50%\""))
        val one = render(listOf(mail(1)), listOf(entry(1, amounts = listOf("Rs 5")))).html
        assertEquals(1, Regex("class=\"st\"").findAll(one).count()); assertTrue(one.contains("Amounts")); assertFalse(one.contains("Deadlines"))
        val compact = render(listOf(mail(1)), listOf(entry(1, "Promotions / Updates", amounts = listOf("Rs 5"), points = listOf("hidden point"))), categories = defaultCategories()).html
        assertFalse(compact.contains("hidden point")); assertTrue(compact.contains("Amounts: Rs 5")); assertFalse(compact.contains("class=\"st\""))
    }

    @Test fun actionPillAndUncategorizedOrder() {
        val digest = render(listOf(mail(1), mail(2), mail(3)), listOf(entry(1, "Weird"), entry(2, action = true), entry(3)))
        assertTrue(digest.html.contains(">ACTION</span>"))
        assertTrue(digest.text.indexOf("[ACTION] Subject 2") < digest.text.indexOf("Subject 3"))
        assertTrue(digest.text.indexOf("FINANCIAL") < digest.text.indexOf("WEIRD").takeIf { it >= 0 }.let { it ?: Int.MAX_VALUE })
        val uncategorized = render(listOf(mail(1)), listOf(entry(1, "Uncategorized")))
        assertTrue(uncategorized.html.contains(">Uncategorized<"))
    }

    @Test fun noSubjectAndLongContentAreHandled() {
        val digest = render(listOf(mail(1, subject = "  ")), listOf(entry(1)), overview = "word ".repeat(80) + "https://example.invalid/" + "x".repeat(300))
        assertTrue(digest.html.contains("(no subject)")); assertTrue(digest.text.contains("(no subject)"))
        assertTrue(digest.html.contains("overflow-wrap:anywhere"))
    }

    @Test fun plainTextIsWrappedAtSeventyEightColumns() {
        val long = "alpha beta gamma ".repeat(40)
        val digest = render(listOf(mail(1, subject = long)), listOf(entry(1, points = listOf(long), amounts = listOf(long), deadlines = listOf(long))), overview = long, highlights = listOf(long))
        digest.text.lines().forEach { assertTrue("line too long: ${it.length}", it.length <= 78) }
        assertTrue(digest.text.indexOf("OVERVIEW") < digest.text.indexOf("HIGHLIGHTS"))
        assertTrue(digest.text.indexOf("HIGHLIGHTS") < digest.text.indexOf("FINANCIAL"))
        assertTrue(digest.text.trimEnd().replace(Regex("\\s+"), " ").endsWith("Review original emails for full details."))
        assertEquals("  • ab cd", wrapText("ab\n\ncd", "  • ", "    "))
        val wrapped = wrapText("word ".repeat(30), "  • ", "    ").lines()
        assertTrue(wrapped.size > 1); assertTrue(wrapped.first().startsWith("  • word")); assertTrue(wrapped.drop(1).all { it.startsWith("    word") })
    }

    @Test fun wrapKeepsOverlongWordsWhole() {
        val word = "u".repeat(120)
        assertEquals("x\n$word", wrapText("x $word", ""))
        assertEquals("", wrapText("   "))
    }

    @Test fun capNoticeMovesToTheFooter() {
        val source = listOf(mail(1, issues = listOf(Issue("BODY_TRUNCATED", "Email body content cap applied.", 1))))
        val digest = render(source, listOf(entry(1)))
        assertTrue(digest.html.indexOf("Content caps trimmed 1 email") > digest.html.indexOf("Subject 1"))
        assertTrue(digest.text.indexOf("Content caps trimmed 1 email") > digest.text.indexOf("Subject 1"))
        assertFalse(digest.html.contains("Needs attention")); assertFalse(digest.subject.contains("issue"))
        assertTrue(digest.html.contains("Generated on device using your configured LLM. Review original emails for full details."))
    }

    @Test fun headerShowsZoneWindowAndPreviewText() {
        val digest = render(listOf(mail(1)), listOf(entry(1)))
        assertTrue(digest.text.contains("IST")); assertTrue(digest.text.contains("last 24 hours"))
        assertTrue(digest.html.contains("display:none") && digest.html.contains("1 email · 0 need action"))
        assertTrue(digest.html.contains("lang=\"en\"")); assertTrue(digest.html.contains("role=\"presentation\"")); assertTrue(digest.html.contains("color-scheme"))
        assertTrue(digest.html.contains("page-break-inside:avoid"))
    }

    @Test fun fiftyEmailDigestStaysUnderGmailClippingLimit() {
        val source = (1..50).map { mail(it, subject = "A reasonably long subject line for email number $it", sender = "sender$it@example.invalid", name = "Sender Name $it", attachments = listOf(AttachmentText("statement$it.pdf", status = ExtractionStatus.PasswordNotFound))) }
        val entries = source.map { entry(it.id, listOf("Financial", "Educational", "Personal / Action Required", "Promotions / Updates")[it.id % 4], it.id % 5 == 0, listOf("point one is a sentence", "point two is a sentence", "point three", "point four"),
            listOf("Rs 1,234.00 debited"), listOf("19 Dec 2026")).copy(summary = "A two sentence summary that keeps the exact amounts and dates. It runs to a normal length for the model output.") }
        val digest = render(source, entries, overview = "o ".repeat(150), highlights = List(6) { "A highlight sentence $it" })
        assertTrue("html is ${digest.html.length} bytes", digest.html.toByteArray().size < 90 * 1024)
    }

    @Test fun paletteContrastMeetsAA() {
        DigestPalette.pairs.forEach { (name, fg, bg) -> assertTrue("$name $fg on $bg = ${DigestPalette.contrast(fg, bg)}", DigestPalette.contrast(fg, bg) >= 4.5) }
    }

    @Test fun oldPayloadsWithoutSenderNameStillDecode() {
        val json = Json { ignoreUnknownKeys = true }
        val old = """{"id":1,"reference":{"accountId":"a","mailbox":"INBOX","uidValidity":1,"uid":1,"providerId":"p"},"sender":"s@example.invalid","subject":"S","date":0,"body":""}"""
        assertEquals("", json.decodeFromString(ParsedMail.serializer(), old).senderName)
        val header = """{"reference":{"accountId":"a","mailbox":"INBOX","uidValidity":1,"uid":1,"providerId":"p"},"sender":"s@example.invalid","subject":"S","date":0,"ownDigest":false}"""
        assertEquals("", json.decodeFromString(MailHeader.serializer(), header).senderName)
    }

    @Test fun catchUpDigestsAreLabelledAndKeepTheDigestPrefix() {
        val base = snapshot(defaultCategories())
        val normal = DigestRenderer.render("run", base, listOf(mail(1)), SummaryResponse("o", emptyList(), listOf(entry(1))))
        assertFalse(normal.subject.contains("catch-up")); assertFalse(normal.text.contains("catch-up"))
        val owed = base.copy(request = base.request.copy(slot = "backlog:a:2026-12-27:x", windowEnd = 1_800_000_000_000L))
        val catchUp = DigestRenderer.render("run", owed, listOf(mail(1)), SummaryResponse("o", emptyList(), listOf(entry(1))))
        assertTrue(catchUp.subject.contains("catch-up, 1 emails"))
        // The inbox reader recognises its own digests by this prefix; a label must never break that.
        assertTrue(catchUp.subject.startsWith("Gmail Digest - "))
        assertTrue(catchUp.text.contains("catch-up for a missed day")); assertTrue(catchUp.html.contains("catch-up for a missed day"))
    }
}
