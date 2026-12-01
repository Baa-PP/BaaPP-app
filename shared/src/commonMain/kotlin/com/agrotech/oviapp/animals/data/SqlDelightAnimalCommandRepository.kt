package com.agrotech.oviapp.animals.data

import com.agrotech.oviapp.animals.domain.model.AnimalFormState
import com.agrotech.oviapp.animals.domain.model.AnimalSaveResult
import com.agrotech.oviapp.animals.domain.repository.AnimalCommandRepository
import com.agrotech.oviapp.auth.domain.SessionAuthorizationGuard
import com.agrotech.oviapp.auth.domain.SessionAuthorizationResult
import com.agrotech.oviapp.auth.domain.SessionStorage
import com.agrotech.oviapp.auth.domain.SessionWriteAction
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.disposal.AnimalUpdatePayload
import com.agrotech.oviapp.domain.model.Animal
import com.agrotech.oviapp.domain.model.AnimalStatus
import com.agrotech.oviapp.domain.model.Sex
import com.agrotech.oviapp.domain.model.UuidV7
import com.agrotech.oviapp.domain.model.currentEpochMillis
import com.agrotech.oviapp.sync.IsoTimestamp
import com.agrotech.oviapp.sync.PendingSyncQueue
import com.agrotech.oviapp.sync.SyncEntityType
import com.agrotech.oviapp.sync.SyncOperation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

@Serializable
private data class AnimalCreateSyncPayload(
    val id: String,
    val folioInterno: String,
    val siniigaChip: String? = null,
    val registroUno: String? = null,
    val adn: String? = null,
    val breed: String,
    val color: String,
    val sex: String,
    val birthDate: String,
    val weaningDate: String? = null,
    val entryReason: String,
    val criador: String? = null,
    val parturitionType: String,
    val conceptionMethod: String,
    val sireId: String? = null,
    val damId: String? = null,
    val externalSireFolio: String? = null,
    val externalDamFolio: String? = null,
    val lifeStage: String,
    val reproductiveStatus: String,
    val status: String = AnimalStatus.ACTIVE.name,
    val mortalityDate: String? = null,
    val mortalityCause: String? = null,
    val lifeStageAtDeath: String? = null,
    val photoS3Key: String? = null,
)

class SqlDelightAnimalCommandRepository(
    private val database: OviAppDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clockMillis: () -> Long = ::currentEpochMillis,
    private val sessionStorage: SessionStorage
) : AnimalCommandRepository {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val syncQueue = PendingSyncQueue(
        database = database,
        nowMillis = clockMillis,
        currentAccountId = { SessionAuthorizationGuard.normalizeAccountId(sessionStorage.getSession()?.username) },
    )

    private class SessionChangedDuringSaveException : Exception()

    override suspend fun saveAnimalOffline(formState: AnimalFormState): AnimalSaveResult = withContext(ioDispatcher) {
        val validationError = formState.validate()
        if (validationError != null) {
            return@withContext AnimalSaveResult.ValidationError(validationError)
        }

        val isEdit = !formState.id.isNullOrBlank()
        val auth = when (
            val guard = SessionAuthorizationGuard.authorizeWrite(
                sessionStorage = sessionStorage,
                targetRanchId = formState.ranchId,
                action = if (isEdit) SessionWriteAction.EDIT_GENERAL else SessionWriteAction.CAPTURE,
                missingSessionMessage = "No hay una cuenta activa para registrar el cambio.",
                deniedPermissionMessage = if (isEdit) {
                    "No tienes permiso para editar registros de ejemplares."
                } else {
                    "No tienes permiso para registrar nuevos ejemplares."
                },
                deniedRanchMessage = "El ejemplar está fuera del rancho autorizado.",
            )
        ) {
            is SessionAuthorizationResult.Authorized -> guard
            is SessionAuthorizationResult.DeniedPermission ->
                return@withContext AnimalSaveResult.ValidationError(guard.message)
            is SessionAuthorizationResult.DeniedRanchScope ->
                return@withContext AnimalSaveResult.Error(guard.message)
        }
        val capturedAccountId = auth.accountId

        val targetFolio = formState.folioInterno.trim()
        val cleanSiniiga = formState.siniigaChip?.trim()?.takeIf { it.isNotEmpty() }
        val cleanRegistroUno = formState.registroUno?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdn = formState.adn?.trim()?.takeIf { it.isNotEmpty() }
        val cleanColor = formState.color.trim()
        val cleanBirthDate = formState.birthDate.trim()
        val cleanWeaningDate = formState.weaningDate?.trim()?.takeIf { it.isNotEmpty() }
        val cleanExtSire = formState.externalSireFolio?.trim()?.takeIf { it.isNotEmpty() }
        val cleanExtDam = formState.externalDamFolio?.trim()?.takeIf { it.isNotEmpty() }
        val cleanCriador = formState.criadorName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanSireId = formState.sireId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanDamId = formState.damId?.trim()?.takeIf { it.isNotEmpty() }

        val animalId = if (isEdit) formState.id!! else UuidV7.generate()
        val occurredAt = IsoTimestamp.format(clockMillis())

        try {
            database.transactionWithResult<AnimalSaveResult> {
                val queries = database.oviAppDatabaseQueries
                val existingByFolio = queries
                    .selectAnimalByFolio(formState.ranchId, targetFolio)
                    .executeAsOneOrNull()
                if (existingByFolio != null && existingByFolio.id != animalId) {
                    return@transactionWithResult AnimalSaveResult.DuplicateFolio(
                        "Ya existe un ejemplar con el arete '$targetFolio' en este rancho."
                    )
                }

                if (cleanSiniiga != null) {
                    val existingByChip = queries.selectAnimalBySiniigaChip(cleanSiniiga).executeAsOneOrNull()
                    if (existingByChip != null && existingByChip != animalId) {
                        return@transactionWithResult AnimalSaveResult.ValidationError(
                            "Ya existe un ejemplar con el chip SINIIGA '$cleanSiniiga'."
                        )
                    }
                }

                val existingAnimal = if (isEdit) {
                    val row = queries.selectAnimalById(animalId).executeAsOneOrNull()
                        ?: return@transactionWithResult AnimalSaveResult.Error("No se encontró el ejemplar a editar.")
                    if (row.ranch_id != formState.ranchId) {
                        return@transactionWithResult AnimalSaveResult.Error("El ejemplar no pertenece a este rancho.")
                    }
                    if (hasAncestryCycle(animalId, cleanDamId, cleanSireId)) {
                        return@transactionWithResult AnimalSaveResult.ValidationError(
                            "Se detectó un ciclo genealógico en los ancestros seleccionados."
                        )
                    }
                    row
                } else {
                    null
                }

                val targetRanchId = existingAnimal?.ranch_id ?: formState.ranchId

                if (cleanDamId != null) {
                    val dam = queries.selectAnimalById(cleanDamId).executeAsOneOrNull()
                    if (dam == null || dam.ranch_id != targetRanchId || dam.sex != Sex.FEMALE.name) {
                        return@transactionWithResult AnimalSaveResult.ValidationError(
                            "La madre seleccionada no es una hembra válida de este rancho."
                        )
                    }
                }
                if (cleanSireId != null) {
                    val sire = queries.selectAnimalById(cleanSireId).executeAsOneOrNull()
                    if (sire == null || sire.ranch_id != targetRanchId || sire.sex != Sex.MALE.name) {
                        return@transactionWithResult AnimalSaveResult.ValidationError(
                            "El semental seleccionado no es un macho válido de este rancho."
                        )
                    }
                }

                val mutation = if (isEdit && existingAnimal != null) {
                    val pendingLocalPhoto = if (!formState.photoModified && existingAnimal.photo_s3_key.isNullOrBlank()) {
                        formState.localPhotoPath
                            ?: queries.selectLatestLocalPhotoByAnimalId(animalId).executeAsOneOrNull()?.local_photo_path
                    } else {
                        null
                    }
                    val resolvedPhotoS3Key = if (formState.photoModified) {
                        formState.photoS3Key
                    } else {
                        existingAnimal.photo_s3_key ?: formState.photoS3Key
                    }
                    val resolvedLocalPhotoPath = if (formState.photoModified) {
                        formState.localPhotoPath
                    } else {
                        pendingLocalPhoto
                    }
                    val payload = AnimalUpdatePayload(
                        animalId = animalId,
                        folioInterno = targetFolio,
                        siniigaChip = cleanSiniiga,
                        registroUno = cleanRegistroUno,
                        adn = cleanAdn,
                        breed = formState.breed,
                        color = cleanColor,
                        sex = formState.sex.name,
                        birthDate = cleanBirthDate,
                        weaningDate = cleanWeaningDate,
                        entryReason = formState.entryReason.name,
                        criador = cleanCriador,
                        parturitionType = formState.parturitionType.name,
                        conceptionMethod = formState.conceptionMethod.name,
                        sireId = cleanSireId,
                        damId = cleanDamId,
                        externalSireFolio = cleanExtSire,
                        externalDamFolio = cleanExtDam,
                        lifeStage = formState.lifeStage.name,
                        reproductiveStatus = formState.reproductiveStatus.name,
                        status = existingAnimal.status,
                        mortalityDate = existingAnimal.mortality_date?.take(10),
                        mortalityCause = existingAnimal.mortality_cause,
                        lifeStageAtDeath = existingAnimal.life_stage_at_death,
                        photoS3Key = resolvedPhotoS3Key,
                    )
                    syncQueue.writeAndEnqueue(
                        entityType = SyncEntityType.ANIMAL,
                        operation = SyncOperation.UPDATE,
                        payloadJson = json.encodeToString(payload),
                        localPhotoPath = resolvedLocalPhotoPath,
                        accountId = capturedAccountId,
                    ) {
                        val live = sessionStorage.getSession()
                        if (SessionAuthorizationGuard.normalizeAccountId(live?.username) != capturedAccountId ||
                            live?.sessionId != auth.sessionId
                        ) {
                            throw SessionChangedDuringSaveException()
                        }
                        queries.updateAnimalFormFields(
                            ranch_id = targetRanchId,
                            folio_interno = targetFolio,
                            siniiga_chip = cleanSiniiga,
                            registro_uno = cleanRegistroUno,
                            adn = cleanAdn,
                            breed = formState.breed,
                            color = cleanColor,
                            sex = formState.sex.name,
                            birth_date = cleanBirthDate,
                            weaning_date = cleanWeaningDate,
                            parturition_type = formState.parturitionType.name,
                            conception_method = formState.conceptionMethod.name,
                            sire_id = cleanSireId,
                            dam_id = cleanDamId,
                            external_sire_folio = cleanExtSire,
                            external_dam_folio = cleanExtDam,
                            entry_reason = formState.entryReason.name,
                            criador_name = cleanCriador,
                            photo_s3_key = resolvedPhotoS3Key,
                            life_stage = formState.lifeStage.name,
                            reproductive_status = formState.reproductiveStatus.name,
                            updated_at = occurredAt,
                            id = animalId,
                        )
                    }.also { createdMutation ->
                        if (formState.photoModified) {
                            queries.updateAnimalPhotoSequence(
                                photoSequence = createdMutation.sequence,
                                id = animalId,
                            )
                            queries.selectPendingAnimalSyncEventsByAnimalId(
                                accountId = capturedAccountId,
                                animalId = animalId,
                            ).executeAsList()
                                .filter {
                                    it.mutation_id != createdMutation.mutationId &&
                                        it.local_photo_path != resolvedLocalPhotoPath
                                }
                                .forEach { pendingRow ->
                                    queries.updatePendingSyncEventPhotoAndPayload(
                                        localPhotoPath = resolvedLocalPhotoPath,
                                        payloadJson = clearCheckpointedS3Keys(pendingRow.payload_json),
                                        mutationId = pendingRow.mutation_id,
                                    )
                                }
                        }
                    }
                } else {
                    val payload = AnimalCreateSyncPayload(
                        id = animalId,
                        folioInterno = targetFolio,
                        siniigaChip = cleanSiniiga,
                        registroUno = cleanRegistroUno,
                        adn = cleanAdn,
                        breed = formState.breed,
                        color = cleanColor,
                        sex = formState.sex.name,
                        birthDate = cleanBirthDate,
                        weaningDate = cleanWeaningDate,
                        entryReason = formState.entryReason.name,
                        criador = cleanCriador,
                        parturitionType = formState.parturitionType.name,
                        conceptionMethod = formState.conceptionMethod.name,
                        sireId = cleanSireId,
                        damId = cleanDamId,
                        externalSireFolio = cleanExtSire,
                        externalDamFolio = cleanExtDam,
                        lifeStage = formState.lifeStage.name,
                        reproductiveStatus = formState.reproductiveStatus.name,
                        status = AnimalStatus.ACTIVE.name,
                        photoS3Key = formState.photoS3Key,
                    )
                    syncQueue.writeAndEnqueue(
                        entityType = SyncEntityType.ANIMAL,
                        operation = SyncOperation.CREATE,
                        payloadJson = json.encodeToString(payload),
                        localPhotoPath = formState.localPhotoPath,
                        accountId = capturedAccountId,
                    ) {
                        val live = sessionStorage.getSession()
                        if (SessionAuthorizationGuard.normalizeAccountId(live?.username) != capturedAccountId ||
                            live?.sessionId != auth.sessionId
                        ) {
                            throw SessionChangedDuringSaveException()
                        }
                        queries.insertAnimal(
                            id = animalId,
                            ranch_id = targetRanchId,
                            folio_interno = targetFolio,
                            siniiga_chip = cleanSiniiga,
                            registro_uno = cleanRegistroUno,
                            adn = cleanAdn,
                            breed = formState.breed,
                            color = cleanColor,
                            sex = formState.sex.name,
                            birth_date = cleanBirthDate,
                            weaning_date = cleanWeaningDate,
                            parturition_type = formState.parturitionType.name,
                            conception_method = formState.conceptionMethod.name,
                            sire_id = cleanSireId,
                            dam_id = cleanDamId,
                            external_sire_folio = cleanExtSire,
                            external_dam_folio = cleanExtDam,
                            entry_reason = formState.entryReason.name,
                            criador_name = cleanCriador,
                            photo_s3_key = formState.photoS3Key,
                            birth_event_id = null,
                            mortality_date = null,
                            mortality_cause = null,
                            life_stage = formState.lifeStage.name,
                            reproductive_status = formState.reproductiveStatus.name,
                            status = AnimalStatus.ACTIVE.name,
                            updated_at = occurredAt,
                        )
                    }
                }
                AnimalSaveResult.Success(animalId, mutation.mutationId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionChangedDuringSaveException) {
            AnimalSaveResult.ValidationError("La sesión cambió durante el guardado.")
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.contains("UNIQUE", ignoreCase = true) &&
                msg.contains("folio_interno", ignoreCase = true)
            ) {
                AnimalSaveResult.DuplicateFolio(
                    "Ya existe un ejemplar con el arete '$targetFolio' en este rancho."
                )
            } else {
                AnimalSaveResult.Error(e.message ?: "Error guardando el ejemplar localmente.")
            }
        }
    }

    private fun clearCheckpointedS3Keys(payloadJson: String): String {
        val obj = runCatching { json.parseToJsonElement(payloadJson) as? JsonObject }.getOrNull()
            ?: return payloadJson
        if ("photoS3Key" !in obj && "s3Key" !in obj) return payloadJson
        val updated = obj.toMutableMap()
        if ("photoS3Key" in updated) updated["photoS3Key"] = JsonNull
        updated.remove("s3Key")
        return json.encodeToString(JsonObject.serializer(), JsonObject(updated))
    }

    override suspend fun getAnimalById(id: String, ranchId: String?): Animal? = withContext(ioDispatcher) {
        val row = database.oviAppDatabaseQueries.selectAnimalById(id).executeAsOneOrNull() ?: return@withContext null
        if (ranchId != null && row.ranch_id != ranchId) return@withContext null
        row.toDomainAnimal()
    }

    override suspend fun getLatestLocalPhotoPath(animalId: String): String? = withContext(ioDispatcher) {
        database.oviAppDatabaseQueries
            .selectLatestLocalPhotoByAnimalId(escapeLikePattern(animalId))
            .executeAsOneOrNull()
            ?.local_photo_path
    }

    override suspend fun isLocalPhotoReferencedByPendingSync(localPhotoPath: String): Boolean =
        withContext(ioDispatcher) {
            database.oviAppDatabaseQueries
                .countPendingSyncEventsByLocalPhoto(localPhotoPath)
                .executeAsOne() > 0L
        }

    override suspend fun getPotentialDams(ranchId: String): List<Pair<String, String>> =
        database.loadParentsBySex(ranchId, Sex.FEMALE, ioDispatcher) { it.id to it.folio_interno }

    override suspend fun getPotentialSires(ranchId: String): List<Pair<String, String>> =
        database.loadParentsBySex(ranchId, Sex.MALE, ioDispatcher) { it.id to it.folio_interno }

    private fun hasAncestryCycle(
        targetAnimalId: String,
        damId: String?,
        sireId: String?
    ): Boolean {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        damId?.takeIf { it.isNotBlank() }?.let { queue.addLast(it) }
        sireId?.takeIf { it.isNotBlank() }?.let { queue.addLast(it) }

        while (queue.isNotEmpty()) {
            val currentId = queue.removeFirst()
            if (currentId == targetAnimalId) {
                return true
            }
            if (!visited.add(currentId)) {
                continue
            }
            val parent = database.oviAppDatabaseQueries
                .selectAnimalById(currentId)
                .executeAsOneOrNull() ?: continue
            parent.dam_id?.takeIf { it.isNotBlank() }?.let { queue.addLast(it) }
            parent.sire_id?.takeIf { it.isNotBlank() }?.let { queue.addLast(it) }
        }
        return false
    }
}
