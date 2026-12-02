package com.agrotech.oviapp.sync

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOne
import com.agrotech.oviapp.db.OviAppDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

enum class SyncEntityType { ANIMAL, BIRTH_EVENT, WEIGHT_MEASUREMENT, WEANING }

enum class SyncOperation { CREATE, UPDATE }

enum class SyncStatus { PENDING, SYNCED }

/** Cambio hecho en el celular que todavía tiene que llegar al servidor (POST /api/v1/sync/batch). */
data class PendingMutation(
    val mutationId: String,
    val entityType: SyncEntityType,
    val operation: SyncOperation,
    val occurredAt: String,
    val payloadJson: String,
    val localPhotoPath: String?,
    val sequence: Long = 0L,
)

/**
 * Cola de salida offline-first. Toda escritura local pasa por [writeAndEnqueue]: el dato y su mutación
 * se guardan en una sola transacción de SQLite, así nunca hay un dato sin sincronizar que el motor de
 * sincronización no conozca, ni una mutación que apunte a un dato que no se guardó.
 */
class PendingSyncQueue(
    private val database: OviAppDatabase,
    private val nowMillis: () -> Long = ::currentTimeMillis,
    private val newMutationId: () -> String = { UuidV7.generate(nowMillis()) },
    private val currentAccountId: () -> String? = { null },
    private val allowUnownedWrites: Boolean = false,
) {
    private val queries get() = database.oviAppDatabaseQueries

    fun writeAndEnqueue(
        entityType: SyncEntityType,
        operation: SyncOperation,
        payloadJson: String,
        localPhotoPath: String? = null,
        accountId: String? = currentAccountId(),
        write: () -> Unit,
    ): PendingMutation = database.transactionWithResult {
        write()
        enqueue(entityType, operation, payloadJson, localPhotoPath, accountId)
    }

    /**
     * Como [writeAndEnqueue], pero [write] devuelve cuántas filas cambió y la mutación solo se encola si
     * cambió alguna. Sirve para escrituras con guarda (p. ej. `WHERE status = 'ACTIVE'`): si otra escritura
     * ganó la carrera, no se manda al servidor un payload viejo que la pisaría. Devuelve null si no cambió nada.
     */
    fun writeAndEnqueueIfChanged(
        entityType: SyncEntityType,
        operation: SyncOperation,
        payloadJson: String,
        localPhotoPath: String? = null,
        accountId: String? = currentAccountId(),
        write: () -> Long,
    ): PendingMutation? = database.transactionWithResult {
        if (write() == 0L) null else enqueue(entityType, operation, payloadJson, localPhotoPath, accountId)
    }

    /**
     * Filas que cambió la última escritura en esta conexión; los UPDATE de SQLDelight no lo devuelven.
     * Se usa dentro del bloque de [writeAndEnqueueIfChanged], justo después del UPDATE con guarda.
     */
    fun changedRows(): Long = queries.changedRows().executeAsOne()

    private fun normalizeAccountId(accountId: String?): String? =
        accountId?.trim()?.takeIf { it.isNotEmpty() }

    private fun enqueue(
        entityType: SyncEntityType,
        operation: SyncOperation,
        payloadJson: String,
        localPhotoPath: String?,
        accountId: String?,
    ): PendingMutation {
        val owner = normalizeAccountId(accountId)
        check(allowUnownedWrites || owner != null) {
            "Se requiere una cuenta activa (accountId) para encolar mutaciones de sincronización."
        }
        val mutation = PendingMutation(
            mutationId = newMutationId(),
            entityType = entityType,
            operation = operation,
            occurredAt = IsoTimestamp.format(nowMillis()),
            payloadJson = payloadJson,
            localPhotoPath = localPhotoPath,
        )
        queries.insertSyncEvent(
            mutation_id = mutation.mutationId,
            entity_type = mutation.entityType.name,
            operation = mutation.operation.name,
            occurred_at = mutation.occurredAt,
            payload_json = mutation.payloadJson,
            local_photo_path = mutation.localPhotoPath,
            account_id = owner,
        )
        val assignedSequence = queries.selectSyncSequenceByMutationId(mutation.mutationId).executeAsOne()
        return mutation.copy(sequence = assignedSequence)
    }

    /** Mutaciones PENDING en orden FIFO: el orden en que se escribieron en este celular. */
    fun pending(): List<PendingMutation> =
        queries.selectPendingSyncEvents().executeAsList().map {
            PendingMutation(
                mutationId = it.mutation_id,
                entityType = SyncEntityType.valueOf(it.entity_type),
                operation = SyncOperation.valueOf(it.operation),
                occurredAt = it.occurred_at,
                payloadJson = it.payload_json,
                localPhotoPath = it.local_photo_path,
                sequence = it.sequence,
            )
        }

    /** Mutaciones PENDING de la cuenta activa; filas sin dueño o de otra cuenta nunca se suben. */
    fun pendingForAccount(accountId: String?): List<PendingMutation> {
        val owner = normalizeAccountId(accountId) ?: return emptyList()
        return queries.selectPendingSyncEventsByAccount(owner).executeAsList().map {
            PendingMutation(
                mutationId = it.mutation_id,
                entityType = SyncEntityType.valueOf(it.entity_type),
                operation = SyncOperation.valueOf(it.operation),
                occurredAt = it.occurred_at,
                payloadJson = it.payload_json,
                localPhotoPath = it.local_photo_path,
                sequence = it.sequence,
            )
        }
    }

    fun pendingCount(): Long = queries.countPendingSyncEvents().executeAsOne()

    fun pendingCountForAccount(accountId: String?): Long {
        val owner = normalizeAccountId(accountId) ?: return 0L
        return queries.countPendingSyncEventsByAccount(owner).executeAsOne()
    }

    fun unownedPendingCount(): Long =
        queries.countUnownedPendingSyncEvents().executeAsOne()

    fun observePendingCountForAccount(
        accountId: String?,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): Flow<Long> {
        val owner = normalizeAccountId(accountId) ?: return flowOf(0L)
        return queries.countPendingSyncEventsByAccount(owner)
            .asFlow()
            .mapToOne(dispatcher)
            .distinctUntilChanged()
    }

    fun observeUnownedPendingCount(
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): Flow<Long> =
        queries.countUnownedPendingSyncEvents()
            .asFlow()
            .mapToOne(dispatcher)
            .distinctUntilChanged()

    /**
     * Acción explícita de recuperación para capturas previas a la migración (account_id NULL).
     * Nunca se llama automáticamente en login.
     */
    fun claimUnownedPendingForAccount(accountId: String): Long {
        val owner = normalizeAccountId(accountId)
            ?: throw IllegalArgumentException("accountId no puede estar vacío")
        return database.transactionWithResult {
            queries.claimUnownedPendingSyncEvents(owner)
            changedRows()
        }
    }

    fun markSynced(mutationIds: Collection<String>) {
        database.transaction {
            mutationIds.forEach { queries.markSyncEventCompleted(it) }
        }
    }

    fun updatePayloadJson(
        mutationId: String,
        payloadJson: String,
        expectedLocalPhotoPath: String?,
    ) {
        database.transaction {
            queries.updateSyncEventPayload(
                payloadJson = payloadJson,
                mutationId = mutationId,
                expectedLocalPhotoPath = expectedLocalPhotoPath,
            )
            check(changedRows() > 0L) {
                "La fotografía local cambió antes de guardar el s3Key para $mutationId"
            }
        }
    }

    fun markSyncedAndPersistAnimalPhotos(
        mutationIds: Collection<String>,
        animalPhotoUpdates: List<Triple<String, String, Long>>,
    ) {
        database.transaction {
            animalPhotoUpdates.forEach { (animalId, photoS3Key, sequence) ->
                queries.updateAnimalPhotoS3Key(
                    photoS3Key = photoS3Key,
                    sequence = sequence,
                    id = animalId,
                )
                if (changedRows() == 0L) {
                    val existing = queries.selectAnimalById(animalId).executeAsOneOrNull()
                    val rejectedAsOlder = existing != null && existing.photo_sequence > sequence
                    check(rejectedAsOlder) {
                        "No se pudo persistir photo_s3_key en local_animals para $animalId"
                    }
                }
            }
            mutationIds.forEach { queries.markSyncEventCompleted(it) }
        }
    }
}
