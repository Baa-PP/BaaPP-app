package com.agrotech.oviapp.animals.data

import com.agrotech.oviapp.animals.domain.model.AnimalDetailWithGenealogy
import com.agrotech.oviapp.animals.domain.model.EweInventoryItem
import com.agrotech.oviapp.animals.domain.model.LambInventoryItem
import com.agrotech.oviapp.animals.domain.model.OffspringSummary
import com.agrotech.oviapp.animals.domain.model.RamInventoryItem
import com.agrotech.oviapp.animals.domain.repository.AnimalInventoryRepository
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.domain.model.AnimalStatus
import com.agrotech.oviapp.domain.model.LifeStage
import com.agrotech.oviapp.domain.model.ReproductiveStatus
import com.agrotech.oviapp.domain.model.Sex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SqlDelightAnimalInventoryRepository(
    private val database: OviAppDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default
) : AnimalInventoryRepository {

    override suspend fun getEwesPaged(
        ranchId: String,
        query: String,
        reproductiveStatus: ReproductiveStatus?,
        limit: Long,
        offset: Long
    ): List<EweInventoryItem> = withContext(ioDispatcher) {
        database.oviAppDatabaseQueries.selectEwesFilteredPaged(
            ranchId = ranchId,
            reproductiveStatus = reproductiveStatus?.name,
            query = escapeLikePattern(query.trim()),
            limit = limit,
            offset = offset
        ).executeAsList().map { row ->
            EweInventoryItem(
                id = row.id,
                ranchId = row.ranch_id,
                folioInterno = row.folio_interno,
                siniigaChip = row.siniiga_chip,
                breed = row.breed,
                color = row.color,
                birthDate = row.birth_date,
                reproductiveStatus = parseEnumOrDefault(row.reproductive_status, ReproductiveStatus.EMPTY),
                status = parseEnumOrDefault(row.status, AnimalStatus.ACTIVE)
            )
        }
    }

    override suspend fun getRamsPaged(
        ranchId: String,
        query: String,
        limit: Long,
        offset: Long
    ): List<RamInventoryItem> = withContext(ioDispatcher) {
        database.oviAppDatabaseQueries.selectRamsWithMetricsPaged(
            ranchId = ranchId,
            query = escapeLikePattern(query.trim()),
            limit = limit,
            offset = offset
        ).executeAsList().map { row ->
            RamInventoryItem(
                id = row.id,
                ranchId = row.ranch_id,
                folioInterno = row.folio_interno,
                siniigaChip = row.siniiga_chip,
                breed = row.breed,
                color = row.color,
                birthDate = row.birth_date,
                reproductiveStatus = parseEnumOrDefault(row.reproductive_status, ReproductiveStatus.STUD_RAM),
                status = parseEnumOrDefault(row.status, AnimalStatus.ACTIVE),
                latestScrotalCircumferenceCm = row.latest_scrotal_circumference_cm,
                activeOffspringCount = row.active_offspring_count,
                totalOffspringCount = row.total_offspring_count
            )
        }
    }

    override suspend fun getLambsPaged(
        ranchId: String,
        query: String,
        lifeStage: LifeStage?,
        limit: Long,
        offset: Long
    ): List<LambInventoryItem> = withContext(ioDispatcher) {
        database.oviAppDatabaseQueries.selectLambsFilteredPaged(
            ranchId = ranchId,
            lifeStage = lifeStage?.name,
            query = escapeLikePattern(query.trim()),
            limit = limit,
            offset = offset
        ).executeAsList().map { row ->
            LambInventoryItem(
                id = row.id,
                ranchId = row.ranch_id,
                folioInterno = row.folio_interno,
                siniigaChip = row.siniiga_chip,
                breed = row.breed,
                color = row.color,
                sex = parseEnumOrDefault(row.sex, Sex.FEMALE),
                birthDate = row.birth_date,
                lifeStage = parseEnumOrDefault(row.life_stage, LifeStage.LAMB_LACTATING),
                status = parseEnumOrDefault(row.status, AnimalStatus.ACTIVE),
                damId = row.dam_id,
                sireId = row.sire_id
            )
        }
    }

    override suspend fun getAnimalGenealogy(
        animalId: String,
        ranchId: String?
    ): AnimalDetailWithGenealogy? = withContext(ioDispatcher) {
        val row = database.oviAppDatabaseQueries
            .selectAnimalById(animalId)
            .executeAsOneOrNull() ?: return@withContext null
        if (ranchId != null && row.ranch_id != ranchId) return@withContext null

        val animal = row.toDomainAnimal()
        val dam = animal.damId?.let { damId ->
            database.oviAppDatabaseQueries.selectAnimalById(damId).executeAsOneOrNull()
                ?.takeIf { it.ranch_id == animal.ranchId }
                ?.toDomainAnimal()
        }
        val sire = animal.sireId?.let { sireId ->
            database.oviAppDatabaseQueries.selectAnimalById(sireId).executeAsOneOrNull()
                ?.takeIf { it.ranch_id == animal.ranchId }
                ?.toDomainAnimal()
        }
        val offspring = database.oviAppDatabaseQueries
            .selectOffspringByParentInRanch(ranchId = animal.ranchId, parentId = animal.id)
            .executeAsList()
            .map { childRow ->
                OffspringSummary(
                    id = childRow.id,
                    ranchId = childRow.ranch_id,
                    folioInterno = childRow.folio_interno,
                    siniigaChip = childRow.siniiga_chip,
                    breed = childRow.breed,
                    color = childRow.color,
                    sex = parseEnumOrDefault(childRow.sex, Sex.FEMALE),
                    birthDateIso = childRow.birth_date,
                    lifeStage = parseEnumOrDefault(childRow.life_stage, LifeStage.LAMB_LACTATING),
                    status = parseEnumOrDefault(childRow.status, AnimalStatus.ACTIVE),
                    mortalityDateIso = childRow.mortality_date,
                    mortalityCause = childRow.mortality_cause
                )
            }

        val localPhotoPath = database.oviAppDatabaseQueries
            .selectLatestLocalPhotoByAnimalId(escapeLikePattern(animal.id))
            .executeAsOneOrNull()
            ?.local_photo_path

        AnimalDetailWithGenealogy(
            animal = animal,
            dam = dam,
            sire = sire,
            offspring = offspring,
            localPhotoPath = localPhotoPath
        )
    }
}
