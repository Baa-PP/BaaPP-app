package com.agrotech.oviapp.android.sync

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import com.agrotech.oviapp.android.BuildConfig
import com.agrotech.oviapp.auth.data.AndroidEncryptedSessionStorage
import com.agrotech.oviapp.auth.data.KtorAuthService
import com.agrotech.oviapp.auth.data.TokenRefreshInterceptor
import com.agrotech.oviapp.auth.domain.SessionStorage
import com.agrotech.oviapp.db.DatabaseDriverFactory
import com.agrotech.oviapp.db.OviAppDatabase
import com.agrotech.oviapp.media.KtorMediaUploadApi
import com.agrotech.oviapp.photos.LocalPhotoRetentionManager
import com.agrotech.oviapp.photos.PhotoCompressionConfig
import com.agrotech.oviapp.sync.IncrementalPullEngine
import com.agrotech.oviapp.sync.KtorSyncBatchApi
import com.agrotech.oviapp.sync.KtorSyncPullApi
import com.agrotech.oviapp.sync.OfflineSyncEngine
import com.agrotech.oviapp.sync.PendingSyncQueue
import com.agrotech.oviapp.sync.PullOutcome
import com.agrotech.oviapp.sync.SyncOutcome
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Composición manual de sincronización offline-first para Android (APP-21).
 * Reutiliza el almacenamiento cifrado de sesión y el refresh JWT de `:shared`.
 */
object OfflineSyncDependencies {
    private val lock = Any()
    private val syncGate = Mutex()

    @Volatile
    private var cachedSessionStorage: SessionStorage? = null

    @Volatile
    private var cachedHttpClient: HttpClient? = null

    @Volatile
    private var cachedDriver: SqlDriver? = null

    @Volatile
    private var cachedDatabase: OviAppDatabase? = null

    private val apiBaseUrl: String = BuildConfig.API_BASE_URL
        .ifBlank { KtorAuthService.DEFAULT_BASE_URL }
        .trimEnd('/')
        .let { if (it.endsWith("/api/v1")) it else "$it/api/v1" }

    private fun sessionStorage(context: Context): SessionStorage =
        cachedSessionStorage ?: synchronized(lock) {
            cachedSessionStorage ?: AndroidEncryptedSessionStorage(context.applicationContext)
                .also { cachedSessionStorage = it }
        }

    private fun httpClient(context: Context): HttpClient =
        cachedHttpClient ?: synchronized(lock) {
            cachedHttpClient ?: TokenRefreshInterceptor.createAuthenticatedClient(
                sessionStorage = sessionStorage(context),
                baseUrl = apiBaseUrl,
            ).also { cachedHttpClient = it }
        }

    private fun database(context: Context): OviAppDatabase =
        cachedDatabase ?: synchronized(lock) {
            cachedDatabase ?: run {
                val driver = cachedDriver ?: DatabaseDriverFactory(context.applicationContext)
                    .createDriver()
                    .also { cachedDriver = it }
                OviAppDatabase(driver).also { cachedDatabase = it }
            }
        }

    private fun activeAccountId(context: Context): String? =
        sessionStorage(context).getSession()?.username?.takeIf { it.isNotBlank() }

    fun hasActiveSession(context: Context): Boolean =
        !sessionStorage(context).getSession()?.accessToken.isNullOrBlank() &&
            activeAccountId(context) != null

    fun pendingCount(context: Context): Long =
        PendingSyncQueue(database(context)).pendingCountForAccount(activeAccountId(context))

    fun unownedPendingCount(context: Context): Long =
        PendingSyncQueue(database(context)).unownedPendingCount()

    suspend fun claimUnownedPendingForAccount(context: Context, expectedAccountId: String): Long =
        syncGate.withLock {
            withContext(Dispatchers.IO) {
                val appContext = context.applicationContext
                if (activeAccountId(appContext) != expectedAccountId) {
                    return@withContext 0L
                }
                PendingSyncQueue(database(appContext)).claimUnownedPendingForAccount(expectedAccountId)
            }
        }

    fun engine(context: Context): OfflineSyncEngine {
        val appContext = context.applicationContext
        val session = sessionStorage(appContext).getSession()
        return createEngineForSession(
            appContext = appContext,
            expectedAccount = session?.username?.takeIf { it.isNotBlank() },
            expectedSessionId = session?.sessionId,
            expectedRanchId = session?.ranchId,
        )
    }

    private fun tokenProviderForSnapshot(
        appContext: Context,
        expectedAccount: String?,
        expectedSessionId: String?,
        expectedRanchId: String?,
    ): suspend () -> String? {
        val storage = sessionStorage(appContext)
        return {
            val session = storage.getSession()
            val currentAccount = session?.username?.takeIf { it.isNotBlank() }
            if (session != null &&
                expectedAccount != null &&
                currentAccount == expectedAccount &&
                session.sessionId == expectedSessionId &&
                session.ranchId == expectedRanchId
            ) {
                session.accessToken
            } else {
                null
            }
        }
    }

    private fun createEngineForSession(
        appContext: Context,
        expectedAccount: String?,
        expectedSessionId: String?,
        expectedRanchId: String?,
    ): OfflineSyncEngine {
        val db = database(appContext)
        val queue = PendingSyncQueue(db)
        val client = httpClient(appContext)
        val tokenProvider = tokenProviderForSnapshot(
            appContext = appContext,
            expectedAccount = expectedAccount,
            expectedSessionId = expectedSessionId,
            expectedRanchId = expectedRanchId,
        )
        val api = KtorSyncBatchApi(
            httpClient = client,
            baseUrl = apiBaseUrl,
            accessToken = tokenProvider,
            expectedRanchId = expectedRanchId,
        )
        val mediaApi = KtorMediaUploadApi(
            httpClient = client,
            baseUrl = apiBaseUrl,
            accessToken = tokenProvider,
            expectedRanchId = expectedRanchId,
        )
        val pendingPhotosDir = File(appContext.filesDir, PhotoCompressionConfig.PENDING_PHOTOS_DIR_NAME)
            .canonicalPath
        val retentionManager = LocalPhotoRetentionManager(db)
        return OfflineSyncEngine(
            queue = queue,
            api = api,
            pendingProvider = { queue.pendingForAccount(expectedAccount) },
            mediaUploadApi = mediaApi,
            onPhotoSynced = { path ->
                retentionManager.deleteIfUploadedAndUnreferenced(path, pendingPhotosDir)
            },
        )
    }

    private fun createPullEngineForSession(
        appContext: Context,
        expectedAccount: String?,
        expectedSessionId: String?,
        expectedRanchId: String?,
    ): IncrementalPullEngine {
        val db = database(appContext)
        val client = httpClient(appContext)
        val tokenProvider = tokenProviderForSnapshot(
            appContext = appContext,
            expectedAccount = expectedAccount,
            expectedSessionId = expectedSessionId,
            expectedRanchId = expectedRanchId,
        )
        return IncrementalPullEngine(
            database = db,
            api = KtorSyncPullApi(
                httpClient = client,
                baseUrl = apiBaseUrl,
                accessToken = tokenProvider,
                expectedRanchId = expectedRanchId,
            ),
        )
    }

    suspend fun syncNow(context: Context): SyncOutcome = syncGate.withLock {
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val session = sessionStorage(appContext).getSession()
            val snapshotAccount = session?.username?.takeIf { it.isNotBlank() }
                ?: return@withContext SyncOutcome.NotAuthenticated
            val snapshotSessionId = session.sessionId
            val snapshotRanchId = session.ranchId
            val stillSameAccount: () -> Boolean = {
                val current = sessionStorage(appContext).getSession()
                !current?.accessToken.isNullOrBlank() &&
                    current?.sessionId == snapshotSessionId &&
                    current.ranchId == snapshotRanchId &&
                    current.username?.takeIf { it.isNotBlank() } == snapshotAccount
            }

            val pushOutcome = createEngineForSession(
                appContext = appContext,
                expectedAccount = snapshotAccount,
                expectedSessionId = snapshotSessionId,
                expectedRanchId = snapshotRanchId,
            ).syncPending(
                isAuthenticated = stillSameAccount,
            )

            // Después de enviar mutaciones pendientes sin errores, traemos cambios del servidor (APP-23).
            if (pushOutcome is SyncOutcome.NothingToSync ||
                (pushOutcome is SyncOutcome.Success && pushOutcome.failedCount == 0)
            ) {
                val pullOutcome = createPullEngineForSession(
                    appContext = appContext,
                    expectedAccount = snapshotAccount,
                    expectedSessionId = snapshotSessionId,
                    expectedRanchId = snapshotRanchId,
                ).pullIncremental(
                    ranchId = snapshotRanchId,
                    isAuthenticated = stillSameAccount,
                )
                if (pullOutcome is PullOutcome.NotAuthenticated) {
                    return@withContext SyncOutcome.NotAuthenticated
                }
                if (pullOutcome is PullOutcome.RetryLater) {
                    return@withContext SyncOutcome.RetryLater(pullOutcome.reason, pullOutcome.cause)
                }
            }

            pushOutcome
        }
    }

    fun resetSessionCache() {
        val clientToClose = synchronized(lock) {
            cachedSessionStorage = null
            cachedHttpClient.also { cachedHttpClient = null }
        }
        clientToClose?.close()
    }
}
