package dev.kaushik.gmailsummarizer

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kaushik.gmailsummarizer.background.Scheduler
import dev.kaushik.gmailsummarizer.core.data.*
import dev.kaushik.gmailsummarizer.core.domain.*
import dev.kaushik.gmailsummarizer.core.model.*
import dev.kaushik.gmailsummarizer.core.security.Vault
import dev.kaushik.gmailsummarizer.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic data only. Covers the "Storage needs attention" screen's Retry button at the state level. */
@RunWith(AndroidJUnit4::class) class StorageRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val repo = Repository(database, Vault())
    @After fun close() { database.close() }

    private val unused = "not used by this test"
    private val mail = object : MailSource {
        override suspend fun testRead(accountId: AccountId): ConnectionCheck = error(unused)
        override suspend fun listCandidates(account: Account, since: Long, until: Long): List<MailHeader> = error(unused)
        override suspend fun readMessage(account: Account, header: MailHeader, id: Int, settings: Processing, passwords: PasswordProfile?, budget: ExtractionBudget): ParsedMail = error(unused)
        override suspend fun readMessages(account: Account, items: List<Pair<Int, MailHeader>>, settings: Processing, passwords: PasswordProfile?, budget: () -> ExtractionBudget): List<Result<ParsedMail>> = error(unused)
        override suspend fun listMailboxes(accountId: AccountId): List<String> = error(unused)
        override suspend fun findSent(account: Account, mimeId: String): Boolean = error(unused)
    }
    private val delivery = object : DigestDelivery {
        override suspend fun testSend(accountId: AccountId): ConnectionCheck = error(unused)
        override suspend fun send(account: Account, digest: DigestPayload): DeliveryOutcome = error(unused)
        override suspend fun sendNotice(account: Account, subject: String, text: String): Boolean = error(unused)
    }
    private val llm = object : LlmGateway {
        override suspend fun test(profileId: LlmProfileId): ConnectionCheck = error(unused)
        override suspend fun testConfiguration(profile: LlmProfile, apiKey: String?): ConnectionCheck = error(unused)
        override suspend fun summarize(snapshot: RunSnapshot, emails: List<ParsedMail>): SummaryResponse = error(unused)
        override suspend fun merge(snapshot: RunSnapshot, parts: List<SummaryResponse>): OverviewAndHighlights = error(unused)
    }

    @Test fun retryRecoversAfterAnUnreadableRecordIsRepaired() = runBlocking {
        val account = Account(email = "synthetic@example.com")
        repo.put(account.id, "account", account)
        val vm = withContext(Dispatchers.Main) { AppViewModel(repo, Preferences(context), Scheduler(context, repo), mail, delivery, llm) }
        assertNull(withTimeout(10_000) { vm.state.first { !it.loading } }.error)

        repo.dao.put(SecureRow(account.id, "account", ByteArray(64) { it.toByte() }))
        val failed = withTimeout(10_000) { vm.state.first { it.error != null } }
        assertTrue(failed.error!!.contains("Encrypted data could not be opened"))
        assertTrue(failed.accounts.isEmpty())

        repo.put(account.id, "account", account)
        vm.retryState()
        val recovered = withTimeout(10_000) { vm.state.first { it.error == null && it.accounts.isNotEmpty() } }
        assertEquals(account.id, recovered.accounts.single().id)
    }
}
