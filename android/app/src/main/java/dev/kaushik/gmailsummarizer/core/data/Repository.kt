package dev.kaushik.gmailsummarizer.core.data

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import androidx.room.withTransaction
import dev.kaushik.gmailsummarizer.core.model.*
import dev.kaushik.gmailsummarizer.core.security.Vault
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import javax.inject.Inject
import javax.inject.Singleton

@Singleton class Repository @Inject constructor(val db: AppDatabase, val vault: Vault) {
    val dao = db.dao()
    inline fun <reified T> decode(row: SecureRow): T = codec.decodeFromString(vault.decrypt(row.id, row.payload))
    suspend inline fun <reified T> get(id: String): T? = dao.record(id)?.let { decode<T>(it) }
    suspend inline fun <reified T> put(id: String, kind: String, value: T) = dao.put(SecureRow(id, kind, vault.encrypt(id, codec.encodeToString(value))))
    val accounts = dao.observeRecords("account").map { rows -> rows.map { decode<Account>(it) } }
    val profiles = dao.observeRecords("llm").map { rows -> rows.map { decode<LlmProfile>(it) } }
    val passwords = dao.observeRecords("password").map { rows -> rows.map { decode<PasswordProfile>(it) } }
    suspend fun accounts() = dao.records("account").map { decode<Account>(it) }
    suspend fun backlog(account: String? = null): List<BacklogItem> = dao.records("backlog").map { decode<BacklogItem>(it) }.filter { account == null || it.accountId == account }
    suspend fun putBacklog(item: BacklogItem) = put(backlogId(item.accountId, item.date), "backlog", item)
    suspend fun clearBacklog(account: String, date: String) = dao.deleteRecord(backlogId(account, date))
    suspend fun defaults(): Processing = get<Processing>("defaults") ?: Processing()
    suspend fun secret(ref: String) = get<String>(ref) ?: throw AppFailure("KEY_UNAVAILABLE", "Saved credentials are unavailable. Re-enter them in Settings.")
    suspend fun saveAccount(account: Account, password: String?) = db.withTransaction {
        val diagnostic = AppLog.begin(LogEvent.STORE_SAVE_ACCOUNT)
        try {
            require(validEmail(account.email) && validEmail(account.recipient)) { "Enter valid source and recipient addresses." }
            require(account.mailbox.isNotBlank() && '\r' !in account.mailbox && '\n' !in account.mailbox)
            require(accounts().none { it.id != account.id && it.email.equals(account.email, true) }) { "This Gmail account already exists." }
            val old = get<Account>(account.id)
            require(old == null || old.email.equals(account.email, true)) { "Remove and re-add the account to change its source address." }
            account.overrides?.validate()
            if (password != null) {
                val normalized = password.filterNot(Char::isWhitespace)
                require(normalized.length == 16 && normalized.all { it.isLetter() }) { "Enter a 16-letter Google App Password, not your regular password." }
                put(account.credentialRef, "secret", normalized)
            } else require(dao.record(account.credentialRef) != null) { "Enter an App Password." }
            put(account.id, "account", account.copy(email = account.email.trim().lowercase(), recipient = account.recipient.trim()))
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    suspend fun saveProfile(profile: LlmProfile, key: String?, tested: Boolean = false) = db.withTransaction {
        val diagnostic = AppLog.begin(LogEvent.STORE_SAVE_PROFILE)
        try {
            require(profile.model.isNotBlank() && profile.maxTokens > 0 && profile.label.isNotBlank()) { "Label, model and positive token limit are required." }
            dev.kaushik.gmailsummarizer.core.llm.messagesEndpoint(profile.baseUrl)
            if (key != null) { require(key.isNotBlank()) { "Enter an API key." }; put(profile.keyRef, "secret", key.trim()) }
            else require(dao.record(profile.keyRef) != null) { "Enter an API key." }
            val saved = profile.copy(revision = newId(), testedFingerprint = null)
            put(profile.id, "llm", if (tested) saved.copy(testedFingerprint = dev.kaushik.gmailsummarizer.core.llm.profileFingerprint(saved)) else saved)
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    fun snapshot(row: RunRow): RunSnapshot = codec.decodeFromString(vault.decrypt(row.id, row.snapshot))
    fun digest(row: OutboxRow): DigestPayload = codec.decodeFromString(vault.decrypt(row.id, row.payload))
    suspend fun stage(id: String, stage: Stage, status: String = "") {
        val row = dao.run(id) ?: return
        dao.updateRun(row.copy(stage = stage.name, status = status, updated = System.currentTimeMillis()))
        AppLog.event(LogEvent.RUN_STAGE, runId = id, stage = stage)
    }
    fun identity(account: String, reference: MailReference) = vault.identity(account, reference.providerId)
    suspend fun isCovered(account: String, ref: MailReference) = dao.processed(account, identity(account, ref))
    suspend fun isReserved(account: String, ref: MailReference) = dao.reservation(account, identity(account, ref)) != null
    suspend fun commitSent(outbox: OutboxRow) = db.withTransaction {
        val diagnostic = AppLog.begin(LogEvent.STORE_COMMIT_SENT)
        try {
            val payload = digest(outbox)
            dao.putProcessed(payload.source.map { ProcessedRow(outbox.accountId, identity(outbox.accountId, it.reference), outbox.id, System.currentTimeMillis()) })
            dao.updateOutbox(outbox.copy(state = Stage.Sent.name))
            dao.releaseReservations(outbox.id)
            stage(outbox.runId, Stage.Sent, "Delivery recorded.")
            dao.deleteSpool(outbox.runId)
            dao.deleteBatches(outbox.runId)
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    suspend fun claim(owner: String): Boolean = db.withTransaction {
        val diagnostic = AppLog.begin(LogEvent.STORE_CLAIM)
        try {
            val now = System.currentTimeMillis()
            val lease = dao.lease()
            if (lease != null && lease.owner != owner && lease.expires > now) return@withTransaction false
            // A stale send is uncertain regardless of whether a lease expires.
            dao.sending().forEach { out ->
                dao.updateOutbox(out.copy(state = Stage.DeliveryUncertain.name))
                stage(out.runId, Stage.DeliveryUncertain, "Delivery may have occurred. Inspect Sent mail before retrying.")
            }
            dao.putLease(LeaseRow(owner = owner, expires = now + 12 * 60_000))
            true
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    suspend fun deleteHistory(account: String) = db.withTransaction {
        val diagnostic = AppLog.begin(LogEvent.STORE_DELETE_HISTORY)
        try {
            dao.accountRuns(account).filter { Stage.valueOf(it.stage) in terminalStages && it.stage != Stage.DeliveryUncertain.name }.forEach {
                dao.deleteSpool(it.id); dao.deleteBatches(it.id); dao.deleteOutbox(it.id); dao.deleteRun(it.id)
            }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    suspend fun removeAccount(id: String) = db.withTransaction {
        val diagnostic = AppLog.begin(LogEvent.STORE_REMOVE_ACCOUNT)
        try {
            val account = get<Account>(id) ?: return@withTransaction
            require(dao.accountRuns(id).none { it.stage == Stage.Sending.name || it.stage == Stage.DeliveryUncertain.name }) { "Resolve delivery uncertainty before removing this account." }
            put(id, "account", account.copy(enabled = false))
            dao.accountRuns(id).forEach { row ->
                dao.outbox(row.id)?.let { dao.releaseReservations(it.id) }
                dao.deleteOutbox(row.id); dao.deleteSpool(row.id); dao.deleteBatches(row.id); dao.deleteRun(row.id)
            }
            dao.clearProcessed(id); dao.deleteSlots(id); dao.records("backlog").filter { it.id.startsWith("backlog:$id:") }.forEach { dao.deleteRecord(it.id) }; dao.deleteRecord(account.credentialRef); dao.deleteRecord(id)
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
