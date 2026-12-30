package dev.kaushik.gmailsummarizer.ui

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.kaushik.gmailsummarizer.background.Scheduler
import dev.kaushik.gmailsummarizer.core.data.*
import dev.kaushik.gmailsummarizer.core.domain.*
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

 data class AppState(val accounts: List<Account> = emptyList(), val profiles: List<LlmProfile> = emptyList(), val passwords: List<PasswordProfile> = emptyList(), val runs: List<RunRow> = emptyList(), val preferences: UiPreferences = UiPreferences(), val processing: Processing = Processing(), val loading: Boolean = true, val error: String? = null, val backlog: List<BacklogItem> = emptyList())
@HiltViewModel class AppViewModel @Inject constructor(
    val repo: Repository, val preferences: Preferences, val scheduler: Scheduler,
    private val mail: MailSource, private val delivery: DigestDelivery, private val llm: LlmGateway
) : ViewModel() {
    private val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notices = messages.asSharedFlow()
    val busy = MutableStateFlow(false)
    val checks = MutableStateFlow<List<ConnectionCheck>>(emptyList())
    val connectionOwner = MutableStateFlow<String?>(null)
    val mailboxes = MutableStateFlow<List<String>>(emptyList())
    /** An account the user asked to see by tapping a failure notification; consumed once by the screen. */
    val accountToShow = MutableStateFlow<String?>(null)
    fun openAccount(id: String?) { if (!id.isNullOrBlank()) accountToShow.value = id }
    private val foundation = combine(repo.accounts, repo.profiles, repo.passwords, repo.dao.observeRuns(), preferences.state) { accounts, profiles, passwords, runs, prefs -> AppState(accounts, profiles, passwords, runs, prefs, loading = false) }
    private val reload = MutableStateFlow(0)
    /** Re-reads encrypted state after a storage error, e.g. once the device has been unlocked. */
    fun retryState() { reload.value += 1 }
    @OptIn(ExperimentalCoroutinesApi::class)
    val state = reload.flatMapLatest {
        combine(foundation, repo.dao.observeRecords("defaults"), repo.dao.observeRecords("backlog")) { base, rows, owed ->
            base.copy(processing = rows.firstOrNull()?.let { repo.decode<Processing>(it) } ?: Processing(), backlog = owed.mapNotNull { runCatching { repo.decode<BacklogItem>(it) }.getOrNull() })
        }
            .catch { failure -> AppLog.failure(LogEvent.UI_STATE, failure); emit(AppState(loading = false, error = "Encrypted data could not be opened. Unlock the device. If its Keystore key was lost, re-entry or clearing app storage is required.")) }
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppState())
    fun action(event: LogEvent = LogEvent.UI_ACTION, block: suspend () -> Unit) = viewModelScope.launch {
        try { AppLog.trace(event) { block() } }
        catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
        catch (failure: AppFailure) { messages.emit(failure.safeMessage) }
        catch (failure: IllegalArgumentException) { messages.emit(failure.message ?: "Check the form fields.") }
        catch (_: Exception) { messages.emit("Operation failed safely. Check connection, device unlock and available storage.") }
    }
    fun notice(value: String) { messages.tryEmit(value) }
    fun welcome() = action(LogEvent.UI_WELCOME) { preferences.welcomeDone() }
    fun saveAccount(account: Account, password: String?, done: () -> Unit) = action(LogEvent.UI_SAVE_ACCOUNT) {
        repo.saveAccount(account.copy(authPaused = if (password != null) false else account.authPaused), password)
        scheduler.reconcileSchedules()
        if (password != null) scheduler.afterRepair(account.id)
        messages.emit("Gmail account saved."); done()
    }
    fun removeAccount(account: Account, done: () -> Unit) = action(LogEvent.UI_REMOVE_ACCOUNT) {
        repo.accounts().firstOrNull { it.id == account.id }?.let { repo.put(it.id, "account", it.copy(enabled = false)) }
        scheduler.reconcileSchedules()
        repo.dao.accountRuns(account.id).filter { Stage.valueOf(it.stage) !in terminalStages }.forEach { scheduler.cancelRun(RunId(it.id)) }
        repo.removeAccount(account.id); messages.emit("Gmail account removed."); done()
    }
    private var passedTest: Pair<LlmProfile, String?>? = null
    fun saveProfile(profile: LlmProfile, key: String?, done: () -> Unit) = action(LogEvent.UI_SAVE_PROFILE) { repo.saveProfile(profile, key, tested = passedTest == (profile to key?.trim()?.takeIf(String::isNotBlank))); messages.emit("LLM profile saved."); done() }
    fun savePassword(profile: PasswordProfile, assignTo: String? = null, done: () -> Unit) = action(LogEvent.UI_SAVE_PASSWORD) {
        require(profile.label.isNotBlank()) { "Enter a profile label." }
        require(profile.fields.keys.all { Regex("[a-zA-Z][a-zA-Z0-9_]*").matches(it) }) { "Custom keys must use letters, digits and underscores." }
        require(profile.fields.keys.map { it.lowercase() }.distinct().size == profile.fields.size) { "Profile field names must be unique ignoring case." }
        require(profile.rules.all { it.match.isNotBlank() }) { "Each sender rule needs a matching substring." }
        repo.put(profile.id, "password", profile)
        // Opened from a digest's "Add a password profile": attach it to that account so the next run uses it.
        val account = assignTo?.let { repo.get<Account>(it) }
        if (account != null && account.passwordProfileId == null) {
            repo.saveAccount(account.copy(passwordProfileId = profile.id), null)
            messages.emit("Password profile saved and assigned to ${account.email}.")
        } else messages.emit("Password profile saved.")
        done()
    }
    fun deleteProfile(id: String, passwordProfile: Boolean, done: () -> Unit) = action(LogEvent.UI_DELETE_PROFILE) {
        val refs = repo.accounts().any { if (passwordProfile) it.passwordProfileId == id else it.llmId == id }
        require(!refs) { "Unassign this profile from every account first." }
        if (!passwordProfile) repo.get<LlmProfile>(id)?.let { repo.dao.deleteRecord(it.keyRef) }
        repo.dao.deleteRecord(id); messages.emit(if (passwordProfile) "Password profile deleted." else "LLM profile deleted."); done()
    }
    fun saveProcessing(value: Processing, done: () -> Unit) = action(LogEvent.UI_SAVE_PROCESSING) { value.validate(); repo.put("defaults", "defaults", value); messages.emit("Processing settings saved."); done() }
    fun createRun(accounts: List<Account>, preview: Boolean, hours: String, max: String, reprocess: Boolean, done: (String) -> Unit) = action(LogEvent.UI_CREATE_RUN) {
        require(accounts.isNotEmpty()) { "Select at least one enabled account." }
        val hoursValue = hours.takeIf(String::isNotBlank)?.toIntOrNull()
        val maxValue = max.takeIf(String::isNotBlank)?.toIntOrNull()
        require(hours.isBlank() || hoursValue != null && hoursValue > 0) { "Use a positive lookback." }
        require(max.isBlank() || maxValue != null && maxValue > 0) { "Use a positive email limit." }
        var last = ""
        accounts.forEach { account ->
            try { last = scheduler.enqueueRun(RunRequest(account.id, preview, hoursValue, maxValue, reprocess)).value }
            catch (failure: AppFailure) { AppLog.failure(LogEvent.UI_CREATE_RUN, failure); messages.emit("${account.email}: ${failure.safeMessage}") }
        }
        if (last.isNotBlank()) { messages.emit(if (preview) "Preview queued. No email will be sent." else "Digest run queued."); done(last) }
    }
    fun testAccounts(accounts: List<Account>) = action(LogEvent.UI_TEST_ACCOUNTS) {
        if (busy.value) return@action
        busy.value = true; checks.value = emptyList(); connectionOwner.value = accounts.singleOrNull()?.id
        try {
            require(accounts.isNotEmpty()) { "Add an account before testing connections." }
            messages.emit("Testing saved connections…")
            suspend fun check(service: String, task: suspend () -> ConnectionCheck) {
                checks.value += runConnectionCheck(service, task)
            }
            for (account in accounts) {
                check("${account.email} · read") { mail.testRead(AccountId(account.id)) }
                check("${account.email} · send login") { delivery.testSend(AccountId(account.id)) }
            }
            accounts.map { it.llmId }.filter(String::isNotBlank).distinct().forEach { id -> check("LLM") { llm.test(LlmProfileId(id)) } }
            messages.emit(connectionTestNotice(checks.value))
        } finally { busy.value = false }
    }
    fun testProfile(profile: LlmProfile, apiKey: String?) = action(LogEvent.UI_TEST_PROFILE) {
        if (busy.value) return@action
        busy.value = true; checks.value = emptyList(); connectionOwner.value = profile.id
        try {
            messages.emit("Testing LLM connection…")
            val result = runConnectionCheck("LLM") {
                require(profile.model.isNotBlank()) { "Enter a model ID." }
                require(profile.maxTokens > 0) { "Enter a positive output token limit." }
                dev.kaushik.gmailsummarizer.core.llm.messagesEndpoint(profile.baseUrl)
                llm.testConfiguration(profile, apiKey?.trim()?.takeIf(String::isNotBlank))
            }
            checks.value = listOf(result)
            val key = apiKey?.trim()?.takeIf(String::isNotBlank)
            passedTest = if (result.ok) profile to key else null
            // A saved, unchanged profile that passes is marked tested right away (the editor otherwise tests drafts only).
            val stored = repo.get<LlmProfile>(profile.id)
            if (result.ok && key == null && stored != null && stored.copy(testedFingerprint = null) == profile.copy(testedFingerprint = null))
                repo.put(stored.id, "llm", stored.copy(testedFingerprint = dev.kaushik.gmailsummarizer.core.llm.profileFingerprint(stored)))
            messages.emit(connectionTestNotice(listOf(result)))
        } finally { busy.value = false }
    }
    fun listMailboxes(accountId: String) = action(LogEvent.UI_LIST_MAILBOXES) {
        mailboxes.value = mail.listMailboxes(AccountId(accountId))
        messages.emit(if (mailboxes.value.isEmpty()) "No mailboxes found." else "Mailboxes loaded. Select one below.")
    }
    fun resume(id: String) = action(LogEvent.UI_RESUME) {
        val row = repo.dao.run(id) ?: return@action
        val out = repo.dao.outbox(id)
        require(out?.state !in setOf(Stage.Sending.name, Stage.DeliveryUncertain.name)) { "Reconcile the uncertain delivery first." }
        require(out?.state != Stage.Sent.name) { "This digest is already sent." }
        val spool = repo.dao.spool(id)
        val next = if (out != null) Stage.ReadyToSend else if (spool?.complete == true && spool.created > System.currentTimeMillis() - 86_400_000) Stage.Summarizing else Stage.Checking
        repo.dao.updateRun(row.copy(stage = next.name, cancelled = false, attempts = 0))
        if (out != null) repo.dao.updateOutbox(out.copy(state = Stage.ReadyToSend.name))
        scheduler.continueRun(id)
        messages.emit("Run queued to continue.")
    }
    /** Runs the owed days one after another, oldest first, whatever the retry toggles say. */
    fun runBacklog(accountId: String) = action(LogEvent.UI_RUN_BACKLOG) {
        val started = scheduler.startCycle(accountId, includeStuck = true)
        messages.emit(if (started != null) "Missed days are running one by one." else "Nothing to run right now. Another run may be in progress, or the account needs repair.")
    }
    fun skipBacklogDay(accountId: String, date: String) = action(LogEvent.UI_RUN_BACKLOG) { scheduler.skipDay(accountId, date); messages.emit("Skipped $date. Its mail is not marked delivered.") }
    fun cancel(id: String) = action(LogEvent.UI_CANCEL) { scheduler.cancelRun(RunId(id)); messages.emit("Cancellation requested. Submitted email cannot be recalled.") }
    suspend fun loadDigest(id: String): DigestPayload? = repo.dao.outbox(id)?.let(repo::digest)
    fun reconcile(id: String) = action(LogEvent.UI_RECONCILE) {
        val out = repo.dao.outbox(id) ?: return@action
        val account = repo.get<Account>(out.accountId) ?: return@action
        val digest = repo.digest(out)
        if (mail.findSent(account, digest.mimeId)) { repo.commitSent(out); messages.emit("Matching stable Message-ID and app marker found in Sent mail. Delivery recorded.") }
        else messages.emit("No matching Sent copy found. Absence is not proof of non-delivery; Gmail indexing may lag.")
    }
    fun markSent(id: String) = action(LogEvent.UI_MARK_SENT) { repo.dao.outbox(id)?.let { repo.commitSent(it); messages.emit("Delivery marked as sent.") } }
    fun resendUncertain(id: String) = action(LogEvent.UI_RESEND_UNCERTAIN) {
        repo.db.withTransaction {
            val out = repo.dao.outbox(id) ?: return@withTransaction
            require(out.state == Stage.DeliveryUncertain.name) { "Delivery is no longer uncertain." }
            repo.dao.releaseReservations(out.id)
            repo.dao.updateOutbox(out.copy(state = Stage.ReadyToSend.name))
            val row = repo.dao.run(id) ?: return@withTransaction
            repo.dao.updateRun(row.copy(stage = Stage.ReadyToSend.name, cancelled = false, attempts = 0))
        }
        scheduler.continueRun(id)
        messages.emit("Saved digest queued to send again; delivery may duplicate.")
    }
    fun exportDigest(context: android.content.Context, uri: android.net.Uri, id: String, html: Boolean) = action(LogEvent.UI_EXPORT_DIGEST) {
        val saved = loadDigest(id) ?: throw AppFailure("DIGEST_MISSING", "Saved digest is unavailable.")
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val stream = context.contentResolver.openOutputStream(uri) ?: throw java.io.IOException()
            stream.bufferedWriter(Charsets.UTF_8).use { it.write(if (html) saved.html else saved.text) }
        }
        messages.emit("Digest exported to your selected destination.")
    }
    fun eraseHistory(account: String) = action(LogEvent.UI_ERASE_HISTORY) { repo.deleteHistory(account); messages.emit("Completed history erased. Processing records retained.") }
    fun eraseDedup(account: String) = action(LogEvent.UI_ERASE_DEDUP) { repo.dao.clearProcessed(account); messages.emit("Processing records erased. Previously delivered emails can appear again.") }
}
