package dev.kaushik.gmailsummarizer.core

import dev.kaushik.gmailsummarizer.background.*
import dev.kaushik.gmailsummarizer.core.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*

/** Backlog rules for failed scheduled days: which days are owed, in what order, who is told, and when it retries. */
class BacklogTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private fun item(date: String, pending: Boolean = false, code: String = "LLM_SERVER") = BacklogItem("a", date, zone.id, code, "reason", pending = pending)

    @Test fun gmailProblemsNotifyOnlyAndLlmProblemsAlsoEmail() {
        listOf("MAIL_AUTH", "MAIL_NETWORK", "MAIL_ID_CHANGED", "SMTP_NETWORK", "SMTP_REJECTED", "ACCOUNT_DISABLED").forEach { assertEquals(it, FailureKind.Gmail, failureKind(it)) }
        listOf("LLM_AUTH", "LLM_SERVER", "LLM_RATE", "LLM_STREAM", "LLM_JSON", "LLM_CONTEXT").forEach { assertEquals(it, FailureKind.Llm, failureKind(it)) }
        // Shared by the Gmail password and the LLM key, and failures that are neither: told, but not blamed on either.
        listOf("KEY_UNAVAILABLE", "RUN_STALLED", "RUN_STOPPED", "SOURCE_BUDGET", "UNKNOWN").forEach { assertEquals(it, FailureKind.Other, failureKind(it)) }
    }

    @Test fun failureCodeIsReadBackFromTheRunStatus() {
        assertEquals("LLM_AUTH", failureCode("LLM_AUTH: API key rejected or access denied."))
        assertEquals("API key rejected or access denied.", failureReason("LLM_AUTH: API key rejected or access denied."))
        assertEquals("SMTP_REJECTED", failureCode("SMTP failed before submission. Saved digest can be retried without another LLM request."))
        assertEquals("RUN_STALLED", failureCode("Processing stopped unexpectedly. Tap Resume to try again."))
        assertEquals("RUN_STOPPED", failureCode("Processing stopped safely. Check settings."))
        assertEquals("UNKNOWN", failureCode("Something new"))
    }

    @Test fun slotDayReadsBothScheduledAndBacklogSlots() {
        assertEquals("2026-12-27", slotDay("acc:ver:2026-12-27:Asia/Kolkata"))
        assertEquals("2026-12-27", slotDay("backlog:acc:2026-12-27:5f1c"))
        // Time zones with colons-free ids and UTC offsets with colons still parse: limit = 4 keeps the zone whole.
        assertEquals("2026-12-27", slotDay("acc:ver:2026-12-27:UTC+05:30"))
        assertNull(slotDay("not-a-slot"))
        assertNull(slotDay("acc:ver:yesterday:UTC"))
    }

    @Test fun threeMissedDaysAreOwedSeparatelyAndTodayStillRuns() {
        val days = missedDays(LocalDate.parse("2026-12-25"), LocalDate.parse("2026-12-28"))
        assertEquals(listOf("2026-12-25", "2026-12-26", "2026-12-27"), days.map { it.toString() })
        assertTrue(missedDays(LocalDate.parse("2026-12-28"), LocalDate.parse("2026-12-28")).isEmpty())
        // A month away does not queue thirty runs; only the last week is kept.
        assertEquals(7, missedDays(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-12-28")).size)
        assertEquals("2026-12-21", missedDays(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-12-28")).first().toString())
    }

    @Test fun eachOwedDayHasItsOwnMailWindowEndingAtThatDaysSlot() {
        val time = LocalTime.parse("21:00")
        val ends = listOf("2026-12-25", "2026-12-26", "2026-12-27").map { dailyInstant(LocalDate.parse(it), time, zone) }
        assertEquals(Instant.parse("2026-12-25T15:30:00Z"), ends[0])
        // Windows are 24 h apart: one digest per day, no overlap and no gap for the default 24 h lookback.
        assertEquals(listOf(Duration.ofHours(24), Duration.ofHours(24)), ends.zipWithNext { first, second -> Duration.between(first, second) })
        val snapshot = RunSnapshot(Account(email = "a@example.com"), LlmProfile(), Processing(), RunRequest("a", preview = false, slot = "backlog:a:2026-12-25:x", windowEnd = ends[0].toEpochMilli()), started = ends[2].toEpochMilli() + 86_400_000)
        assertEquals(ends[0].toEpochMilli(), snapshot.windowEnd)
        // Everything else keeps using the run's own start, exactly as before.
        assertEquals(1234L, RunSnapshot(Account(email = "a@example.com"), LlmProfile(), Processing(), RunRequest("a"), started = 1234L).windowEnd)
    }

    @Test fun aCycleRunsPendingDaysOldestFirstAndAFailingDayGoesToTheBack() {
        val owed = listOf(item("2026-12-27", pending = true), item("2026-12-25", pending = true), item("2026-12-26", pending = true), item("2026-12-20"))
        assertEquals(listOf("2026-12-25", "2026-12-26", "2026-12-27"), pendingInOrder(owed).map { it.date })
        // The 25th was started (no longer pending) and failed again: the 26th, still pending, is next. The 25th waits for the next cycle.
        val afterFirst = owed.map { if (it.date == "2026-12-25") it.copy(pending = false) else it }
        assertEquals("2026-12-26", pendingInOrder(afterFirst).first().date)
        assertTrue(pendingInOrder(listOf(item("2026-12-25"))).isEmpty())
        assertTrue(pendingInOrder(emptyList()).isEmpty())
    }

    @Test fun sameDayRetryRepeatsEveryNHoursUntilTheNextDailyRun() {
        val now = Instant.parse("2026-12-28T06:00:00Z")
        val next = Instant.parse("2026-12-28T15:30:00Z")
        assertEquals(Duration.ofHours(2), sameDayRetryDelay(now, 2, next))
        assertEquals(Duration.ofHours(9), sameDayRetryDelay(now, 9, next))
        // A retry that would land on or after the next daily run is left to that run.
        assertNull(sameDayRetryDelay(now, 10, next))
        assertNull(sameDayRetryDelay(now.plus(Duration.ofHours(8)), 2, next))
        // The setting allows 1 to 23 hours.
        assertEquals(Duration.ofHours(23), sameDayRetryDelay(now, 23, now.plus(Duration.ofDays(2))))
        assertNull(sameDayRetryDelay(now, 0, next))
        assertNull(sameDayRetryDelay(now, 24, now.plus(Duration.ofDays(2))))
    }

    @Test fun todaysGoodRunStartsTheOwedDaysOnlyWithNextDayRetry() {
        assertFalse(startsNextDayCycle(Schedule(), wasOwedDay = false))
        assertFalse(startsNextDayCycle(Schedule(retrySameDay = true), wasOwedDay = false))
        assertTrue(startsNextDayCycle(Schedule(retryNextDay = true), wasOwedDay = false))
        // An owed day that recovers is part of a cycle already running; it never starts a new one.
        assertFalse(startsNextDayCycle(Schedule(retryNextDay = true), wasOwedDay = true))
    }

    @Test fun resumeReusesWhatWasAlreadyPaidFor() {
        assertEquals(Stage.ReadyToSend, resumeStage(hasSavedDigest = true, hasFreshSpool = true))
        assertEquals(Stage.Summarizing, resumeStage(hasSavedDigest = false, hasFreshSpool = true))
        assertEquals(Stage.Checking, resumeStage(hasSavedDigest = false, hasFreshSpool = false))
        assertTrue("STALE_PREVIEW" in FRESH_RUN_CODES && "LLM_REQUEST_BUDGET" in FRESH_RUN_CODES)
    }

    @Test fun oldSavedRecordsStillDecodeWithRetryOffAndNoWindow() {
        val schedule = codec.decodeFromString<Schedule>("""{"enabled":true,"time":"21:00","zone":"","wifiOnly":false,"charging":false,"version":"v1"}""")
        assertFalse(schedule.retrySameDay); assertFalse(schedule.retryNextDay); assertEquals(2, schedule.retryHours)
        val request = codec.decodeFromString<RunRequest>("""{"accountId":"a","preview":false,"slot":"a:v1:2026-12-20:Asia/Kolkata"}""")
        assertNull(request.windowEnd)
        val item = codec.decodeFromString<BacklogItem>(codec.encodeToString(BacklogItem.serializer(), item("2026-12-27")))
        assertEquals("2026-12-27", item.date); assertFalse(item.pending); assertEquals("", item.alerted)
    }

    @Test fun alertAndNoticeTextCarryNoMailContent() {
        val owed = item("2026-12-27", code = "LLM_AUTH").copy(reason = "API key rejected or access denied.")
        assertEquals("Gmail setup problem", alertTitle(FailureKind.Gmail))
        assertTrue(alertTitle(FailureKind.Llm).contains("LLM"))
        val body = alertBody("me@example.com", owed.date, owed.reason)
        assertTrue(body.contains("2026-12-27") && body.contains("API key rejected") && body.contains("saved"))
        val notice = noticeBody("me@example.com", owed)
        assertTrue(notice.contains("LLM_AUTH") && notice.contains("Run backlog now") && notice.contains("Gmail connection worked"))
        assertTrue(noticeSubject(owed.date).contains("2026-12-27"))
    }

    @Test fun aDayStopsAutomaticRetryAfterFiveFailuresOnly() {
        assertFalse(item("2026-12-27").copy(failures = MAX_BACKLOG_ATTEMPTS - 1).stuck())
        assertTrue(item("2026-12-27").copy(failures = MAX_BACKLOG_ATTEMPTS).stuck())
    }

    @Test fun gapDaysAreOnlyDaysAfterTheScheduleWasSwitchedOnAndPastTheirSlot() {
        val time = LocalTime.parse("21:00")
        val since = dailyInstant(LocalDate.parse("2026-12-24"), time, zone).toEpochMilli() + 1
        // Friday evening, 22:30: the 27th's 21:00 slot is long past; the 28th has not come yet.
        val now = dailyInstant(LocalDate.parse("2026-12-27"), LocalTime.parse("22:30"), zone)
        assertEquals(listOf("2026-12-25", "2026-12-26", "2026-12-27"), gapDays(now, since, time, zone, known = emptySet()).map { it.toString() })
        // Days already claimed or in the backlog are not gaps.
        assertEquals(listOf("2026-12-26"), gapDays(now, since, time, zone, known = setOf("2026-12-25", "2026-12-27")).map { it.toString() })
        // Before the schedule was switched on, nothing is owed.
        assertTrue(gapDays(now, 0, time, zone, emptySet()).isEmpty())
        // Inside the grace period after a slot, a worker may still be on its way: not a gap yet.
        val justAfterSlot = dailyInstant(LocalDate.parse("2026-12-27"), time, zone).plus(Duration.ofMinutes(10))
        assertFalse(gapDays(justAfterSlot, since, time, zone, emptySet()).any { it.toString() == "2026-12-27" })
    }
}
