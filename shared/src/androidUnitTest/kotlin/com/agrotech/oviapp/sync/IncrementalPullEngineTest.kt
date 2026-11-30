package com.agrotech.oviapp.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.agrotech.oviapp.db.OviAppDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class IncrementalPullEngineTest {

    private lateinit var database: OviAppDatabase
    private lateinit var queue: PendingSyncQueue

    @BeforeTest
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        OviAppDatabase.Schema.create(driver)
        database = OviAppDatabase(driver)
        queue = PendingSyncQueue(database, nowMillis = { 1_795_361_405_000L })
    }

    @Test
    fun pullsPaginatedChangesAndUsesUpdatedAfterWatermarkOnSubsequentRuns() = runTest {
        val seenUpdatedAfter = mutableListOf<String?>()
        val seenPages = mutableListOf<String?>()
        var run = 1

        val client = HttpClient(MockEngine { request ->
            seenUpdatedAfter += request.url.parameters["updated_after"]
            seenPages += request.url.parameters["page"]
            val page = request.url.parameters["page"]?.toInt() ?: 0
            val json = when {
                run == 1 && page == 0 -> """
                    {
                      "items": [
                        {
                          "id": "a1",
                          "ranchId": "r1",
                          "folioInterno": "OV-001",
                          "sex": "FEMALE",
                          "lifeStage": "ADULT",
                          "reproductiveStatus": "PREGNANT",
                          "breed": "DORPER",
                          "color": "Blanco",
                          "birthDate": "2024-03-01",
                          "entryReason": "BIRTH",
                          "status": "ACTIVE",
                          "updatedAt": "2026-11-28T10:00:00Z"
                        }
                      ],
                      "page": 0,
                      "size": 1,
                      "totalElements": 2,
                      "totalPages": 2
                    }
                """.trimIndent()
                run == 1 && page == 1 -> """
                    {
                      "items": [
                        {
                          "id": "a2",
                          "ranchId": "r1",
                          "folioInterno": "OV-002",
                          "sex": "MALE",
                          "lifeStage": "ADULT",
                          "reproductiveStatus": "EMPTY",
                          "breed": "KATAHDIN",
                          "color": "Canela",
                          "birthDate": "2023-05-10",
                          "entryReason": "PURCHASE",
                          "status": "ACTIVE",
                          "updatedAt": "2026-11-29T12:30:00Z"
                        }
                      ],
                      "page": 1,
                      "size": 1,
                      "totalElements": 2,
                      "totalPages": 2
                    }
                """.trimIndent()
                else -> """
                    {
                      "items": [
                        {
                          "id": "a1",
                          "ranchId": "r1",
                          "folioInterno": "OV-001-CORREGIDO",
                          "sex": "FEMALE",
                          "lifeStage": "ADULT",
                          "reproductiveStatus": "LACTATING",
                          "breed": "DORPER",
                          "color": "Blanco",
                          "birthDate": "2024-03-01",
                          "entryReason": "BIRTH",
                          "status": "ACTIVE",
                          "updatedAt": "2026-11-30T08:00:00Z"
                        }
                      ],
                      "page": 0,
                      "size": 1,
                      "totalElements": 1,
                      "totalPages": 1
                    }
                """.trimIndent()
            }
            respond(
                content = json,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        })

        val engine = IncrementalPullEngine(
            database = database,
            api = KtorSyncPullApi(client, "https://api.baapp.mx", accessToken = { "jwt" }),
            pageSize = 1,
        )

        val firstOutcome = engine.pullIncremental("r1")
        assertEquals(PullOutcome.Success(upsertedCount = 2, skippedPendingCount = 0), firstOutcome)
        assertEquals(listOf<String?>(null, null), seenUpdatedAfter)
        assertEquals(listOf<String?>("0", "1"), seenPages)
        assertEquals("OV-001", database.oviAppDatabaseQueries.selectAnimalById("a1").executeAsOne().folio_interno)
        assertEquals("OV-002", database.oviAppDatabaseQueries.selectAnimalById("a2").executeAsOne().folio_interno)
        assertEquals(
            "2026-11-29T12:30:00Z",
            database.oviAppDatabaseQueries.selectSyncWatermark("r1").executeAsOne(),
        )

        // Simula corrección aprobada en webapp en el segundo pull.
        run = 2
        val secondOutcome = engine.pullIncremental("r1")
        assertEquals(PullOutcome.Success(upsertedCount = 1, skippedPendingCount = 0), secondOutcome)
        assertEquals("2026-11-29T12:30:00Z", seenUpdatedAfter.last())
        val updatedA1 = database.oviAppDatabaseQueries.selectAnimalById("a1").executeAsOne()
        assertEquals("OV-001-CORREGIDO", updatedA1.folio_interno)
        assertEquals("LACTATING", updatedA1.reproductive_status)
        assertEquals(
            "2026-11-30T08:00:00Z",
            database.oviAppDatabaseQueries.selectSyncWatermark("r1").executeAsOne(),
        )
    }

    @Test
    fun doesNotOverwriteAnimalsWithPendingLocalMutationsAndHoldsWatermark() = runTest {
        queue.writeAndEnqueue(
            entityType = SyncEntityType.ANIMAL,
            operation = SyncOperation.UPDATE,
            payloadJson = """{"id":"a-local","folioInterno":"LOCAL-EDIT"}""",
            accountId = "dueno",
        ) {
            database.oviAppDatabaseQueries.insertAnimal(
                id = "a-local",
                ranch_id = "r1",
                folio_interno = "LOCAL-EDIT",
                siniiga_chip = null,
                registro_uno = null,
                adn = null,
                breed = "DORPER",
                color = "Blanco",
                sex = "FEMALE",
                birth_date = "2024-01-01",
                weaning_date = null,
                parturition_type = "SIMPLE",
                conception_method = "MN",
                sire_id = null,
                dam_id = null,
                external_sire_folio = null,
                external_dam_folio = null,
                entry_reason = "BIRTH",
                criador_name = null,
                photo_s3_key = null,
                birth_event_id = null,
                mortality_date = null,
                mortality_cause = null,
                life_stage = "ADULT",
                reproductive_status = "EMPTY",
                status = "ACTIVE",
                updated_at = "2026-11-29T09:00:00Z",
            )
        }

        val client = HttpClient(MockEngine {
            respond(
                content = """
                    {
                      "items": [
                        {
                          "id": "a-older",
                          "ranchId": "r1",
                          "folioInterno": "SERVER-OLDER",
                          "sex": "FEMALE",
                          "lifeStage": "ADULT",
                          "reproductiveStatus": "EMPTY",
                          "breed": "DORPER",
                          "color": "Blanco",
                          "birthDate": "2024-01-01",
                          "status": "ACTIVE",
                          "updatedAt": "2026-11-29T08:00:00Z"
                        },
                        {
                          "id": "a-local",
                          "ranchId": "r1",
                          "folioInterno": "SERVER-STALE",
                          "sex": "FEMALE",
                          "lifeStage": "ADULT",
                          "reproductiveStatus": "EMPTY",
                          "breed": "DORPER",
                          "color": "Negro",
                          "birthDate": "2024-01-01",
                          "status": "ACTIVE",
                          "updatedAt": "2026-11-29T10:00:00Z"
                        },
                        {
                          "id": "a-newer",
                          "ranchId": "r1",
                          "folioInterno": "SERVER-NEWER",
                          "sex": "MALE",
                          "lifeStage": "ADULT",
                          "reproductiveStatus": "EMPTY",
                          "breed": "DORPER",
                          "color": "Blanco",
                          "birthDate": "2024-01-01",
                          "status": "ACTIVE",
                          "updatedAt": "2026-11-29T11:00:00Z"
                        }
                      ],
                      "page": 0,
                      "size": 50,
                      "totalElements": 3,
                      "totalPages": 1
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        })

        val engine = IncrementalPullEngine(
            database = database,
            api = KtorSyncPullApi(client, "https://api.baapp.mx", accessToken = { "jwt" }),
        )

        val outcome = engine.pullIncremental("r1")
        assertEquals(PullOutcome.Success(upsertedCount = 2, skippedPendingCount = 1), outcome)
        assertEquals(
            "LOCAL-EDIT",
            database.oviAppDatabaseQueries.selectAnimalById("a-local").executeAsOne().folio_interno,
            "La mutación local pendiente no debe ser sobrescrita",
        )
        assertEquals(
            "SERVER-NEWER",
            database.oviAppDatabaseQueries.selectAnimalById("a-newer").executeAsOne().folio_interno,
        )
        // El watermark se queda en 08:00Z (< 10:00Z del registro omitido) para no perder a-local tras subirla.
        assertEquals(
            "2026-11-29T08:00:00Z",
            database.oviAppDatabaseQueries.selectSyncWatermark("r1").executeAsOne(),
        )
    }

    @Test
    fun returnsNotAuthenticatedOrRetryLaterWithoutAdvancingWatermark() = runTest {
        var status = HttpStatusCode.Unauthorized
        val client = HttpClient(MockEngine { respondError(status) })
        val engine = IncrementalPullEngine(
            database = database,
            api = KtorSyncPullApi(client, "https://api.baapp.mx", accessToken = { "jwt" }),
        )

        assertEquals(PullOutcome.NotAuthenticated, engine.pullIncremental("r1"))
        status = HttpStatusCode.ServiceUnavailable
        assertIs<PullOutcome.RetryLater>(engine.pullIncremental("r1"))
        assertNull(database.oviAppDatabaseQueries.selectSyncWatermark("r1").executeAsOneOrNull())
    }

    @Test
    fun olderServerSummaryDoesNotOverwriteNewerLocalFieldsOrPhotoKey() = runTest {
        database.oviAppDatabaseQueries.insertAnimal(
            id = "a-fresh",
            ranch_id = "r1",
            folio_interno = "OV-NEW",
            siniiga_chip = null,
            registro_uno = null,
            adn = null,
            breed = "DORPER",
            color = "Blanco",
            sex = "FEMALE",
            birth_date = "2024-01-01",
            weaning_date = null,
            parturition_type = "SIMPLE",
            conception_method = "MN",
            sire_id = null,
            dam_id = null,
            external_sire_folio = null,
            external_dam_folio = null,
            entry_reason = "BIRTH",
            criador_name = null,
            photo_s3_key = "r1/animals/new.jpg",
            birth_event_id = null,
            mortality_date = null,
            mortality_cause = null,
            life_stage = "ADULT",
            reproductive_status = "LACTATING",
            status = "ACTIVE",
            updated_at = "2026-11-30T12:00:00Z",
        )

        val client = HttpClient(MockEngine {
            respond(
                content = """
                    {
                      "items": [
                        {
                          "id": "a-fresh",
                          "ranchId": "r1",
                          "folioInterno": "OV-OLD",
                          "sex": "FEMALE",
                          "lifeStage": "ADULT",
                          "reproductiveStatus": "EMPTY",
                          "breed": "DORPER",
                          "color": "Blanco",
                          "birthDate": "2024-01-01",
                          "photoS3Key": "r1/animals/old.jpg",
                          "status": "ACTIVE",
                          "updatedAt": "2026-11-30T10:00:00Z"
                        }
                      ],
                      "page": 0,
                      "size": 50,
                      "totalElements": 1,
                      "totalPages": 1
                    }
                """.trimIndent(),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            )
        })

        val engine = IncrementalPullEngine(
            database = database,
            api = KtorSyncPullApi(client, "https://api.baapp.mx", accessToken = { "jwt" }),
        )
        engine.pullIncremental("r1")

        val row = database.oviAppDatabaseQueries.selectAnimalById("a-fresh").executeAsOne()
        assertEquals("OV-NEW", row.folio_interno)
        assertEquals("r1/animals/new.jpg", row.photo_s3_key)
        assertEquals("LACTATING", row.reproductive_status)
    }
}
