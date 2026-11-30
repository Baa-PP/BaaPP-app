package com.agrotech.oviapp.animals.data

import com.agrotech.oviapp.animals.domain.model.ParentOption
import com.agrotech.oviapp.animals.domain.repository.ParentSelectorRepository
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.domain.model.LifeStage
import com.agrotech.oviapp.domain.model.Sex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

class SqlDelightParentSelectorRepository(
    private val database: OviAppDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ParentSelectorRepository {

    override suspend fun getPotentialDams(ranchId: String, query: String): List<ParentOption> =
        loadEligibleParentsBySex(ranchId = ranchId, sex = Sex.FEMALE, query = query)

    override suspend fun getPotentialSires(ranchId: String, query: String): List<ParentOption> =
        loadEligibleParentsBySex(ranchId = ranchId, sex = Sex.MALE, query = query)

    private suspend fun loadEligibleParentsBySex(
        ranchId: String,
        sex: Sex,
        query: String
    ): List<ParentOption> {
        val cleanQuery = query.trim()
        return database.loadParentsBySex(ranchId, sex, ioDispatcher) { row ->
            val isEligibleStage = row.life_stage == LifeStage.ADULT.name ||
                (sex == Sex.FEMALE && row.life_stage == LifeStage.EWE_REPLACEMENT.name)
            val matchesQuery = cleanQuery.isEmpty() ||
                row.folio_interno.contains(cleanQuery, ignoreCase = true) ||
                (row.siniiga_chip?.contains(cleanQuery, ignoreCase = true) == true)
            if (isEligibleStage && matchesQuery) {
                ParentOption(
                    id = row.id,
                    ranchId = row.ranch_id,
                    folioInterno = row.folio_interno,
                    breed = row.breed,
                    sex = sex
                )
            } else {
                null
            }
        }
    }
}
