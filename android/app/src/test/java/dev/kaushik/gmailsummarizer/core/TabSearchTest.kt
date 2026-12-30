package dev.kaushik.gmailsummarizer.core

import dev.kaushik.gmailsummarizer.core.digest.attention
import dev.kaushik.gmailsummarizer.core.llm.summaryUserPrompt
import dev.kaushik.gmailsummarizer.core.mail.*
import dev.kaushik.gmailsummarizer.core.model.*
import org.junit.Assert.*
import org.junit.Test

/** Gmail tab selection per account: defaults, query building, per-mail tabs and the model hint. */
class TabSearchTest {
    private val all = GmailTab.entries.toSet()

    @Test fun newAndOldAccountsReadEveryTab() {
        assertEquals(all, Account(email = "a@example.com").tabs)
        // An account saved before this feature has no "tabs" field and must keep reading everything.
        val old = codec.decodeFromString<Account>("""{"id":"x","email":"a@example.com","credentialRef":"c"}""")
        assertEquals(all, old.tabs)
        val chosen = Account(email = "a@example.com", tabs = setOf(GmailTab.Primary, GmailTab.Updates))
        assertEquals(chosen.tabs, codec.decodeFromString<Account>(codec.encodeToString(Account.serializer(), chosen)).tabs)
    }

    @Test fun theFilterOnlyAppliesToInboxWithAPartialChoice() {
        assertFalse(tabFilterApplies("INBOX", all))
        assertTrue(tabFilterApplies("INBOX", setOf(GmailTab.Primary)))
        assertTrue(tabFilterApplies("inbox", setOf(GmailTab.Primary, GmailTab.Updates)))
        // Tabs do not exist outside INBOX; another mailbox is read in full.
        assertFalse(tabFilterApplies("[Gmail]/All Mail", setOf(GmailTab.Primary)))
        assertFalse(tabFilterApplies("INBOX", emptySet()))
    }

    @Test fun queriesUseGmailsCategoryTermsAndIncludeUntabbedMail() {
        assertEquals("category:primary", tabTerm(setOf(GmailTab.Primary)))
        // Stable order whatever order the set came in.
        assertEquals("(category:primary OR category:updates)", tabTerm(setOf(GmailTab.Updates, GmailTab.Primary)))
        assertEquals("-category:primary -category:social -category:promotions -category:updates -category:forums", untabbedTerm())
        assertEquals("after:2026/12/29 (category:social OR (-category:primary -category:social -category:promotions -category:updates -category:forums))",
            tabSearchTerm(setOf(GmailTab.Social), "2026/12/29"))
        assertThrows(IllegalArgumentException::class.java) { tabTerm(emptySet()) }
        // The quote character would break the IMAP command; no term contains one.
        assertTrue(GmailTab.entries.none { '"' in it.term })
    }

    @Test fun aMailCanBeInTwoTabsAndKeepsBoth() {
        val byUid = tabsByUid(mapOf(GmailTab.Primary to setOf(1L, 2L), GmailTab.Updates to setOf(2L, 3L), GmailTab.Promotions to setOf(4L)))
        assertEquals(listOf(GmailTab.Primary), byUid[1L])
        // Seen on the real mailbox: Primary and Updates overlap. Both are kept, in a stable order.
        assertEquals(listOf(GmailTab.Primary, GmailTab.Updates), byUid[2L])
        assertEquals(listOf(GmailTab.Updates), byUid[3L])
        assertNull(byUid[5L])
        assertEquals("Primary, Updates", tabHint(byUid.getValue(2L)))
        assertEquals("", tabHint(emptyList()))
    }

    @Test fun theModelSeesOnlyTheTabNameAndNothingWhenThereIsNoTab() {
        val account = Account(email = "a@example.com")
        val snapshot = RunSnapshot(account, LlmProfile(), Processing(), RunRequest(account.id), started = 1_800_000_000_000L, zone = "UTC")
        val ref = MailReference(account.id, "INBOX", 1, 1, "p1")
        val tabbed = ParsedMail(1, ref, "s@example.invalid", "Sale", 0, "body", tabs = listOf(GmailTab.Promotions))
        val plain = ParsedMail(2, ref.copy(uid = 2, providerId = "p2"), "t@example.invalid", "Hi", 0, "body")
        val prompt = summaryUserPrompt(snapshot, listOf(tabbed, plain))
        assertTrue(prompt.contains("ID: 1\nSender: s@example.invalid\nSubject: Sale\nUTC date: 1970-01-01T00:00:00Z\nGmail tab: Promotions\nBody:\nbody"))
        assertTrue(prompt.contains("ID: 2\nSender: t@example.invalid\nSubject: Hi\nUTC date: 1970-01-01T00:00:00Z\nBody:\nbody"))
        assertEquals(1, Regex("Gmail tab:").findAll(prompt).count())
    }

    @Test fun aSkippedFilterIsANoticeNotAProblem() {
        val ref = MailReference("a", "INBOX", 1, 1, "p1")
        val mail = ParsedMail(1, ref, "s@example.invalid", "Hi", 0, "body", issues = listOf(Issue("TAB_FILTER_SKIPPED", "Gmail tab filter not applied on this run.")))
        val result = attention(mail.issues, listOf(mail))
        assertTrue(result.problems.isEmpty())
        assertTrue(result.notice!!.contains("tab filter not applied"))
    }
}
