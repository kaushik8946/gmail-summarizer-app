package dev.kaushik.gmailsummarizer.core.digest

import dev.kaushik.gmailsummarizer.core.model.*

/** Content-cap trimming is expected behaviour, not a problem; it is summarised in one line instead of one item per email. */
val NOTICE_CODES = setOf("BODY_TRUNCATED", "ATTACHMENT_TRUNCATED", "EMAIL_CAP", "TAB_FILTER_SKIPPED")
private val SUMMARY_GAP_CODES = setOf("MISSING_ENTRY", "INVALID_ENTRY")

fun attachmentIssueText(filename: String, status: ExtractionStatus): String {
    val name = "\"${filename.take(120)}\""
    return when (status) {
        ExtractionStatus.ProtectedNoCandidates -> "Attachment $name is password-protected and no password profile is set for this account. Add one in Settings to read it."
        ExtractionStatus.PasswordNotFound -> "Attachment $name is password-protected and none of the profile's passwords opened it."
        ExtractionStatus.UnsupportedEncryption -> "Attachment $name uses an encryption method the app cannot open."
        ExtractionStatus.TooLarge -> "Attachment $name is larger than the attachment size cap and was skipped."
        ExtractionStatus.BudgetExceeded -> "Attachment $name was skipped: the run's attachment budget was used up."
        ExtractionStatus.TimedOut -> "Attachment $name took too long to read and was skipped."
        ExtractionStatus.Corrupt -> "Attachment $name appears damaged and could not be read."
        ExtractionStatus.Empty -> "Attachment $name contained no readable text."
        ExtractionStatus.UnsupportedType -> "Attachment $name is a file type the app cannot read."
        ExtractionStatus.Ok -> "Attachment $name was read."
    }
}

/** [needsPasswordProfile]: an attachment was locked and no password profile was available to try. */
data class Attention(val problems: List<String>, val notice: String?, val summaryGaps: Boolean, val needsPasswordProfile: Boolean = false, val passwordsFailed: Boolean = false) {
    val isEmpty get() = problems.isEmpty() && notice == null
}

fun attention(issues: List<Issue>, source: List<ParsedMail>): Attention {
    val subjects = source.associate { it.id to it.subject.ifBlank { "(no subject)" }.take(80) }
    fun label(issue: Issue) = issue.sourceId?.let { subjects[it] }?.let { "\"$it\": " }.orEmpty()
    val (notices, problems) = issues.partition { it.code in NOTICE_CODES }
    val trimmed = notices.filter { it.code != "EMAIL_CAP" && it.code != "TAB_FILTER_SKIPPED" }.mapNotNull { it.sourceId }.distinct().size
    val notice = listOfNotNull(
        if (trimmed > 0) "Content caps trimmed $trimmed email${if (trimmed == 1) "" else "s"}; summaries cover the kept text. Raise the caps in Settings for fuller summaries." else null,
        notices.firstOrNull { it.code == "EMAIL_CAP" }?.detail,
        notices.firstOrNull { it.code == "TAB_FILTER_SKIPPED" }?.detail,
    ).joinToString(" ").ifBlank { null }
    return Attention(problems.map { label(it) + it.detail }.distinct(), notice, problems.any { it.code in SUMMARY_GAP_CODES },
        needsPasswordProfile = problems.any { it.code == "ATTACHMENT_${ExtractionStatus.ProtectedNoCandidates}" },
        passwordsFailed = problems.any { it.code == "ATTACHMENT_${ExtractionStatus.PasswordNotFound}" })
}

/** One "Action required" entry; [count] > 1 when identical alerts from one sender were folded together. */
data class ActionItem(val subject: String, val count: Int, val sender: String, val senderName: String, val category: String)

/**
 * "Action required" items, with repeats from one sender and subject (e.g. three identical OTP alerts) folded
 * into a single item with a count. Order follows the first occurrence.
 */
fun actionItems(summary: SummaryResponse, source: List<ParsedMail>): List<ActionItem> {
    val byId = source.associateBy { it.id }
    return summary.emails.filter { it.action_required }
        .map { it to byId[it.id] }
        .groupBy { (_, mail) -> (mail?.sender.orEmpty().lowercase() to mail?.subject.orEmpty().trim().replace(Regex("\\s+"), " ").lowercase()) }
        .values.map { group ->
            val (entry, mail) = group.first()
            ActionItem(mail?.subject.orEmpty().trim().replace(Regex("\\s+"), " ").ifBlank { "(no subject)" }, group.size, mail?.sender.orEmpty(), mail?.senderName.orEmpty(), entry.category)
        }
}

fun actionLines(summary: SummaryResponse, source: List<ParsedMail>): List<String> =
    actionItems(summary, source).map { if (it.count > 1) "${it.subject} (${it.count} emails)" else it.subject }
