package dev.kaushik.gmailsummarizer

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kaushik.gmailsummarizer.background.*
import dev.kaushik.gmailsummarizer.core.data.*
import dev.kaushik.gmailsummarizer.core.domain.*
import dev.kaushik.gmailsummarizer.core.model.*
import dev.kaushik.gmailsummarizer.core.security.Vault
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

/**
 * Synthetic data only: fake mail, fake LLM, in-memory database. Drives the real Scheduler and RunCoordinator through
 * three failed days and a good fourth, and checks that each day becomes its own digest with its own window.
 */
@RunWith(AndroidJUnit4::class) class BacklogFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val repo = Repository(database, Vault())
    private val scheduler = Scheduler(context, repo)
    @After fun close() { database.close() }

    private val zone = ZoneId.of("Asia/Kolkata")
    private val account = Account(email = "synthetic@example.com", llmId = "llm", schedule = Schedule(enabled = true, time = "21:00", zone = zone.id, retryNextDay = true))
    private var llmFailure: AppFailure? = null
    private val windows = mutableListOf<Pair<Long, Long>>()
    private val sent = mutableListOf<DigestPayload>()
    private val notices = mutableListOf<String>()

    private val mail = object : MailSource {
        override suspend fun testRead(accountId: AccountId) = ConnectionCheck("Read", true, "ok")
        override suspend fun listCandidates(account: Account, since: Long, until: Long): List<MailHeader> {
            windows += since to until
            val ref = MailReference(account.id, account.mailbox, 1, until / 1000, "msg-$until")
            return listOf(MailHeader(ref, "someone@example.com", "Mail before ${until / 1000}", until - 1000, false))
        }
        override suspend fun readMessage(account: Account, header: MailHeader, id: Int, settings: Processing, passwords: PasswordProfile?, budget: ExtractionBudget) = error("batched reads only")
        override suspend fun readMessages(account: Account, items: List<Pair<Int, MailHeader>>, settings: Processing, passwords: PasswordProfile?, budget: () -> ExtractionBudget) =
            items.map { (id, h) -> Result.success(ParsedMail(id, h.reference, h.sender, h.subject, h.date, "body", senderName = "Someone")) }
        override suspend fun listMailboxes(accountId: AccountId) = emptyList<String>()
        override suspend fun findSent(account: Account, mimeId: String) = false
    }
    private val delivery = object : DigestDelivery {
        override suspend fun testSend(accountId: AccountId) = ConnectionCheck("Send", true, "ok")
        override suspend fun send(account: Account, digest: DigestPayload): DeliveryOutcome { sent += digest; return DeliveryOutcome.Accepted }
        override suspend fun sendNotice(account: Account, subject: String, text: String): Boolean { notices += subject; return true }
    }
    private val llm = object : LlmGateway {
        override suspend fun test(profileId: LlmProfileId) = ConnectionCheck("LLM", true, "ok")
        override suspend fun testConfiguration(profile: LlmProfile, apiKey: String?) = llmFailure?.let { throw it } ?: ConnectionCheck("LLM", true, "ok")
        override suspend fun summarize(snapshot: RunSnapshot, emails: List<ParsedMail>) = llmFailure?.let { throw it }
            ?: SummaryResponse("Overview", listOf("Highlight"), emails.map { SummaryEntry(it.id, "Personal / Action Required", "Summary of ${it.subject}") })
        override suspend fun merge(snapshot: RunSnapshot, parts: List<SummaryResponse>) = OverviewAndHighlights("Overview", emptyList())
    }
    private val alerts = mutableListOf<Pair<String, FailureKind>>()
    private val stuckAlerts = mutableListOf<String>()
    private val sink = object : AlertSink {
        override fun notify(account: Account, item: BacklogItem, kind: FailureKind) { alerts += item.date to kind }
        override fun stuck(account: Account, item: BacklogItem) { stuckAlerts += item.date }
        override suspend fun email(account: Account, item: BacklogItem): Boolean = delivery.sendNotice(account, noticeSubject(item.date), noticeBody(account.email, item))
    }
    private val coordinator get() = RunCoordinator(repo, mail, delivery, llm)

    private suspend fun seed() {
        repo.put(account.id, "account", account)
        repo.put("llm", "llm", LlmProfile(id = "llm"))
    }
    /** What the worker does: step until the run stops, then settle it. */
    private suspend fun drive(runId: String) {
        val owner = "test-$runId"
        check(repo.claim(owner))
        try {
            var more = true
            while (more) {
                try { more = coordinator.step(runId) }
                catch (failure: AppFailure) {
                    repo.stage(runId, Stage.NeedsAttention, "${failure.code}: ${failure.safeMessage}")
                    more = false
                }
            }
        } finally { repo.dao.releaseLease(owner) }
        val row = repo.dao.run(runId)!!
        when (Stage.valueOf(row.stage)) {
            Stage.Sent, Stage.NoNewMail -> scheduler.onScheduledSuccess(runId)
            Stage.NeedsAttention -> scheduler.onScheduledFailure(runId, failureCode(row.status), failureReason(row.status), sink)
            else -> Unit
        }
    }
    /** The worker chain: whatever run the scheduler started last is stepped until it settles, until nothing is left. */
    private suspend fun driveUntilIdle() {
        var guard = 0
        while (guard++ < 10) {
            val next = repo.dao.runs().filter { Stage.valueOf(it.stage) !in terminalStages }.maxByOrNull { it.created } ?: break
            drive(next.id)
        }
    }
    private fun day(date: String) = dailyInstant(LocalDate.parse(date), java.time.LocalTime.parse("21:00"), zone).toEpochMilli()
    private suspend fun slotRun(date: String): String {
        val slot = "${account.id}:${account.schedule.version}:$date:${zone.id}"
        return scheduler.enqueueRun(RunRequest(account.id, preview = false, slot = slot, windowEnd = day(date))).value
    }

    @Test fun threeFailedDaysAndAGoodFourthRunAsFourSeparateDigests() = runBlocking {
        seed()
        llmFailure = AppFailure("LLM_AUTH", "API key rejected or access denied.")
        for (date in listOf("2026-12-25", "2026-12-26", "2026-12-27")) drive(slotRun(date))
        assertEquals(listOf("2026-12-25", "2026-12-26", "2026-12-27"), repo.backlog(account.id).map { it.date }.sorted())
        assertTrue("nothing was sent while the LLM was failing", sent.isEmpty())
        // One alert per failed day, LLM failures are a notification plus an email, never one per retry.
        assertEquals(3, alerts.size); assertTrue(alerts.all { it.second == FailureKind.Llm })
        assertEquals(3, notices.size)
        assertTrue("a failing day does not start the others on its own", repo.dao.runs().none { Stage.valueOf(it.stage) !in terminalStages })

        llmFailure = null
        windows.clear()
        drive(slotRun("2026-12-28"))   // day 4 runs fine and, with next-day retry on, starts the owed days one by one
        driveUntilIdle()
        assertEquals(4, sent.size)
        assertTrue("backlog is empty once every day is delivered", repo.backlog(account.id).isEmpty())
        // Each digest covers its own day: windows end at that day's 21:00 slot, 24 h apart, nothing overlapping.
        val ends = windows.map { it.second }.sorted()
        assertEquals(listOf("2026-12-25", "2026-12-26", "2026-12-27", "2026-12-28").map(::day), ends)
        assertTrue(windows.all { (since, until) -> until - since == 24 * 3_600_000L })
        assertEquals(4, sent.map { it.subject }.toSet().size)
        assertEquals(4, repo.dao.runs().count { it.stage == Stage.Sent.name })
    }

    @Test fun gmailFailureIsANotificationOnlyAndStillSavedToTheBacklog() = runBlocking {
        seed()
        val failing = object : MailSource by mail {
            override suspend fun testRead(accountId: AccountId): ConnectionCheck = throw AppFailure("MAIL_AUTH", "App Password rejected.")
        }
        val run = RunCoordinator(repo, failing, delivery, llm)
        val id = slotRun("2026-12-27")
        try { run.step(id) } catch (failure: AppFailure) { repo.stage(id, Stage.NeedsAttention, "${failure.code}: ${failure.safeMessage}") }
        scheduler.onScheduledFailure(id, "MAIL_AUTH", "App Password rejected.", sink)
        assertEquals(listOf("2026-12-27" to FailureKind.Gmail), alerts)
        assertTrue("a Gmail problem is not emailed", notices.isEmpty())
        assertEquals(1, repo.backlog(account.id).size)
        // Reporting the same failure again (a retry that fails the same way) does not alert twice.
        scheduler.onScheduledFailure(id, "MAIL_AUTH", "App Password rejected.", sink)
        assertEquals(1, alerts.size)
        assertEquals("two reports of the same day count as two failures, but one alert", 2, repo.backlog(account.id).single().failures)
    }

    @Test fun manualRunsAndPreviewsNeverEnterTheBacklog() = runBlocking {
        seed()
        llmFailure = AppFailure("LLM_AUTH", "API key rejected.")
        val manual = scheduler.enqueueRun(RunRequest(account.id, preview = true)).value
        drive(manual)
        assertTrue(repo.backlog(account.id).isEmpty())
        assertTrue(alerts.isEmpty() && notices.isEmpty())
        // An old failed manual run is still resumable by hand as before; the scheduler leaves it alone.
        assertNull(scheduler.drainBacklog(account.id))
    }

    @Test fun withBothRetriesOffTheDaysWaitUntilRunBacklogNow() = runBlocking {
        val manualOnly = account.copy(schedule = account.schedule.copy(retryNextDay = false, retrySameDay = false))
        repo.put(manualOnly.id, "account", manualOnly); repo.put("llm", "llm", LlmProfile(id = "llm"))
        llmFailure = AppFailure("LLM_SERVER", "LLM service is temporarily unavailable.")
        for (date in listOf("2026-12-26", "2026-12-27")) drive(slotRun(date))
        llmFailure = null
        drive(slotRun("2026-12-28"))
        assertEquals("today ran; the owed days did not start by themselves", 1, sent.size)
        assertEquals(2, repo.backlog(account.id).size)
        assertTrue(repo.dao.runs().none { Stage.valueOf(it.stage) !in terminalStages })
        // The button: one tap runs both owed days, oldest first.
        scheduler.startCycle(account.id)
        driveUntilIdle()
        assertEquals(3, sent.size)
        assertTrue(repo.backlog(account.id).isEmpty())
    }

    @Test fun removingTheAccountRemovesItsBacklog() = runBlocking {
        seed()
        llmFailure = AppFailure("LLM_AUTH", "API key rejected.")
        drive(slotRun("2026-12-27"))
        assertEquals(1, repo.backlog(account.id).size)
        repo.removeAccount(account.id)
        assertTrue(repo.backlog(account.id).isEmpty())
    }

    @Test fun aDayThatKeepsFailingStopsAfterFiveTriesAlertsOnceAndCanBeSkipped() = runBlocking {
        val sameDay = account.copy(schedule = account.schedule.copy(retryNextDay = true))
        repo.put(sameDay.id, "account", sameDay); repo.put("llm", "llm", LlmProfile(id = "llm"))
        llmFailure = AppFailure("LLM_SERVER", "LLM service is temporarily unavailable.")
        drive(slotRun("2026-12-27"))
        repeat(MAX_BACKLOG_ATTEMPTS - 1) { scheduler.startCycle(account.id); driveUntilIdle() }
        val item = repo.backlog(account.id).single()
        assertEquals(MAX_BACKLOG_ATTEMPTS, item.failures)
        assertTrue(item.stuck())
        assertEquals("told once that the day stopped being retried", listOf("2026-12-27"), stuckAlerts)
        // An automatic cycle leaves a stuck day alone; only the user's button includes it.
        assertNull(scheduler.startCycle(account.id))
        llmFailure = null
        assertNotNull(scheduler.startCycle(account.id, includeStuck = true)); driveUntilIdle()
        assertTrue(repo.backlog(account.id).isEmpty())
        assertEquals(1, sent.size)
        // Skipping: the day leaves the backlog and is not marked delivered.
        llmFailure = AppFailure("LLM_SERVER", "down")
        drive(slotRun("2026-12-28"))
        assertEquals(1, repo.backlog(account.id).size)
        scheduler.skipDay(account.id, "2026-12-28")
        assertTrue(repo.backlog(account.id).isEmpty())
        assertEquals(0, repo.dao.run(repo.dao.runs().first { it.slot?.contains("2026-12-28") == true }.id)?.let { repo.dao.outbox(it.id)?.let { 1 } ?: 0 })
    }

    @Test fun repairingThePasswordRestartsOwedDaysOnlyWhenARetryOptionIsOn() = runBlocking {
        val paused = account.copy(authPaused = true)
        repo.put(paused.id, "account", paused); repo.put("llm", "llm", LlmProfile(id = "llm"))
        repo.putBacklog(BacklogItem(account.id, "2026-12-27", zone.id, "MAIL_AUTH", "App Password rejected."))
        assertNull("still paused: nothing runs", scheduler.afterRepair(account.id))
        repo.put(account.id, "account", account.copy(authPaused = false))
        assertNotNull("repaired with next-day retry on", scheduler.afterRepair(account.id)); driveUntilIdle()
        assertTrue(repo.backlog(account.id).isEmpty()); assertEquals(1, sent.size)
        // Both retry options off: a repair never starts a run by itself.
        val manual = account.copy(schedule = account.schedule.copy(retryNextDay = false, retrySameDay = false))
        repo.put(manual.id, "account", manual)
        repo.putBacklog(BacklogItem(account.id, "2026-12-26", zone.id, "MAIL_AUTH", "App Password rejected."))
        assertNull(scheduler.afterRepair(account.id))
        assertEquals(1, repo.backlog(account.id).size)
    }

    @Test fun daysThatLeftNoTraceAreSavedSilentlyAndDaysWithRunsAreNot() = runBlocking {
        val long = account.copy(schedule = account.schedule.copy(since = day("2026-12-24"), retryNextDay = false))
        repo.put(long.id, "account", long); repo.put("llm", "llm", LlmProfile(id = "llm"))
        // The 25th has a claimed slot (its run exists), so it is not a gap.
        repo.dao.claimSlot(SlotClaim("${long.id}:${long.schedule.version}:2026-12-25:${zone.id}", "some-run", long.id))
        scheduler.saveGapDays(long)
        val days = repo.backlog(long.id).map { it.date }
        assertTrue("2026-12-25" !in days)
        assertTrue(days.all { it > "2026-12-24" })
        assertTrue("silent: nothing alerted", alerts.isEmpty() && notices.isEmpty())
        assertTrue(repo.backlog(long.id).all { it.code == "SLOT_MISSED" })
        // A schedule that was never switched on has no history to owe.
        val fresh = account.copy(id = "other", schedule = account.schedule.copy(since = 0))
        scheduler.saveGapDays(fresh)
        assertTrue(repo.backlog("other").isEmpty())
    }

    @Test fun aSkippedTabFilterStillDeliversWithANoticeAndTabsStayPerAccount() = runBlocking {
        // Account A chooses Primary only; B keeps every tab. The fake reports that Gmail's tab search was unavailable for A.
        val a = account.copy(tabs = setOf(GmailTab.Primary))
        val b = Account(email = "other@example.com", llmId = "llm", schedule = account.schedule)
        repo.put(a.id, "account", a); repo.put(b.id, "account", b); repo.put("llm", "llm", LlmProfile(id = "llm"))
        val skipping = object : MailSource by mail { override fun tabFilterSkipped(accountId: String) = accountId == a.id }
        val run = RunCoordinator(repo, skipping, delivery, llm)
        val id = scheduler.enqueueRun(RunRequest(a.id, preview = true)).value
        var more = true
        while (more) more = run.step(id)
        val digest = repo.digest(repo.dao.outbox(id)!!)
        assertTrue("delivered anyway", digest.source.isNotEmpty())
        assertTrue(digest.html.contains("Gmail tab filter not applied"))
        assertTrue(digest.text.contains("Gmail tab filter not applied"))
        // Saving A's tabs never touched B's.
        assertEquals(setOf(GmailTab.Primary), repo.get<Account>(a.id)!!.tabs)
        assertEquals(GmailTab.entries.toSet(), repo.get<Account>(b.id)!!.tabs)
        assertEquals(setOf(GmailTab.Primary), repo.snapshot(repo.dao.run(id)!!).account.tabs)
    }
}
