package dev.kaushik.gmailsummarizer.core.domain

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import androidx.room.withTransaction
import dev.kaushik.gmailsummarizer.core.data.*
import dev.kaushik.gmailsummarizer.core.digest.DigestRenderer
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.encodeToString
import javax.inject.Inject
import kotlin.coroutines.coroutineContext

/** Each step is a bounded checkpoint. WorkManager appends a continuation after a successful step. */
/** Gmail allows ~15 simultaneous IMAP connections per account; 6 leaves room for the listing connection and other apps. */
private const val READ_PARALLELISM = 6
private const val READ_PER_CONNECTION = 4
/** Concurrent LLM requests per run step; each is still counted against the 128-request safety limit. */
private const val SUMMARIZE_PARALLELISM = 4

class RunCoordinator @Inject constructor(private val repo: Repository, private val mail: MailSource, private val delivery: DigestDelivery, private val llm: LlmGateway) {
    suspend fun step(id: String): Boolean {
        val diagnostic = AppLog.begin(LogEvent.RUN_STEP, runId = id)
        try {
            val dao = repo.dao
            var row = dao.run(id) ?: return false
            if (row.cancelled && row.stage !in setOf(Stage.Sending.name, Stage.Sent.name, Stage.DeliveryUncertain.name)) {
                repo.stage(id, Stage.Cancelled); dao.deleteSpool(id); dao.deleteBatches(id); return false
            }
            if (Stage.valueOf(row.stage) in terminalStages) return false
            val snapshot = repo.snapshot(row)
            val account = repo.get<Account>(row.accountId) ?: run { repo.stage(id, Stage.Cancelled, "Account removed."); return false }
            if (!account.enabled) { repo.stage(id, Stage.Cancelled, "Account disabled."); return false }
            val executionAccount = snapshot.account.copy(credentialRef = account.credentialRef)
            val existing = dao.outbox(id)
            if (existing != null) {
                when (existing.state) {
                    Stage.Sending.name, Stage.DeliveryUncertain.name -> { repo.stage(id, Stage.DeliveryUncertain, "Inspect Sent mail; delivery may have occurred."); return false }
                    Stage.Sent.name -> { repo.stage(id, Stage.Sent); return false }
                    Stage.PreviewReady.name -> { repo.stage(id, Stage.PreviewReady); return false }
                    Stage.ReadyToSend.name -> { sendSaved(id); return false }
                }
            }
            when (Stage.valueOf(row.stage)) {
                Stage.Queued, Stage.Checking, Stage.RetryScheduled -> {
                    repo.stage(id, Stage.Checking, "Testing read mail${if (!snapshot.request.preview) ", send login" else ""} and LLM.")
                    mail.testRead(AccountId(account.id))
                    if (!snapshot.request.preview) delivery.testSend(AccountId(account.id))
                    countRequest(id)
                    llm.testConfiguration(snapshot.llm)
                    repo.stage(id, Stage.Fetching)
                }
                Stage.Fetching, Stage.Extracting -> {
                    dao.deleteBatches(id)
                    repo.stage(id, Stage.Fetching, "Finding eligible mail without changing read state.")
                    val end = snapshot.windowEnd
                    val cutoff = end - snapshot.processing.hours * 3_600_000L
                    val candidates = mail.listCandidates(executionAccount, cutoff, end)
                    AppLog.event(LogEvent.RUN_CANDIDATES, runId = id, count = candidates.size)
                    val eligible = mutableListOf<MailHeader>()
                    for (header in candidates) {
                        if (header.ownDigest || snapshot.processing.ignored.any { it.equals(header.sender, true) }) continue
                        if (repo.isReserved(account.id, header.reference)) continue
                        if (!snapshot.request.reprocess && repo.isCovered(account.id, header.reference)) continue
                        eligible += header
                        if (eligible.size >= minOf(snapshot.processing.maxEmails ?: 1000, 1000)) break
                    }
                    AppLog.event(LogEvent.RUN_ELIGIBLE, runId = id, count = eligible.size)
                    if (eligible.isEmpty()) { repo.stage(id, Stage.NoNewMail, "No new eligible mail. No summary request or email sent."); return false }
                    val password = snapshot.account.passwordProfileId?.let { repo.get<PasswordProfile>(it) }
                    val parsed = mutableListOf<ParsedMail>()
                    val prior = dao.spool(id)?.takeIf { it.created > System.currentTimeMillis() - 86_400_000 }?.let { codec.decodeFromString<List<ParsedMail>>(repo.vault.decrypt("spool:$id", it.payload)) }.orEmpty()
                    var aggregate = 0
                    // Rounds of READ_PARALLELISM x READ_PER_CONNECTION emails: each worker reuses one IMAP login for its slice.
                    // Results are appended in mailbox order and the spool is checkpointed after every round.
                    for (round in eligible.withIndex().toList().chunked(READ_PARALLELISM * READ_PER_CONNECTION)) {
                        coroutineContext.ensureActive()
                        if (dao.run(id)?.cancelled != false) throw AppFailure("RUN_CANCELLED", "Run cancelled before submission.")
                        repo.stage(id, Stage.Extracting, "Reading emails ${round.first().index + 1}-${round.last().index + 1} of ${eligible.size}.")
                        val results = kotlinx.coroutines.coroutineScope {
                            round.chunked(READ_PER_CONNECTION).map { slice ->
                                async {
                                    val fresh = slice.filter { (_, header) -> prior.none { it.reference.providerId == header.reference.providerId } }
                                    val read = if (fresh.isEmpty()) emptyList() else mail.readMessages(executionAccount, fresh.map { (i, h) -> (i + 1) to h }, snapshot.processing, password) { ExtractionBudget() }
                                    val byIndex = fresh.map { it.index }.zip(read).toMap()
                                    slice.map { (i, header) ->
                                        i to (byIndex[i] ?: Result.success(prior.first { it.reference.providerId == header.reference.providerId }.copy(id = i + 1)))
                                    }
                                }
                            }.awaitAll().flatten()
                        }
                        var retry: Throwable? = null
                        for ((index, outcome) in results.sortedBy { it.first }) {
                            val header = eligible[index]
                            val failure = outcome.exceptionOrNull()
                            if (failure == null) {
                                val value = outcome.getOrThrow()
                                aggregate += value.body.length + value.attachments.sumOf { it.text.length }
                                if (aggregate > 4_000_000) throw AppFailure("SOURCE_BUDGET", "Run source budget reached. Lower content caps or email count.")
                                parsed += value
                            } else if (failure is AppFailure && failure.retryable) {
                                // Keep reading this round: siblings that succeeded are checkpointed below, so the retry
                                // only re-fetches the emails that actually failed.
                                if (retry == null) retry = failure
                            } else {
                                if (failure !is AppFailure || failure.code in setOf("MAIL_AUTH", "MAIL_ID_CHANGED", "SOURCE_BUDGET")) throw failure
                                parsed += ParsedMail(index + 1, header.reference, header.sender, header.subject, header.date, "", issues = listOf(Issue("MAIL_UNREADABLE", "This email could not be parsed; review the original.", index + 1)), senderName = header.senderName)
                            }
                        }
                        retry?.let { failure ->
                            dao.putSpool(SpoolRow(id, System.currentTimeMillis(), repo.vault.encrypt("spool:$id", codec.encodeToString(parsed))))
                            throw failure
                        }
                        if (dao.run(id)?.cancelled != false) throw AppFailure("RUN_CANCELLED", "Run cancelled before submission.")
                        dao.putSpool(SpoolRow(id, System.currentTimeMillis(), repo.vault.encrypt("spool:$id", codec.encodeToString(parsed))))
                    }
                    if (mail.tabFilterSkipped(account.id)) {
                        val first = parsed.first()
                        parsed[0] = first.copy(issues = first.issues + Issue("TAB_FILTER_SKIPPED", "Gmail tab filter not applied on this run: Gmail's tab search was unavailable, so all inbox mail was included."))
                    }
                    if (eligible.size == minOf(snapshot.processing.maxEmails ?: 1000, 1000)) {
                        val first = parsed.first()
                        parsed[0] = first.copy(issues = first.issues + Issue("EMAIL_CAP", "Email limit reached; older eligible mail may remain. Use a wider catch-up run."))
                    }
                    dao.putSpool(SpoolRow(id, System.currentTimeMillis(), repo.vault.encrypt("spool:$id", codec.encodeToString(parsed)), complete = true))
                    repo.stage(id, Stage.Summarizing)
                }
                Stage.Summarizing, Stage.Rendering -> {
                    val spool = dao.spool(id)
                    if (spool == null || !spool.complete || spool.created < System.currentTimeMillis() - 86_400_000) {
                        dao.deleteBatches(id); repo.stage(id, Stage.Fetching, "Expired source data; re-fetching."); return true
                    }
                    val source = codec.decodeFromString<List<ParsedMail>>(repo.vault.decrypt("spool:$id", spool.payload))
                    val groups = source.chunked(8)
                    val pending = groups.withIndex().filter { (index, _) -> dao.batch(id, "root-$index") == null }.take(SUMMARIZE_PARALLELISM)
                    if (pending.isNotEmpty()) {
                        repo.stage(id, Stage.Summarizing, "Summarizing batches ${pending.first().index + 1}-${pending.last().index + 1} of ${groups.size}.")
                        // supervisorScope: one failed batch must not cancel siblings that already have a paid-for answer.
                        // Successful batches are saved; the first failure is rethrown so the worker's retry policy applies.
                        val failures = kotlinx.coroutines.supervisorScope {
                            pending.map { (index, batch) ->
                                async {
                                    val key = "root-$index"
                                    try { saveBatch(id, key, summarizeSplit(id, key, snapshot, batch, 0)); null }
                                    catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                                    catch (failure: Exception) { failure }
                                }
                            }.awaitAll().filterNotNull()
                        }
                        failures.firstOrNull { it !is AppFailure || !it.retryable }?.let { throw it }
                        failures.firstOrNull()?.let { throw it }
                        return true
                    }
                    val parts = groups.indices.map { index -> readBatch(id, "root-$index")!! }
                    val mergeKey = "overview"
                    if (parts.size > 1 && dao.batch(id, mergeKey) == null) {
                        val combined = try { countRequest(id); llm.merge(snapshot, parts) } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel } catch (failure: Exception) { AppLog.failure(LogEvent.RUN_MERGE_FALLBACK, failure, id); null }
                        saveBatch(id, mergeKey, SummaryResponse(combined?.overview ?: parts.joinToString("\n\n") { it.overview }, combined?.highlights ?: parts.flatMap { it.highlights }.take(6), emptyList(), if (combined == null) listOf(Issue("MERGE_FALLBACK", "Overview merge failed; individual overviews retained.")) else emptyList()))
                        return true
                    }
                    repo.stage(id, Stage.Rendering)
                    val overview = if (parts.size > 1) readBatch(id, mergeKey)!! else parts.first()
                    val summary = SummaryResponse(overview.overview, overview.highlights, parts.flatMap { it.emails }, parts.flatMap { it.issues } + if (parts.size > 1) overview.issues else emptyList(), parts.sumOf { it.inputTokens }, parts.sumOf { it.outputTokens })
                    val digest = DigestRenderer.render(id, snapshot, source, summary)
                    val outId = newId()
                    val stage = if (snapshot.request.preview) Stage.PreviewReady else Stage.ReadyToSend
                    repo.db.withTransaction {
                        dao.insertOutbox(OutboxRow(outId, id, account.id, stage.name, System.currentTimeMillis(), repo.vault.encrypt(outId, codec.encodeToString(digest))))
                        repo.stage(id, stage, if (snapshot.request.preview) "Preview saved. Nothing was emailed or marked delivered." else "Saved and ready to send.")
                        dao.deleteSpool(id); dao.deleteBatches(id)
                    }
                    return !snapshot.request.preview
                }
                else -> return false
            }
            return true
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    private suspend fun countRequest(id: String) = repo.db.withTransaction {
        val row = repo.dao.run(id) ?: throw AppFailure("RUN_MISSING", "Run no longer exists.")
        if (row.llmRequests >= 128) throw AppFailure("LLM_REQUEST_BUDGET", "Run reached its 128-request safety limit, including tests and retries. Start a smaller run.")
        repo.dao.updateRun(row.copy(llmRequests = row.llmRequests + 1))
    }
    private suspend fun readBatch(id: String, key: String): SummaryResponse? = repo.dao.batch(id, key)?.let { codec.decodeFromString(repo.vault.decrypt("batch:$id:$key", it.payload)) }
    private suspend fun saveBatch(id: String, key: String, result: SummaryResponse) = repo.dao.putBatch(BatchRow(id, key, repo.vault.encrypt("batch:$id:$key", codec.encodeToString(result))))
    private suspend fun summarizeSplit(id: String, key: String, snapshot: RunSnapshot, source: List<ParsedMail>, depth: Int): SummaryResponse {
        readBatch(id, key)?.let { return it }
        if (depth > 10) throw AppFailure("LLM_SPLIT_LIMIT", "Batch split limit reached. Reduce content caps.")
        val result = try { countRequest(id); llm.summarize(snapshot, source) } catch (failure: AppFailure) {
            if (failure.code != "LLM_CONTEXT") throw failure
            if (source.size == 1) throw AppFailure("LLM_SINGLE_TOO_LARGE", "Source ${source.first().id} exceeds context or output capacity. Reduce body/attachment caps or check output tokens.")
            AppLog.event(LogEvent.RUN_SPLIT, runId = id, count = source.size)
            val halves = source.chunked((source.size + 1) / 2)
            val parts = halves.mapIndexed { index, group -> summarizeSplit(id, "$key-$index", snapshot, group, depth + 1) }
            SummaryResponse(parts.joinToString("\n\n") { it.overview }, parts.flatMap { it.highlights }.take(6), parts.flatMap { it.emails }, parts.flatMap { it.issues }, parts.sumOf { it.inputTokens }, parts.sumOf { it.outputTokens })
        }
        saveBatch(id, key, result)
        return result
    }
    suspend fun sendSaved(runId: String) {
        val diagnostic = AppLog.begin(LogEvent.RUN_SEND_SAVED, runId = runId)
        try {
            val dao = repo.dao
            val outbox = dao.outbox(runId) ?: return
            val digest = repo.digest(outbox)
            val account = repo.get<Account>(outbox.accountId) ?: return
            if (!account.enabled) throw AppFailure("ACCOUNT_DISABLED", "Enable this account before sending.")
            var claim = false
            repo.db.withTransaction {
                val run = dao.run(runId) ?: return@withTransaction
                if (run.cancelled) return@withTransaction
                for (source in digest.source) {
                    if (!digest.snapshot.request.reprocess && repo.isCovered(account.id, source.reference)) throw AppFailure("STALE_PREVIEW", "Some source mail has already been delivered. Generate a fresh digest.")
                    val reservation = dao.reservation(account.id, repo.identity(account.id, source.reference))
                    if (reservation != null && reservation.outboxId != outbox.id) throw AppFailure("RESERVED_COVERAGE", "A previous delivery is unresolved. Reconcile it before sending.")
                }
                if (dao.transition(outbox.id, Stage.ReadyToSend.name, Stage.Sending.name) == 1) {
                    dao.reserve(digest.source.map { ReservationRow(account.id, repo.identity(account.id, it.reference), outbox.id) })
                    repo.stage(runId, Stage.Sending, "Submitting to Gmail. Cancellation cannot retract an accepted email.")
                    claim = true
                }
            }
            if (!claim) { AppLog.event(LogEvent.RUN_SEND_UNCLAIMED, runId = runId); return }
            val outcome = delivery.send(account, digest)
            AppLog.delivery(runId, outcome)
            when (outcome) {
                DeliveryOutcome.Accepted -> repo.commitSent(outbox)
                DeliveryOutcome.Rejected -> repo.db.withTransaction {
                    dao.transition(outbox.id, Stage.Sending.name, Stage.ReadyToSend.name)
                    dao.releaseReservations(outbox.id)
                    repo.stage(runId, Stage.NeedsAttention, "SMTP failed before submission. Saved digest can be retried without another LLM request.")
                }
                DeliveryOutcome.Uncertain -> repo.db.withTransaction {
                    dao.transition(outbox.id, Stage.Sending.name, Stage.DeliveryUncertain.name)
                    repo.stage(runId, Stage.DeliveryUncertain, "Gmail may have accepted this email. Inspect Sent mail or reconcile before retrying.")
                }
            }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
