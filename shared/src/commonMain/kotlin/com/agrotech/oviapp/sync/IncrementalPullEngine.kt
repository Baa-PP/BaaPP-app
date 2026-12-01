package com.agrotech.oviapp.sync

import com.agrotech.oviapp.db.OviAppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

sealed interface PullOutcome {
    data object NothingNew : PullOutcome
    data object NotAuthenticated : PullOutcome
    data object NoRanchScope : PullOutcome
    data class Success(val upsertedCount: Int, val skippedPendingCount: Int = 0) : PullOutcome
    data class RetryLater(val reason: String, val cause: Throwable? = null) : PullOutcome
}

/**
 * Motor de pull incremental por `updated_at` hacia SQLite (APP-23).
 * Descarga cambios desde `GET /api/v1/animals?updated_after=...` y los mezcla en `local_animals`
 * sin sobrescribir animales que tengan mutaciones locales `PENDING`.
 */
class IncrementalPullEngine internal constructor(
    private val database: OviAppDatabase,
    private val api: SyncPullApi,
    private val pageSize: Int = DEFAULT_PAGE_SIZE,
    private val json: Json = DefaultJson,
) {
    constructor(
        database: OviAppDatabase,
        api: SyncPullApi,
        pageSize: Int = DEFAULT_PAGE_SIZE,
    ) : this(database, api, pageSize, DefaultJson)

    init {
        require(pageSize > 0) { "pageSize debe ser mayor a 0" }
    }

    private val pullMutex = Mutex()
    private val queries get() = database.oviAppDatabaseQueries

    suspend fun pullIncremental(
        ranchId: String?,
        isAuthenticated: () -> Boolean = { true },
    ): PullOutcome = pullMutex.withLock {
        if (!isAuthenticated()) {
            return@withLock PullOutcome.NotAuthenticated
        }
        val cleanRanchId = ranchId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@withLock PullOutcome.NoRanchScope

        val currentWatermark = try {
            queries.selectSyncWatermark(cleanRanchId).executeAsOneOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withLock PullOutcome.RetryLater(
                reason = e.message ?: "No se pudo leer el cursor de sincronización local.",
                cause = e,
            )
        }
        val fetchedItems = mutableListOf<RemoteAnimalSummaryDto>()

        try {
            var page = 0
            while (true) {
                val pageResponse = api.fetchAnimals(
                    updatedAfter = currentWatermark,
                    page = page,
                    size = pageSize,
                )
                fetchedItems += pageResponse.items
                page += 1
                val reachedKnownEnd = pageResponse.totalPages > 0 && page >= pageResponse.totalPages
                val reachedImplicitEnd = pageResponse.totalPages <= 0 && pageResponse.items.size < pageSize
                if (pageResponse.items.isEmpty() || reachedKnownEnd || reachedImplicitEnd) {
                    break
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SyncPullAuthException) {
            return@withLock PullOutcome.NotAuthenticated
        } catch (e: Exception) {
            return@withLock PullOutcome.RetryLater(
                reason = e.message ?: "No se pudieron descargar los cambios del servidor.",
                cause = e,
            )
        }

        if (fetchedItems.isEmpty()) {
            return@withLock PullOutcome.NothingNew
        }

        if (!isAuthenticated()) {
            return@withLock PullOutcome.NotAuthenticated
        }

        try {
            database.transactionWithResult {
                val pendingAnimalIds = collectPendingAnimalIds()
                var upserted = 0
                var skippedCount = 0
                var minSkippedInstant: Instant? = null
                var hasUnparseableTimestamp = false
                val checkpointCandidates = mutableListOf<Pair<Instant, String>>()

                for (item in fetchedItems) {
                    if (item.ranchId != cleanRanchId) continue

                    val remoteUpdated = parseInstantOrNull(item.updatedAt)
                    if (remoteUpdated == null) {
                        hasUnparseableTimestamp = true
                        continue
                    }

                    if (item.id in pendingAnimalIds) {
                        skippedCount += 1
                        if (minSkippedInstant == null || remoteUpdated < minSkippedInstant!!) {
                            minSkippedInstant = remoteUpdated
                        }
                        continue
                    }

                    val existing = queries.selectAnimalById(item.id).executeAsOneOrNull()
                    if (existing != null) {
                        if (existing.ranch_id != cleanRanchId) {
                            skippedCount += 1
                            if (minSkippedInstant == null || remoteUpdated < minSkippedInstant!!) {
                                minSkippedInstant = remoteUpdated
                            }
                            continue
                        }
                        val existingUpdated = parseInstantOrNull(existing.updated_at)
                        val serverIsOlder = existingUpdated != null && remoteUpdated < existingUpdated
                        if (!serverIsOlder) {
                            val folioOwner = queries.selectAnimalByFolio(item.ranchId, item.folioInterno)
                                .executeAsOneOrNull()
                            if (folioOwner != null && folioOwner.id != item.id) {
                                // Conflicto de arete/folio con otra fila local: omitimos sin abortar el lote
                                // y detenemos el avance del cursor antes de este registro.
                                skippedCount += 1
                                if (minSkippedInstant == null || remoteUpdated < minSkippedInstant!!) {
                                    minSkippedInstant = remoteUpdated
                                }
                                continue
                            }
                            queries.updateAnimalFromServerSummary(
                                ranchId = item.ranchId,
                                folioInterno = item.folioInterno,
                                siniigaChip = item.siniigaChip,
                                registroUno = item.registroUno,
                                breed = item.breed,
                                color = item.color,
                                sex = item.sex,
                                birthDate = item.birthDate,
                                weaningDate = item.weaningDate,
                                sireId = item.sireId,
                                damId = item.damId,
                                entryReason = item.entryReason,
                                criadorName = item.criador,
                                photoS3Key = item.photoS3Key ?: existing.photo_s3_key,
                                mortalityDate = item.mortalityDate,
                                mortalityCause = item.mortalityCause,
                                lifeStage = item.lifeStage,
                                reproductiveStatus = item.reproductiveStatus,
                                status = item.status,
                                updatedAt = item.updatedAt,
                                id = item.id,
                            )
                            upserted += 1
                        }
                    } else {
                        val folioOwner = queries.selectAnimalByFolio(item.ranchId, item.folioInterno)
                            .executeAsOneOrNull()
                        if (folioOwner != null && folioOwner.id != item.id) {
                            skippedCount += 1
                            if (minSkippedInstant == null || remoteUpdated < minSkippedInstant!!) {
                                minSkippedInstant = remoteUpdated
                            }
                            continue
                        }
                        queries.insertAnimal(
                            id = item.id,
                            ranch_id = item.ranchId,
                            folio_interno = item.folioInterno,
                            siniiga_chip = item.siniigaChip,
                            registro_uno = item.registroUno,
                            adn = null,
                            breed = item.breed,
                            color = item.color,
                            sex = item.sex,
                            birth_date = item.birthDate,
                            weaning_date = item.weaningDate,
                            parturition_type = "SIMPLE",
                            conception_method = "MN",
                            sire_id = item.sireId,
                            dam_id = item.damId,
                            external_sire_folio = null,
                            external_dam_folio = null,
                            entry_reason = item.entryReason,
                            criador_name = item.criador,
                            photo_s3_key = item.photoS3Key,
                            birth_event_id = null,
                            mortality_date = item.mortalityDate,
                            mortality_cause = item.mortalityCause,
                            life_stage = item.lifeStage,
                            reproductive_status = item.reproductiveStatus,
                            status = item.status,
                            updated_at = item.updatedAt,
                        )
                        upserted += 1
                    }
                    checkpointCandidates += remoteUpdated to item.updatedAt
                }

                // Solo avanzamos el cursor hasta antes del cambio omitido más antiguo y nunca si hubo timestamps inválidos.
                val currentWatermarkInstant = currentWatermark?.let(::parseInstantOrNull)
                val safeNewWatermark = if (hasUnparseableTimestamp) {
                    null
                } else {
                    checkpointCandidates
                        .filter { (ts, _) -> minSkippedInstant == null || ts < minSkippedInstant!! }
                        .maxByOrNull { (ts, _) -> ts }
                        ?.takeIf { (ts, _) -> currentWatermarkInstant == null || ts > currentWatermarkInstant }
                        ?.second
                }

                if (safeNewWatermark != null) {
                    queries.upsertSyncWatermark(
                        ranchId = cleanRanchId,
                        lastPulledUpdatedAt = safeNewWatermark,
                    )
                }

                if (upserted == 0 && skippedCount == 0) {
                    PullOutcome.NothingNew
                } else {
                    PullOutcome.Success(upsertedCount = upserted, skippedPendingCount = skippedCount)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PullOutcome.RetryLater(
                reason = e.message ?: "Error al guardar los cambios descargados en SQLite.",
                cause = e,
            )
        }
    }

    private fun collectPendingAnimalIds(): Set<String> {
        val ids = mutableSetOf<String>()
        val pendingRows = queries.selectPendingSyncEventsPayloads().executeAsList()
        for (row in pendingRows) {
            val obj = runCatching { json.parseToJsonElement(row.payload_json) as? JsonObject }.getOrNull()
                ?: continue
            obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { ids += it }
            obj["animalId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { ids += it }
            obj["damId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { ids += it }
            val lambs = obj["lambs"] as? JsonArray
            lambs?.forEach { elem ->
                val lambObj = elem as? JsonObject ?: return@forEach
                lambObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { ids += it }
            }
        }
        return ids
    }

    private fun parseInstantOrNull(raw: String): Instant? =
        runCatching { Instant.parse(raw) }.getOrNull()

    companion object {
        const val DEFAULT_PAGE_SIZE = 50
        private val DefaultJson = Json { ignoreUnknownKeys = true }
    }
}
