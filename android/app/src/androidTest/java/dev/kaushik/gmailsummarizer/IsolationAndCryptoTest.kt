package dev.kaushik.gmailsummarizer

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kaushik.gmailsummarizer.core.data.*
import dev.kaushik.gmailsummarizer.core.model.*
import dev.kaushik.gmailsummarizer.core.security.Vault
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class) class IsolationAndCryptoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val vault = Vault()
    private val repo = Repository(database, vault)
    @After fun close() { database.close() }
    @Test fun threeAccountsHaveSeparateStateAndNoImplicitPasswordProfile() = runBlocking {
        val accounts = (1..3).map { Account(email = "synthetic$it@example.com") }
        for (account in accounts) repo.saveAccount(account, "abcdefghijklmnop")
        assertEquals(3, repo.accounts().size)
        assertTrue(repo.accounts().all { it.passwordProfileId == null })
        val provider = "same-provider-message"
        val one = vault.identity(accounts[0].id, provider)
        val two = vault.identity(accounts[1].id, provider)
        repo.dao.putProcessed(listOf(ProcessedRow(accounts[0].id, one, "digest", 1)))
        assertNotEquals(one, two)
        assertTrue(repo.dao.processed(accounts[0].id, one))
        assertFalse(repo.dao.processed(accounts[1].id, two))
        val stored = repo.dao.record(accounts[0].credentialRef)!!
        assertFalse(String(stored.payload, Charsets.ISO_8859_1).contains("abcdefghijklmnop"))
    }
    @Test fun nonceIsFreshAndRecordBindingPreventsCiphertextSwap() {
        val first = vault.encrypt("record-a", "private content")
        val second = vault.encrypt("record-a", "private content")
        assertFalse(first.contentEquals(second))
        assertEquals("private content", vault.decrypt("record-a", first))
        assertThrows(Exception::class.java) { vault.decrypt("record-b", first) }
    }
    @Test fun uncertainCoverageIsReservedWithoutClaimingDelivery() = runBlocking {
        val account = Account(email = "test@example.com")
        val identity = vault.identity(account.id, "uid-1")
        repo.dao.reserve(listOf(ReservationRow(account.id, identity, "uncertain-outbox")))
        assertFalse(repo.dao.processed(account.id, identity))
        assertEquals("uncertain-outbox", repo.dao.reservation(account.id, identity)?.outboxId)
        repo.dao.releaseReservations("uncertain-outbox")
        assertNull(repo.dao.reservation(account.id, identity))
    }
    @Test fun slotClaimSurvivesDigestHistoryDeletion() = runBlocking {
        assertTrue(repo.dao.claimSlot(SlotClaim("account:2026-12-14:zone", "run", "account")) != -1L)
        assertEquals(-1L, repo.dao.claimSlot(SlotClaim("account:2026-12-14:zone", "other-run", "account")))
        repo.dao.deleteRun("run")
        assertEquals("run", repo.dao.slot("account:2026-12-14:zone")?.runId)
    }
}
