package dev.kaushik.gmailsummarizer.core.mail

import dev.kaushik.gmailsummarizer.core.model.GmailTab

/*
 * Gmail inbox tabs are searchable through Gmail's IMAP extension (X-GM-RAW). Kept free of Android and IMAP so the
 * query building and the decision logic are unit-tested. Checked on a real mailbox: a mail can be in two tabs
 * (Primary and Updates), and the OR query returns exactly the union.
 */

/** No filter: all five tabs chosen, or a mailbox other than INBOX (tabs only exist in INBOX). */
fun tabFilterApplies(mailbox: String, tabs: Set<GmailTab>): Boolean =
    mailbox.equals("INBOX", ignoreCase = true) && tabs.isNotEmpty() && tabs.size < GmailTab.entries.size

/** `(category:primary OR category:updates)` in a stable order, for the chosen tabs only. */
fun tabTerm(tabs: Set<GmailTab>): String {
    val chosen = GmailTab.entries.filter { it in tabs }
    require(chosen.isNotEmpty()) { "Choose at least one Gmail tab." }
    return if (chosen.size == 1) chosen.single().term else chosen.joinToString(" OR ", "(", ")") { it.term }
}

/** Mail Gmail has not put in any tab, which is included so nothing Gmail left unsorted is dropped. */
fun untabbedTerm(): String = GmailTab.entries.joinToString(" ") { "-" + it.term }

/** The full search sent to Gmail: the date window plus either the chosen tabs or the untabbed mail. */
fun tabSearchTerm(tabs: Set<GmailTab>, sinceDay: String): String = "after:$sinceDay (${tabTerm(tabs)} OR (${untabbedTerm()}))"

/**
 * Gmail does not report tabs in X-GM-LABELS over IMAP (checked on a real mailbox: no CATEGORY_* names), so each
 * mail's tabs come from one search per tab. Returns, per UID, its tabs in the enum's order.
 */
fun tabsByUid(perTab: Map<GmailTab, Set<Long>>): Map<Long, List<GmailTab>> {
    val result = mutableMapOf<Long, MutableList<GmailTab>>()
    for (tab in GmailTab.entries) for (uid in perTab[tab].orEmpty()) result.getOrPut(uid) { mutableListOf() } += tab
    return result
}
/** One line for the model, e.g. "Primary, Updates". Empty when Gmail put the mail in no tab. */
fun tabHint(tabs: List<GmailTab>): String = tabs.joinToString(", ") { it.label }
