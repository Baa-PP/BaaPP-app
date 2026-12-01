package com.agrotech.oviapp.e2e

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.auth.domain.RanchPermission
import com.agrotech.oviapp.auth.domain.SessionStorage
import com.agrotech.oviapp.auth.domain.UserRole
import com.agrotech.oviapp.births.data.SqlDelightBirthEventRepository
import com.agrotech.oviapp.births.domain.model.BirthEventDraft
import com.agrotech.oviapp.births.domain.model.BirthSaveResult
import com.agrotech.oviapp.births.domain.model.LiveOffspringDraft
import com.agrotech.oviapp.births.domain.policy.BirthAntiFraudPolicy
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.domain.model.AnimalStatus
import com.agrotech.oviapp.domain.model.ConceptionMethod
import com.agrotech.oviapp.domain.model.LifeStage
import com.agrotech.oviapp.domain.model.ReproductiveStatus
import com.agrotech.oviapp.domain.model.Sex
import com.agrotech.oviapp.media.KtorMediaUploadApi
import com.agrotech.oviapp.notifications.WeaningAlert
import com.agrotech.oviapp.sync.KtorSyncBatchApi
import com.agrotech.oviapp.sync.OfflineSyncEngine
import com.agrotech.oviapp.sync.PendingSyncQueue
import com.agrotech.oviapp.sync.SyncBatchRequest
import com.agrotech.oviapp.sync.SyncOutcome
import com.agrotech.oviapp.weaning.ConfirmWeaningInput
import com.agrotech.oviapp.weaning.ConfirmWeaningResult
import com.agrotech.oviapp.weaning.ConfirmWeaningUseCase
import com.agrotech.oviapp.weaning.PendingWeaningsUseCase
import com.agrotech.oviapp.weaning.SqlDelightWeaningStore
import com.agrotech.oviapp.weaning.WeaningDestination
import com.agrotech.oviapp.weights.RecordWeightResult
import com.agrotech.oviapp.weights.RecordWeightUseCase
import com.agrotech.oviapp.weights.SqlDelightWeightStore
import com.agrotech.oviapp.weights.WeightInput
import com.agrotech.oviapp.weights.WeightMilestone
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Verificación automatizada de los criterios de aceptación de la Sección 7.2 (APP-27).
 */
class MvpSection72VerificationTest {

    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: OviAppDatabase
    private lateinit var sessionStorage: InMemorySessionStorage
    private lateinit var queue: PendingSyncQueue

    private class InMemorySessionStorage(
        private var session: AuthSession?,
    ) : SessionStorage {
        override fun saveSession(session: AuthSession) { this.session = session }
        override fun getSession(): AuthSession? = session
        override fun clearSession() { session = null }
        override fun hasSession(): Boolean = session != null
        override fun updateSessionIfMatches(
            expectedSessionId: String,
            expectedRefreshToken: String?,
            expectedAccessToken: String?,
            transform: (AuthSession) -> AuthSession,
        ): Boolean = false
        override fun clearSessionIfMatches(
            expectedSessionId: String,
            expectedRefreshToken: String?,
            expectedAccessToken: String?,
        ): Boolean = false
    }

    @BeforeTest
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OviAppDatabase.Schema.create(driver)
        database = OviAppDatabase(driver)
        sessionStorage = InMemorySessionStorage(
            AuthSession(
                accessToken = "jwt-demo",
                username = "owner-demo",
                role = "OWNER",
                ranchId = "ranch-demo",
                permissions = RanchPermission.entries.associate { it.jsonKey to true },
                sessionId = "sess-demo",
            ),
        )
        queue = PendingSyncQueue(
            database = database,
            currentAccountId = { sessionStorage.getSession()?.username },
        )
        database.oviAppDatabaseQueries.insertAnimal(
            id = "dam-01",
            ranch_id = "ranch-demo",
            folio_interno = "V-001",
            siniiga_chip = null,
            registro_uno = null,
            adn = null,
            breed = "Pelibuey",
            color = "Canelo",
            sex = Sex.FEMALE.name,
            birth_date = "2023-01-10",
            weaning_date = null,
            parturition_type = "SIMPLE",
            conception_method = "MN",
            sire_id = null,
            dam_id = null,
            external_sire_folio = null,
            external_dam_folio = null,
            entry_reason = "PURCHASE",
            criador_name = null,
            photo_s3_key = null,
            birth_event_id = null,
            mortality_date = null,
            mortality_cause = null,
            life_stage = LifeStage.ADULT.name,
            reproductive_status = ReproductiveStatus.EMPTY.name,
            status = AnimalStatus.ACTIVE.name,
            updated_at = "2026-11-01T00:00:00Z",
        )
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    @Test
    fun criterion1_offlineBirthWithPhotoAndFollowUpWeightSyncsWithoutDuplicates() = runTest {
        val birthRepo = SqlDelightBirthEventRepository(
            database = database,
            ioDispatcher = Dispatchers.Unconfined,
            photoExistsCheck = { true },
            sessionStorage = sessionStorage,
        )
        val birthResult = assertIs<BirthSaveResult.Success>(
            birthRepo.saveBirthEventOffline(
                draft = BirthEventDraft(
                    ranchId = "ranch-demo",
                    damId = "dam-01",
                    conceptionMethod = ConceptionMethod.MN,
                    birthDateIso = "2026-11-10",
                    stillborns = 0,
                    liveOffspring = listOf(
                        LiveOffspringDraft(
                            folioInterno = "CR-7201",
                            sex = Sex.FEMALE,
                            color = "Blanco",
                            birthWeightKg = "3.60",
                        ),
                    ),
                    localPhotoPath = "/app/files/pending_birth_photos/birth_7201.webp",
                    registeredByUserId = "owner-demo",
                ),
                todayDateIso = "2026-11-10",
                draftKey = "draft-7201",
            ),
        )
        val lambId = birthResult.offspringIds.single()

        // Madre pasa a LACTATING localmente.
        assertEquals(
            ReproductiveStatus.LACTATING.name,
            database.oviAppDatabaseQueries.selectAnimalById("dam-01").executeAsOne().reproductive_status,
        )

        // Captura de pesaje offline posterior al parto sobre la misma cría.
        val weightUseCase = RecordWeightUseCase(SqlDelightWeightStore(database, queue))
        val weightResult = assertIs<RecordWeightResult.Recorded>(
            weightUseCase.record(
                animalId = lambId,
                input = WeightInput(
                    milestone = WeightMilestone.EVALUATION,
                    weightKg = "8.40",
                    scrotalCircumferenceCm = null,
                    date = LocalDate(2026, 11, 24),
                ),
            ),
        )
        assertEquals(14, weightResult.entry.ageDays)
        assertEquals(343L, weightResult.entry.dailyGainGrams)
        assertEquals(2L, queue.pendingCountForAccount("owner-demo"))

        // Reconexión: sube foto a S3 y envía parto + pesaje a BE-011 en orden FIFO.
        val json = Json { ignoreUnknownKeys = true }
        var s3UploadedBytes = 0
        var sentBatch: SyncBatchRequest? = null
        val client = HttpClient(MockEngine { request ->
            when {
                request.url.encodedPath.endsWith("/api/v1/media/presigned-upload") -> respond(
                    content = """{"uploadUrl":"https://s3.us-east-2.amazonaws.com/baapp/ranch-demo/births/b1.webp","s3Key":"ranch-demo/births/b1.webp","expiresInSeconds":300}""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                request.url.host.contains("amazonaws.com") -> {
                    s3UploadedBytes = request.body.contentLength?.toInt() ?: 0
                    respond(content = "", status = HttpStatusCode.OK)
                }
                request.url.encodedPath.endsWith("/api/v1/sync/batch") -> {
                    val decoded = json.decodeFromString<SyncBatchRequest>((request.body as TextContent).text)
                    sentBatch = decoded
                    val results = decoded.mutations.joinToString(",") {
                        """{"mutation_id":"${it.mutationId}","status":"APPLIED"}"""
                    }
                    respond(
                        content = """{"results":[$results]}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                    )
                }
                else -> error("Unexpected request: ${request.url}")
            }
        })

        val engine = OfflineSyncEngine(
            queue = queue,
            api = KtorSyncBatchApi(client, "https://api.baapp.mx", accessToken = { "jwt-demo" }),
            pendingProvider = { queue.pendingForAccount("owner-demo") },
            mediaUploadApi = KtorMediaUploadApi(client, "https://api.baapp.mx", accessToken = { "jwt-demo" }),
            readPhotoBytes = { byteArrayOf(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50) },
        )

        val outcome = engine.syncPending()
        assertEquals(SyncOutcome.Success(syncedCount = 2, failedCount = 0), outcome)
        assertTrue(s3UploadedBytes > 0)
        assertEquals(0L, queue.pendingCountForAccount("owner-demo"))

        val mutations = sentBatch!!.mutations
        assertEquals(listOf("BIRTH_EVENT", "WEIGHT_MEASUREMENT"), mutations.map { it.entityType })
        val birthPayload = mutations[0].payload.jsonObject
        assertEquals("ranch-demo/births/b1.webp", birthPayload["evidencePhotoS3Key"]?.jsonPrimitive?.content)
        assertEquals("CR-7201", birthPayload["lambs"]?.jsonArray?.single()?.jsonObject?.get("folioInterno")?.jsonPrimitive?.content)
        val weightPayload = mutations[1].payload.jsonObject
        assertEquals(lambId, weightPayload["animalId"]?.jsonPrimitive?.content)
        assertEquals("EVALUATION", weightPayload["milestone"]?.jsonPrimitive?.content)

        // Segunda corrida no reenvía duplicados.
        assertEquals(SyncOutcome.NothingToSync, engine.syncPending())
    }

    @Test
    fun criterion2_offline30DayAntiFraudEnforcedForProducerRoles() = runTest {
        val expiredCheck = BirthAntiFraudPolicy.evaluate(
            birthDateIso = "2026-10-20",
            todayDateIso = "2026-11-20",
            role = UserRole.OWNER,
        )
        assertIs<BirthAntiFraudPolicy.ValidationResult.Denied>(expiredCheck)
        assertEquals(BirthAntiFraudPolicy.WINDOW_CLOSED_MESSAGE, expiredCheck.message)

        val birthRepo = SqlDelightBirthEventRepository(
            database = database,
            ioDispatcher = Dispatchers.Unconfined,
            photoExistsCheck = { true },
            sessionStorage = sessionStorage,
        )
        val rejected = assertIs<BirthSaveResult.ValidationError>(
            birthRepo.saveBirthEventOffline(
                draft = BirthEventDraft(
                    ranchId = "ranch-demo",
                    damId = "dam-01",
                    conceptionMethod = ConceptionMethod.MN,
                    birthDateIso = "2026-10-20",
                    liveOffspring = listOf(LiveOffspringDraft("CR-OLD", Sex.MALE, "Negro", "3.20")),
                    localPhotoPath = "/app/files/pending_birth_photos/old.webp",
                ),
                todayDateIso = "2026-11-20",
                draftKey = "draft-old",
            ),
        )
        assertEquals(BirthAntiFraudPolicy.WINDOW_CLOSED_MESSAGE, rejected.message)
        assertEquals(0L, queue.pendingCountForAccount("owner-demo"))

        val boundaryAllowed = birthRepo.saveBirthEventOffline(
            draft = BirthEventDraft(
                ranchId = "ranch-demo",
                damId = "dam-01",
                conceptionMethod = ConceptionMethod.MN,
                birthDateIso = "2026-10-21",
                liveOffspring = listOf(LiveOffspringDraft("CR-30D", Sex.FEMALE, "Blanco", "3.40")),
                localPhotoPath = "/app/files/pending_birth_photos/ok.webp",
            ),
            todayDateIso = "2026-11-20",
            draftKey = "draft-30d",
        )
        assertIs<BirthSaveResult.Success>(boundaryAllowed)
    }

    @Test
    fun criterion3_weaningAt75DaysFcmAlertWeightAndMotherToEmpty() = runTest {
        database.oviAppDatabaseQueries.markMotherLactatingAfterBirth(
            updatedAt = "2026-09-08T00:00:00Z",
            id = "dam-01",
            ranchId = "ranch-demo",
        )
        database.oviAppDatabaseQueries.insertAnimal(
            id = "lamb-75",
            ranch_id = "ranch-demo",
            folio_interno = "CR-75",
            siniiga_chip = null,
            registro_uno = null,
            adn = null,
            breed = "Pelibuey",
            color = "Blanco",
            sex = Sex.FEMALE.name,
            birth_date = "2026-09-08",
            weaning_date = null,
            parturition_type = "SIMPLE",
            conception_method = "MN",
            sire_id = null,
            dam_id = "dam-01",
            external_sire_folio = null,
            external_dam_folio = null,
            entry_reason = "BIRTH",
            criador_name = null,
            photo_s3_key = null,
            birth_event_id = null,
            mortality_date = null,
            mortality_cause = null,
            life_stage = LifeStage.LAMB_LACTATING.name,
            reproductive_status = ReproductiveStatus.EMPTY.name,
            status = AnimalStatus.ACTIVE.name,
            updated_at = "2026-09-08T00:00:00Z",
        )

        // 1. Notificación FCM recibida y parseada al tocarla.
        val alert = WeaningAlert.fromData(
            mapOf(
                "type" to "WEANING_DUE",
                "animalId" to "lamb-75",
                "ranchId" to "ranch-demo",
                "folio" to "CR-75",
            ),
        )
        assertEquals(WeaningAlert(animalId = "lamb-75", ranchId = "ranch-demo", folioInterno = "CR-75"), alert)

        // 2. La lista offline de destetes muestra la cría justo a los 75 días.
        val today = LocalDate(2026, 11, 22)
        val pendingWeanings = PendingWeaningsUseCase(
            store = SqlDelightWeaningStore(database),
            today = { today },
        ).list("ranch-demo")
        assertEquals(listOf("lamb-75"), pendingWeanings.pending.map { it.animalId })
        assertEquals(75, pendingWeanings.pending.single().ageDays)

        // 3. Confirmar destete guarda peso WEANING, actualiza cría y pasa madre LACTATING -> EMPTY.
        val confirmUseCase = ConfirmWeaningUseCase(database, queue)
        val confirmed = assertIs<ConfirmWeaningResult.Confirmed>(
            confirmUseCase.confirm(
                animalId = "lamb-75",
                input = ConfirmWeaningInput(
                    weaningDate = today,
                    weaningWeightKg = "18.50",
                    destination = WeaningDestination.EWE_REPLACEMENT,
                ),
            ),
        )
        assertTrue(confirmed.motherTransitionedToEmpty)
        assertEquals(
            ReproductiveStatus.EMPTY.name,
            database.oviAppDatabaseQueries.selectAnimalById("dam-01").executeAsOne().reproductive_status,
        )
        val weanedLamb = database.oviAppDatabaseQueries.selectAnimalById("lamb-75").executeAsOne()
        assertEquals("2026-11-22", weanedLamb.weaning_date)
        assertEquals(LifeStage.EWE_REPLACEMENT.name, weanedLamb.life_stage)
        val savedWeaningWeight = database.oviAppDatabaseQueries.selectLatestWeightByAnimal("lamb-75").executeAsOne()
        assertEquals("WEANING", savedWeaningWeight.milestone)
        assertEquals(18.5, savedWeaningWeight.weight_kg)

        val pendingMutations = queue.pendingForAccount("owner-demo")
        assertEquals(1, pendingMutations.size)
        assertEquals("WEANING", pendingMutations.single().entityType.name)
    }
}
