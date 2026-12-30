package dev.kaushik.gmailsummarizer.core.domain

import dev.kaushik.gmailsummarizer.core.model.*

interface MailSource {
    suspend fun testRead(accountId: AccountId): ConnectionCheck
    suspend fun listCandidates(account: Account, since: Long, until: Long): List<MailHeader>
    /** True when the last [listCandidates] for this account could not apply its Gmail tab filter and returned all mail. */
    fun tabFilterSkipped(accountId: String): Boolean = false
    suspend fun readMessage(account: Account, header: MailHeader, id: Int, settings: Processing, passwords: PasswordProfile?, budget: ExtractionBudget): ParsedMail
    suspend fun readMessages(account: Account, items: List<Pair<Int, MailHeader>>, settings: Processing, passwords: PasswordProfile?, budget: () -> ExtractionBudget): List<Result<ParsedMail>>
    suspend fun listMailboxes(accountId: AccountId): List<String>
    suspend fun findSent(account: Account, mimeId: String): Boolean
}
interface DigestDelivery {
    suspend fun testSend(accountId: AccountId): ConnectionCheck
    suspend fun send(account: Account, digest: DigestPayload): DeliveryOutcome
    /** Short plain-text notice to the account's recipient. Never contains mail content. True when Gmail accepted it. */
    suspend fun sendNotice(account: Account, subject: String, text: String): Boolean
}
sealed interface DeliveryOutcome {
    data object Accepted : DeliveryOutcome
    data object Rejected : DeliveryOutcome
    data object Uncertain : DeliveryOutcome
}
interface LlmGateway {
    suspend fun test(profileId: LlmProfileId): ConnectionCheck
    /** Optional draft key is used for this test only; null resolves the saved credential. */
    suspend fun testConfiguration(profile: LlmProfile, apiKey: String? = null): ConnectionCheck
    suspend fun summarize(snapshot: RunSnapshot, emails: List<ParsedMail>): SummaryResponse
    suspend fun merge(snapshot: RunSnapshot, parts: List<SummaryResponse>): OverviewAndHighlights
}
interface AttachmentExtractor {
    suspend fun extract(input: AttachmentInput, budget: ExtractionBudget): AttachmentText
}
data class AttachmentInput(val filename: String, val bytes: ByteArray, val passwords: List<String>, val cap: Int?, val depth: Int = 0)
class ExtractionBudget {
    var admitted = 0L
    var decompressed = 0L
    var inspected = 0
    val deadline = System.nanoTime() + 150_000_000_000L
    fun admit(bytes: Int): Boolean {
        if (bytes > 25 * 1024 * 1024 || admitted + bytes > 50L * 1024 * 1024) return false
        admitted += bytes
        return true
    }
    fun check(bytes: Int = 0) {
        decompressed += bytes
        if (decompressed > 100L * 1024 * 1024 || System.nanoTime() > deadline) throw AppFailure("EXTRACTION_BUDGET", "Device extraction budget reached.")
    }
}
interface DigestScheduler {
    suspend fun reconcileSchedules()
    suspend fun enqueueRun(request: RunRequest): RunId
    suspend fun cancelRun(runId: RunId)
}
