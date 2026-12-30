package dev.kaushik.gmailsummarizer.background

import dev.kaushik.gmailsummarizer.core.model.Account
import dev.kaushik.gmailsummarizer.core.model.BacklogItem
import dev.kaushik.gmailsummarizer.core.model.Schedule
import dev.kaushik.gmailsummarizer.core.model.Stage
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/*
 * Rules for scheduled days that did not produce a digest. Kept free of Android and storage so they are unit-tested.
 *
 * A failed or missed day is saved as a BacklogItem. A "retry cycle" marks every owed day pending; each pending day is
 * then tried once, oldest first, one run at a time, so three missed days become three separate digests. A cycle starts:
 *  - after the account's own scheduled run goes fine, when "Retry on the next day" is on;
 *  - every N hours after a failure until the next scheduled run, when "Retry on the same day" is on;
 *  - when the user taps Run backlog now.
 */

/** Who is at fault decides how the user is told: Gmail setup -> notification; LLM -> notification and email. */
enum class FailureKind { Gmail, Llm, Other }

/** KEY_UNAVAILABLE is shared by the Gmail password and the LLM key, so it is not blamed on either. */
fun failureKind(code: String): FailureKind = when {
    code.startsWith("MAIL_") || code.startsWith("SMTP_") || code.startsWith("ACCOUNT_") -> FailureKind.Gmail
    code.startsWith("LLM_") -> FailureKind.Llm
    else -> FailureKind.Other
}

private val statusCode = Regex("^([A-Z][A-Z0-9_]+): ")
/** A failed run stores "CODE: message"; the few sentences written without a code are mapped to one. */
fun failureCode(status: String): String = statusCode.find(status)?.groupValues?.get(1) ?: when {
    status.startsWith("SMTP failed") -> "SMTP_REJECTED"
    status.startsWith("Processing stopped unexpectedly") -> "RUN_STALLED"
    status.startsWith("Processing stopped safely") -> "RUN_STOPPED"
    else -> "UNKNOWN"
}
fun failureReason(status: String): String = status.replace(statusCode, "")

/** Slots are "account:version:date:zone" or "backlog:account:date:id"; the day is the third field in both. */
fun slotDay(slot: String): String? = slot.split(":", limit = 4).getOrNull(2)?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }

/** Days a late slot skipped over: [scheduled, latest), oldest first, bounded so a long absence cannot queue unbounded work. */
fun missedDays(scheduled: LocalDate, latest: LocalDate, cap: Int = 7): List<LocalDate> {
    if (!scheduled.isBefore(latest)) return emptyList()
    return generateSequence(maxOf(scheduled, latest.minusDays(cap.toLong()))) { it.plusDays(1) }.takeWhile { it.isBefore(latest) }.toList()
}

/** Same-day retries repeat every [hours] and stop at the next scheduled run, which takes over. Null means no further retry. */
fun sameDayRetryDelay(now: Instant, hours: Int, nextDaily: Instant): Duration? {
    if (hours !in 1..23) return null
    val delay = Duration.ofHours(hours.toLong())
    return delay.takeIf { now.plus(it) < nextDaily }
}

/** Today's own run going fine starts a cycle over every owed day when "Retry on the next day" is on. */
fun startsNextDayCycle(schedule: Schedule, wasOwedDay: Boolean): Boolean = schedule.retryNextDay && !wasOwedDay

/** A day that has failed this many times stops being retried automatically; the user retries or skips it. */
const val MAX_BACKLOG_ATTEMPTS = 5
fun BacklogItem.stuck(): Boolean = failures >= MAX_BACKLOG_ATTEMPTS

/**
 * Scheduled days that left no trace: no run, no claim and no backlog entry, e.g. the app was force-stopped or the
 * phone was off. Only days after the schedule was switched on, at least [graceMinutes] past their slot (a slot worker
 * held back by Doze or the network constraint still gets its chance), newest [cap] days, oldest first.
 */
fun gapDays(now: Instant, since: Long, time: LocalTime, zone: ZoneId, known: Set<String>, graceMinutes: Long = 60, cap: Int = 7): List<LocalDate> {
    if (since <= 0) return emptyList()
    val today = now.atZone(zone).toLocalDate()
    val latest = if (now >= dailyInstant(today, time, zone)) today else today.minusDays(1)
    return generateSequence(latest.minusDays(cap - 1L)) { it.plusDays(1) }.takeWhile { !it.isAfter(latest) }
        .filter { day ->
            val slot = dailyInstant(day, time, zone)
            slot.toEpochMilli() > since && slot.plus(Duration.ofMinutes(graceMinutes)) <= now && day.toString() !in known
        }.toList()
}

/** Pending days in the order they run: oldest first. */
fun pendingInOrder(owed: List<BacklogItem>): List<BacklogItem> = owed.filter { it.pending }.sortedBy { it.date }

/** Same rule as the Resume button: reuse the saved digest or the paid-for source data when there is any. */
fun resumeStage(hasSavedDigest: Boolean, hasFreshSpool: Boolean): Stage = when {
    hasSavedDigest -> Stage.ReadyToSend
    hasFreshSpool -> Stage.Summarizing
    else -> Stage.Checking
}

/** A saved digest or old batches would fail the same way again, so these days start over with a fresh run. */
val FRESH_RUN_CODES = setOf("STALE_PREVIEW", "LLM_REQUEST_BUDGET", "RESERVED_COVERAGE")

/** Alert text never contains mail content: only the account, the day and the failure's own safe message. */
fun alertTitle(kind: FailureKind): String = when (kind) {
    FailureKind.Gmail -> "Gmail setup problem"
    FailureKind.Llm -> "Summary service (LLM) failed"
    FailureKind.Other -> "Scheduled digest failed"
}
fun alertBody(email: String, date: String, reason: String): String = "$email · $date: ${reason.trim().removeSuffix(".")}. The day is saved and will be retried."
fun stuckBody(email: String, date: String): String = "$email · $date failed $MAX_BACKLOG_ATTEMPTS times, so it is no longer retried automatically. Open the app to retry or skip it."
fun noticeSubject(date: String): String = "Gmail Summarizer: the digest for $date could not be made"
fun noticeBody(email: String, item: BacklogItem): String =
    "The scheduled digest for ${item.date} on $email was not made because the LLM step failed.\n\n" +
        "Reason: ${item.reason} (${item.code})\n\n" +
        "Your Gmail connection worked. The day is saved in the app's backlog and will be retried by your retry settings; " +
        "you can also open the app and tap Run backlog now.\n\nThis notice contains none of your mail."

/** How a failed day reaches the person: always a phone notification, and for LLM failures also an email. */
interface AlertSink {
    fun notify(account: Account, item: BacklogItem, kind: FailureKind)
    suspend fun email(account: Account, item: BacklogItem): Boolean
    /** A day failed [MAX_BACKLOG_ATTEMPTS] times and is no longer retried automatically. */
    fun stuck(account: Account, item: BacklogItem)
}
