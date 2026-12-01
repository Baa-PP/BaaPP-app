package com.agrotech.oviapp.sync

import com.agrotech.oviapp.media.MediaUploadApi
import com.agrotech.oviapp.media.MediaUploadAuthException
import com.agrotech.oviapp.media.PresignedUploadRequest
import com.agrotech.oviapp.photos.LocalPhotoFileOps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

sealed interface SyncOutcome {
    data object NothingToSync : SyncOutcome
    data object NotAuthenticated : SyncOutcome
    data class Success(
        val syncedCount: Int,
        val failedCount: Int = 0,
        val missingPhotoCount: Int = 0,
    ) : SyncOutcome
    data class RetryLater(val reason: String, val cause: Throwable? = null) : SyncOutcome
}

/**
 * Motor de sincronización offline-first (APP-21 / APP-22).
 * Lee las mutaciones `PENDING` de [PendingSyncQueue] en orden FIFO, sube fotografías pendientes
 * a S3 mediante URL pre-firmada adjuntando el `s3Key` al payload, envía los lotes a
 * `POST /api/v1/sync/batch` y marca `SYNCED` únicamente los `mutation_id` confirmados.
 */
class OfflineSyncEngine internal constructor(
    private val queue: PendingSyncQueue,
    private val api: SyncBatchApi,
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val json: Json = DefaultJson,
    private val pendingProvider: () -> List<PendingMutation> = { queue.pending() },
    private val mediaUploadApi: MediaUploadApi? = null,
    private val readPhotoBytes: (String) -> ByteArray? = LocalPhotoFileOps::readBytes,
    private val onPhotoSynced: ((String) -> Unit)? = null,
) {
    constructor(
        queue: PendingSyncQueue,
        api: SyncBatchApi,
        batchSize: Int = DEFAULT_BATCH_SIZE,
        pendingProvider: () -> List<PendingMutation> = { queue.pending() },
        mediaUploadApi: MediaUploadApi? = null,
        readPhotoBytes: (String) -> ByteArray? = LocalPhotoFileOps::readBytes,
        onPhotoSynced: ((String) -> Unit)? = null,
    ) : this(
        queue = queue,
        api = api,
        batchSize = batchSize,
        json = DefaultJson,
        pendingProvider = pendingProvider,
        mediaUploadApi = mediaUploadApi,
        readPhotoBytes = readPhotoBytes,
        onPhotoSynced = onPhotoSynced,
    )

    init {
        require(batchSize > 0) { "batchSize debe ser mayor a 0" }
    }

    private val syncMutex = Mutex()

    suspend fun syncPending(isAuthenticated: () -> Boolean = { true }): SyncOutcome =
        syncMutex.withLock {
            if (!isAuthenticated()) {
                return@withLock SyncOutcome.NotAuthenticated
            }

            val pending = pendingProvider()
            if (pending.isEmpty()) {
                return@withLock SyncOutcome.NothingToSync
            }

            var totalSynced = 0
            var totalFailed = 0
            var missingPhotoCount = 0
            val deferredEntityIds = mutableSetOf<String>()
            val uploadedKeysByPath = mutableMapOf<String, String>()
            for (mutation in pending) {
                val path = mutation.localPhotoPath?.takeIf { it.isNotBlank() } ?: continue
                val existingKey = extractUploadedS3Key(parsePayload(mutation.payloadJson))
                if (existingKey != null) {
                    uploadedKeysByPath[path] = existingKey
                }
            }

            for (chunk in pending.chunked(batchSize)) {
                val dtoList = ArrayList<SyncBatchMutationDto>(chunk.size)
                val sentMutations = ArrayList<PendingMutation>(chunk.size)
                for (mutation in chunk) {
                    var payloadElement = parsePayload(mutation.payloadJson)
                    val entityIds = extractEntityIds(payloadElement)
                    if (entityIds.any { it in deferredEntityIds }) {
                        deferredEntityIds += entityIds
                        continue
                    }

                    val photoPath = mutation.localPhotoPath?.takeIf { it.isNotBlank() }
                    if (photoPath != null && mediaUploadApi != null && !hasUploadedS3Key(payloadElement)) {
                        val cachedKey = uploadedKeysByPath[photoPath]
                        val s3Key = if (cachedKey != null) {
                            cachedKey
                        } else {
                            val photoBytes = try {
                                readPhotoBytes(photoPath)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                return@withLock SyncOutcome.RetryLater(
                                    reason = e.message ?: "Error al leer la fotografía local.",
                                    cause = e,
                                )
                            }
                            if (photoBytes == null || photoBytes.isEmpty()) {
                                // Diferimos esta mutación y sus dependientes sin bloquear mutaciones
                                // independientes ni el pull incremental.
                                missingPhotoCount += 1
                                deferredEntityIds += entityIds
                                continue
                            }
                            val contentType = detectContentType(photoPath, photoBytes)
                            val category = categoryFor(mutation.entityType)
                            try {
                                val presigned = mediaUploadApi.requestPresignedUpload(
                                    PresignedUploadRequest(
                                        contentType = contentType,
                                        sizeBytes = photoBytes.size.toLong(),
                                        category = category,
                                    ),
                                )
                                mediaUploadApi.uploadToPresignedUrl(
                                    uploadUrl = presigned.uploadUrl,
                                    contentType = contentType,
                                    bytes = photoBytes,
                                )
                                presigned.s3Key.also { uploadedKeysByPath[photoPath] = it }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: MediaUploadAuthException) {
                                return@withLock SyncOutcome.NotAuthenticated
                            } catch (e: Exception) {
                                return@withLock SyncOutcome.RetryLater(
                                    reason = e.message ?: "No se pudo subir la fotografía a S3.",
                                    cause = e,
                                )
                            }
                        }
                        payloadElement = attachS3Key(payloadElement, mutation.entityType, s3Key)
                        try {
                            queue.updatePayloadJson(
                                mutationId = mutation.mutationId,
                                payloadJson = json.encodeToString(JsonElement.serializer(), payloadElement),
                                expectedLocalPhotoPath = photoPath,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            return@withLock SyncOutcome.RetryLater(
                                reason = e.message ?: "No se pudo guardar el s3Key en la cola local.",
                                cause = e,
                            )
                        }
                    }

                    sentMutations += mutation
                    dtoList += SyncBatchMutationDto(
                        mutationId = mutation.mutationId,
                        entityType = mutation.entityType.name,
                        operation = mutation.operation.name,
                        occurredAt = mutation.occurredAt,
                        payload = payloadElement,
                    )
                }

                if (dtoList.isEmpty()) {
                    continue
                }

                val sentIds = sentMutations.mapTo(mutableSetOf()) { it.mutationId }

                val response = try {
                    api.sendBatch(SyncBatchRequest(mutations = dtoList))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SyncBatchAuthException) {
                    return@withLock SyncOutcome.NotAuthenticated
                } catch (e: Exception) {
                    return@withLock SyncOutcome.RetryLater(
                        reason = e.message ?: "No se pudo enviar el lote de sincronización.",
                        cause = e,
                    )
                }

                val syncedIds = response.resolvedSyncedIds(sentIds)
                if (syncedIds.isNotEmpty()) {
                    val animalPhotoUpdates = mutableListOf<Triple<String, String, Long>>()
                    for (idx in sentMutations.indices) {
                        val mutation = sentMutations[idx]
                        if (mutation.mutationId !in syncedIds) continue
                        extractAnimalPhotoUpdate(mutation, dtoList[idx].payload)?.let {
                            animalPhotoUpdates += it
                        }
                    }

                    try {
                        queue.markSyncedAndPersistAnimalPhotos(
                            mutationIds = syncedIds,
                            animalPhotoUpdates = animalPhotoUpdates,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        return@withLock SyncOutcome.RetryLater(
                            reason = e.message ?: "No se pudo confirmar la sincronización en la base local.",
                            cause = e,
                        )
                    }

                    totalSynced += syncedIds.size
                    onPhotoSynced?.let { cleanup ->
                        for (mutation in sentMutations) {
                            if (mutation.mutationId in syncedIds) {
                                mutation.localPhotoPath?.takeIf { it.isNotBlank() }?.let { path ->
                                    runCatching { cleanup(path) }
                                }
                            }
                        }
                    }
                }

                val failed = response.failedResults(sentIds)
                totalFailed += failed.size

                // Si cualquier mutación del lote quedó sin confirmar, conservamos las ya marcadas
                // y devolvemos RetryLater antes de avanzar a lotes posteriores.
                if (syncedIds.size < sentIds.size) {
                    val detail = failed.firstOrNull()?.error
                        ?: "El servidor no confirmó todas las mutaciones del lote."
                    return@withLock SyncOutcome.RetryLater(reason = detail)
                }
            }

            SyncOutcome.Success(
                syncedCount = totalSynced,
                failedCount = totalFailed,
                missingPhotoCount = missingPhotoCount,
            )
        }

    private fun extractEntityIds(payload: JsonElement): Set<String> {
        val obj = payload as? JsonObject ?: return emptySet()
        val ids = mutableSetOf<String>()
        obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { ids += it }
        obj["animalId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { ids += it }
        obj["damId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { ids += it }
        val lambs = obj["lambs"] as? JsonArray
        lambs?.forEach { elem ->
            val lambObj = elem as? JsonObject ?: return@forEach
            lambObj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { ids += it }
        }
        return ids
    }

    private fun extractAnimalPhotoUpdate(
        mutation: PendingMutation,
        payload: JsonElement,
    ): Triple<String, String, Long>? {
        if (mutation.entityType != SyncEntityType.ANIMAL) return null
        val obj = payload as? JsonObject ?: return null
        val s3Key = (obj["photoS3Key"] ?: obj["s3Key"])?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() } ?: return null
        val animalId = (obj["id"] ?: obj["animalId"])?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() } ?: return null
        return Triple(animalId, s3Key, mutation.sequence)
    }

    private fun parsePayload(payloadJson: String): JsonElement =
        try {
            json.parseToJsonElement(payloadJson)
        } catch (_: Exception) {
            JsonPrimitive(payloadJson)
        }

    private fun extractUploadedS3Key(payload: JsonElement): String? {
        val obj = payload as? JsonObject ?: return null
        return listOf("s3Key", "photoS3Key", "evidencePhotoS3Key").firstNotNullOfOrNull { key ->
            obj[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }
    }

    private fun hasUploadedS3Key(payload: JsonElement): Boolean =
        extractUploadedS3Key(payload) != null

    private fun attachS3Key(
        payload: JsonElement,
        entityType: SyncEntityType,
        s3Key: String,
    ): JsonElement {
        val obj = payload as? JsonObject ?: return payload
        val updated = obj.toMutableMap()
        updated["s3Key"] = JsonPrimitive(s3Key)
        when (entityType) {
            SyncEntityType.BIRTH_EVENT -> updated["evidencePhotoS3Key"] = JsonPrimitive(s3Key)
            SyncEntityType.ANIMAL -> updated["photoS3Key"] = JsonPrimitive(s3Key)
            else -> Unit
        }
        return JsonObject(updated)
    }

    private fun categoryFor(entityType: SyncEntityType): String =
        when (entityType) {
            SyncEntityType.BIRTH_EVENT -> "births"
            SyncEntityType.ANIMAL -> "animals"
            else -> "general"
        }

    private fun detectContentType(path: String, bytes: ByteArray): String {
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp"
        }
        if (bytes.size >= 4 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() &&
            bytes[3] == 'G'.code.toByte()
        ) {
            return "image/png"
        }
        if (bytes.size >= 2 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte()
        ) {
            return "image/jpeg"
        }
        return when (path.substringAfterLast('.', "").lowercase()) {
            "webp" -> "image/webp"
            "png" -> "image/png"
            else -> "image/jpeg"
        }
    }

    companion object {
        const val DEFAULT_BATCH_SIZE = 50
        private val DefaultJson = Json { ignoreUnknownKeys = true }
    }
}
