package dev.kaushik.gmailsummarizer.core.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "secure_records") data class SecureRow(@PrimaryKey val id: String, val kind: String, val payload: ByteArray)
@Entity(tableName = "runs", indices = [Index("accountId"), Index(value = ["slot"], unique = true)])
data class RunRow(@PrimaryKey val id: String, val accountId: String, val stage: String, val created: Long, val updated: Long, val snapshot: ByteArray, val slot: String? = null, val status: String = "", val cancelled: Boolean = false, val attempts: Int = 0, val llmRequests: Int = 0)
@Entity(tableName = "spool") data class SpoolRow(@PrimaryKey val runId: String, val created: Long, val payload: ByteArray, val complete: Boolean = false)
@Entity(tableName = "batches", primaryKeys = ["runId", "batchId"]) data class BatchRow(val runId: String, val batchId: String, val payload: ByteArray)
@Entity(tableName = "outbox", indices = [Index("accountId"), Index(value = ["runId"], unique = true)])
data class OutboxRow(@PrimaryKey val id: String, val runId: String, val accountId: String, val state: String, val created: Long, val payload: ByteArray)
@Entity(tableName = "processed", primaryKeys = ["accountId", "identity"]) data class ProcessedRow(val accountId: String, val identity: String, val digestId: String, val sent: Long)
@Entity(tableName = "reservations", primaryKeys = ["accountId", "identity"]) data class ReservationRow(val accountId: String, val identity: String, val outboxId: String)
@Entity(tableName = "slots") data class SlotClaim(@PrimaryKey val id: String, val runId: String, val accountId: String)
@Entity(tableName = "leases") data class LeaseRow(@PrimaryKey val id: String = "pipeline", val owner: String, val expires: Long)

@Dao interface AppDao {
    @Query("SELECT * FROM secure_records WHERE kind = :kind") fun observeRecords(kind: String): Flow<List<SecureRow>>
    @Query("SELECT * FROM secure_records WHERE kind = :kind") suspend fun records(kind: String): List<SecureRow>
    @Query("SELECT * FROM secure_records WHERE id = :id") suspend fun record(id: String): SecureRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(row: SecureRow)
    @Query("DELETE FROM secure_records WHERE id = :id") suspend fun deleteRecord(id: String)
    @Query("SELECT * FROM runs ORDER BY created DESC") fun observeRuns(): Flow<List<RunRow>>
    @Query("SELECT * FROM runs WHERE id = :id") suspend fun run(id: String): RunRow?
    @Query("SELECT * FROM runs WHERE accountId = :account ORDER BY created DESC") suspend fun accountRuns(account: String): List<RunRow>
    @Query("SELECT * FROM runs") suspend fun runs(): List<RunRow>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertRun(row: RunRow)
    @Update suspend fun updateRun(row: RunRow)
    @Query("DELETE FROM runs WHERE id = :id") suspend fun deleteRun(id: String)
    @Query("SELECT * FROM spool WHERE runId = :id") suspend fun spool(id: String): SpoolRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putSpool(row: SpoolRow)
    @Query("DELETE FROM spool WHERE runId = :id") suspend fun deleteSpool(id: String)
    @Query("DELETE FROM spool WHERE created < :before") suspend fun expireSpool(before: Long)
    @Query("SELECT * FROM batches WHERE runId = :runId AND batchId = :batchId") suspend fun batch(runId: String, batchId: String): BatchRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putBatch(row: BatchRow)
    @Query("DELETE FROM batches WHERE runId = :id") suspend fun deleteBatches(id: String)
    @Query("SELECT * FROM outbox WHERE runId = :id") suspend fun outbox(id: String): OutboxRow?
    @Query("SELECT * FROM outbox WHERE state = 'Sending'") suspend fun sending(): List<OutboxRow>
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun insertOutbox(row: OutboxRow)
    @Query("UPDATE outbox SET state = :next WHERE id = :id AND state = :expected") suspend fun transition(id: String, expected: String, next: String): Int
    @Update suspend fun updateOutbox(row: OutboxRow)
    @Query("DELETE FROM outbox WHERE runId = :id") suspend fun deleteOutbox(id: String)
    @Query("SELECT EXISTS(SELECT 1 FROM processed WHERE accountId = :account AND identity = :identity)") suspend fun processed(account: String, identity: String): Boolean
    @Query("SELECT * FROM reservations WHERE accountId = :account AND identity = :identity") suspend fun reservation(account: String, identity: String): ReservationRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putProcessed(rows: List<ProcessedRow>)
    @Insert(onConflict = OnConflictStrategy.ABORT) suspend fun reserve(rows: List<ReservationRow>)
    @Query("DELETE FROM reservations WHERE outboxId = :id") suspend fun releaseReservations(id: String)
    @Query("DELETE FROM processed WHERE accountId = :id") suspend fun clearProcessed(id: String)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun claimSlot(row: SlotClaim): Long
    @Query("SELECT * FROM slots WHERE id = :id") suspend fun slot(id: String): SlotClaim?
    @Query("SELECT id FROM slots WHERE accountId = :id") suspend fun slotIds(id: String): List<String>
    @Query("DELETE FROM slots WHERE accountId = :id") suspend fun deleteSlots(id: String)
    @Query("SELECT * FROM leases WHERE id = 'pipeline'") suspend fun lease(): LeaseRow?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putLease(row: LeaseRow)
    @Query("DELETE FROM leases WHERE owner = :id") suspend fun releaseLease(id: String)
}
@Database(entities = [SecureRow::class, RunRow::class, SpoolRow::class, BatchRow::class, OutboxRow::class, ProcessedRow::class, ReservationRow::class, SlotClaim::class, LeaseRow::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() { abstract fun dao(): AppDao }
