package com.agrotech.oviapp.animals.data

import com.agrotech.oviapp.db.Local_animals
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.domain.model.Animal
import com.agrotech.oviapp.domain.model.AnimalStatus
import com.agrotech.oviapp.domain.model.ConceptionMethod
import com.agrotech.oviapp.domain.model.LifeStage
import com.agrotech.oviapp.domain.model.ParturitionType
import com.agrotech.oviapp.domain.model.ReproductiveStatus
import com.agrotech.oviapp.domain.model.Sex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

internal fun Local_animals.toDomainAnimal(): Animal = Animal(
    id = id,
    ranchId = ranch_id,
    folioInterno = folio_interno,
    siniigaChip = siniiga_chip,
    registroUno = registro_uno,
    adn = adn,
    breed = breed,
    color = color,
    sex = parseEnumOrDefault(sex, Sex.FEMALE),
    birthDateIso = birth_date,
    weaningDateIso = weaning_date,
    parturitionType = parseEnumOrDefault(parturition_type, ParturitionType.SIMPLE),
    conceptionMethod = parseEnumOrDefault(conception_method, ConceptionMethod.MN),
    sireId = sire_id,
    damId = dam_id,
    externalSireFolio = external_sire_folio,
    externalDamFolio = external_dam_folio,
    entryReason = entry_reason,
    criadorName = criador_name,
    photoS3Key = photo_s3_key,
    birthEventId = birth_event_id,
    mortalityDateIso = mortality_date,
    mortalityCause = mortality_cause,
    updatedAtIso = updated_at,
    lifeStage = parseEnumOrDefault(life_stage, LifeStage.ADULT),
    reproductiveStatus = parseEnumOrDefault(reproductive_status, ReproductiveStatus.EMPTY),
    status = parseEnumOrDefault(status, AnimalStatus.ACTIVE),
)

internal inline fun <reified T : Enum<T>> parseEnumOrDefault(raw: String, default: T): T =
    try {
        enumValueOf<T>(raw)
    } catch (_: Exception) {
        default
    }

internal fun escapeLikePattern(raw: String): String =
    if (raw.isEmpty()) raw else raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

internal suspend fun <T> OviAppDatabase.loadParentsBySex(
    ranchId: String,
    sex: Sex,
    ioDispatcher: CoroutineDispatcher,
    transform: (Local_animals) -> T?,
): List<T> = withContext(ioDispatcher) {
    transactionWithResult {
        val pageSize = 200L
        var offset = 0L
        val results = mutableListOf<T>()
        while (true) {
            val batch = oviAppDatabaseQueries
                .selectAnimalsBySexPaged(ranchId, sex.name, pageSize, offset)
                .executeAsList()
            batch.forEach { row -> transform(row)?.let(results::add) }
            if (batch.size.toLong() < pageSize) break
            offset += pageSize
        }
        results
    }
}
