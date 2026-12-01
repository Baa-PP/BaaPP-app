package com.agrotech.oviapp.android

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.agrotech.oviapp.android.notifications.DeviceTokenWorker
import com.agrotech.oviapp.android.notifications.Notifications
import com.agrotech.oviapp.android.sync.OfflineSyncDependencies
import com.agrotech.oviapp.android.sync.OfflineSyncWorker
import com.agrotech.oviapp.animals.domain.model.AnimalFormState
import com.agrotech.oviapp.animals.domain.model.AnimalSaveResult
import com.agrotech.oviapp.animals.domain.repository.AnimalCommandRepository
import com.agrotech.oviapp.animals.domain.repository.AnimalInventoryRepository
import com.agrotech.oviapp.auth.domain.AuthRepository
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.auth.domain.SessionAuthorizationGuard
import com.agrotech.oviapp.auth.domain.SessionAuthorizationResult
import com.agrotech.oviapp.auth.domain.SessionWriteAction
import com.agrotech.oviapp.births.domain.model.BirthEventDraft
import com.agrotech.oviapp.births.domain.model.BirthSaveResult
import com.agrotech.oviapp.births.domain.repository.BirthEventRepository
import com.agrotech.oviapp.disposal.DisposalResult
import com.agrotech.oviapp.disposal.DisposeAnimalUseCase
import com.agrotech.oviapp.disposal.MortalityInput
import com.agrotech.oviapp.notifications.WeaningAlert
import com.agrotech.oviapp.summary.RanchSummaryUseCase
import com.agrotech.oviapp.sync.SyncOutcome
import com.agrotech.oviapp.weaning.ConfirmWeaningInput
import com.agrotech.oviapp.weaning.ConfirmWeaningResult
import com.agrotech.oviapp.weaning.ConfirmWeaningUseCase
import com.agrotech.oviapp.weaning.ExistingWeaningWeight
import com.agrotech.oviapp.weaning.PendingWeaningsUseCase
import com.agrotech.oviapp.weaning.WeaningList
import com.agrotech.oviapp.weights.RecordWeightResult
import com.agrotech.oviapp.weights.RecordWeightUseCase
import com.agrotech.oviapp.weights.WeightHistory
import com.agrotech.oviapp.weights.WeightInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainAppViewModel(
    application: Application,
    private val savedState: SavedStateHandle,
) : AndroidViewModel(application) {
    private val appContainer = AppContainer.from(application)

    var state by mutableStateOf<InitialState>(InitialState.Loading)
        private set
    var currentSession by mutableStateOf<AuthSession?>(null)
        private set
    var isBusy by mutableStateOf(false)
        private set
    var animalSaveState by mutableStateOf<AnimalSaveUiState>(AnimalSaveUiState.Idle)
        private set
    var birthSaveState by mutableStateOf<BirthSaveUiState>(BirthSaveUiState.Idle)
        private set
    var pendingSyncCount by mutableLongStateOf(0L)
        private set
    var unownedPendingSyncCount by mutableLongStateOf(0L)
        private set
    var isSyncing by mutableStateOf(false)
        private set
    var isLoggingOut by mutableStateOf(false)
        private set
    var syncFeedback by mutableStateOf<String?>(null)
        private set
    private var pendingCountRefreshGeneration = 0L

    /**
     * Aviso de destete tocado (APP-17) que la navegación debe abrir cuando haya sesión. Se guarda también en
     * el SavedStateHandle: si Android mata el proceso antes del login, el aviso sigue pendiente al volver.
     */
    var pendingWeaningAlert by mutableStateOf(restoreWeaningAlert())
        private set

    private val lifecycleLock = Any()
    private var isCleared = false

    private data class InitSnapshot(
        val dependencies: AppDependencies,
        val session: AuthSession?,
        val pendingSyncCount: Long,
        val unownedPendingSyncCount: Long,
    )

    init {
        initialize()
        viewModelScope.launch {
            var wasRunning = false
            WorkManager.getInstance(getApplication())
                .getWorkInfosForUniqueWorkFlow(OfflineSyncWorker.UNIQUE_NAME)
                .collect { infos ->
                    val states = infos.map { it.state }
                    val isRunning = WorkInfo.State.RUNNING in states
                    if (shouldRefreshPendingSyncCount(wasRunning = wasRunning, states = states)) {
                        refreshPendingSyncCount()
                    }
                    wasRunning = isRunning
                }
        }
    }

    fun updateSession(newSession: AuthSession?) {
        val previous = currentSession
        currentSession = newSession
        if (SessionAuthorizationGuard.normalizeAccountId(previous?.username) !=
            SessionAuthorizationGuard.normalizeAccountId(newSession?.username)
        ) {
            refreshPendingSyncCount()
        }
        onSessionChanged(previous, newSession)
    }

    fun logout() {
        val ready = state as? InitialState.Ready ?: return
        if (synchronized(lifecycleLock) { isCleared } || isLoggingOut) return
        isLoggingOut = true
        viewModelScope.launch {
            try {
                performLogout(ready.dependencies.authRepository) {
                    resetAnimalSaveState()
                    resetBirthSaveState()
                    updateSession(null)
                }
            } finally {
                isLoggingOut = false
            }
        }
    }

    fun openWeaningAlert(alert: WeaningAlert) {
        pendingWeaningAlert = alert
        savedState[WEANING_ALERT_KEY] = HashMap(alert.toData())
    }

    /** Ya atendido: se borra también del estado guardado para que no se vuelva a abrir. */
    fun weaningAlertHandled() {
        pendingWeaningAlert = null
        savedState.remove<HashMap<String, String>>(WEANING_ALERT_KEY)
    }

    private fun restoreWeaningAlert(): WeaningAlert? =
        savedState.get<HashMap<String, String>>(WEANING_ALERT_KEY)?.let { WeaningAlert.fromData(it) }

    private var sessionWork: Job? = null

    /**
     * Al entrar se registra el celular; al salir el siguiente usuario debe registrarlo de nuevo. Los cambios
     * de sesión se procesan uno tras otro: el registro del usuario nuevo nunca se encola antes de que termine
     * el logout pendiente del anterior.
     */
    private fun onSessionChanged(previous: AuthSession?, current: AuthSession?) {
        val context = getApplication<Application>()
        val userLeft = previous != null && (
            current == null ||
                SessionAuthorizationGuard.normalizeAccountId(current.username) !=
                SessionAuthorizationGuard.normalizeAccountId(previous.username)
            )
        val pending = sessionWork
        sessionWork = viewModelScope.launch {
            pending?.join()
            if (userLeft) {
                Notifications.registrar(context).onLogout()
                appContainer.resetSessionCache()
            }
            if (current != null) {
                DeviceTokenWorker.enqueue(context)
                OfflineSyncWorker.enqueueOnReconnect(context)
            }
        }
    }

    fun clearSyncFeedback() {
        syncFeedback = null
    }

    fun syncNow() {
        if (isSyncing) return
        val context = getApplication<Application>()
        isSyncing = true
        viewModelScope.launch {
            try {
                when (val outcome = OfflineSyncDependencies.syncNow(context)) {
                    is SyncOutcome.NothingToSync -> {
                        syncFeedback = "Todo está sincronizado."
                    }
                    is SyncOutcome.NotAuthenticated -> {
                        syncFeedback = "Inicia sesión para sincronizar los cambios."
                    }
                    is SyncOutcome.Success -> {
                        syncFeedback = when {
                            outcome.failedCount > 0 -> {
                                OfflineSyncWorker.enqueueOnReconnect(context)
                                "${outcome.syncedCount} sincronizado(s); ${outcome.failedCount} pendiente(s) de reintento."
                            }
                            outcome.missingPhotoCount > 0 -> {
                                "${outcome.syncedCount} sincronizado(s); ${outcome.missingPhotoCount} cambio(s) con foto local faltante (si es un ejemplar, edítalo para reemplazar o quitar la foto)."
                            }
                            else -> "${outcome.syncedCount} cambio(s) sincronizado(s)."
                        }
                    }
                    is SyncOutcome.RetryLater -> {
                        OfflineSyncWorker.enqueueOnReconnect(context)
                        syncFeedback = "Sin conexión o servidor ocupado. Se sincronizará automáticamente al reconectar."
                    }
                }
                refreshPendingSyncCount()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                OfflineSyncWorker.enqueueOnReconnect(context)
                syncFeedback = "No se pudo sincronizar ahora; se reintentará automáticamente."
            } finally {
                isSyncing = false
            }
        }
    }

    fun claimUnownedPendingMutations() {
        val accountId = SessionAuthorizationGuard.normalizeAccountId(currentSession?.username) ?: return
        val context = getApplication<Application>()
        viewModelScope.launch {
            val claimed = OfflineSyncDependencies.claimUnownedPendingForAccount(context, accountId)
            if (SessionAuthorizationGuard.normalizeAccountId(currentSession?.username) == accountId) {
                refreshPendingSyncCount()
                if (claimed > 0L) {
                    OfflineSyncWorker.enqueueOnReconnect(context)
                    syncNow()
                }
            }
        }
    }

    private fun refreshPendingSyncCount() {
        if (synchronized(lifecycleLock) { isCleared } || state !is InitialState.Ready) return
        val expectedAccountId = SessionAuthorizationGuard.normalizeAccountId(currentSession?.username)
        val generation = ++pendingCountRefreshGeneration
        viewModelScope.launch {
            val (accountCount, unownedCount) = withContext(Dispatchers.IO) {
                appContainer.pendingSyncCounts(expectedAccountId)
            }
            if (!synchronized(lifecycleLock) { isCleared } &&
                SessionAuthorizationGuard.normalizeAccountId(currentSession?.username) == expectedAccountId &&
                pendingCountRefreshGeneration == generation
            ) {
                pendingSyncCount = accountCount
                unownedPendingSyncCount = unownedCount
            }
        }
    }

    fun saveAnimal(draftKey: String, formState: AnimalFormState) {
        val ready = state as? InitialState.Ready ?: return
        if (synchronized(lifecycleLock) { isCleared }) return
        if (animalSaveState is AnimalSaveUiState.Saving) return

        animalSaveState = AnimalSaveUiState.Saving(draftKey)
        viewModelScope.launch {
            try {
                when (val res = ready.dependencies.commandRepository.saveAnimalOffline(formState)) {
                    is AnimalSaveResult.Success -> {
                        animalSaveState = AnimalSaveUiState.Success(
                            draftKey = draftKey,
                            localPhotoPath = formState.localPhotoPath
                        )
                        refreshPendingSyncCount()
                        OfflineSyncWorker.enqueueOnReconnect(getApplication())
                    }
                    is AnimalSaveResult.DuplicateFolio -> {
                        animalSaveState = AnimalSaveUiState.Error(draftKey, res.message)
                    }
                    is AnimalSaveResult.ValidationError -> {
                        animalSaveState = AnimalSaveUiState.Error(draftKey, res.message)
                    }
                    is AnimalSaveResult.Error -> {
                        animalSaveState = AnimalSaveUiState.Error(draftKey, res.message)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                animalSaveState = AnimalSaveUiState.Error(
                    draftKey,
                    e.message ?: "Error guardando el ejemplar localmente."
                )
            }
        }
    }

    fun resetAnimalSaveState() {
        animalSaveState = AnimalSaveUiState.Idle
    }

    fun saveBirthEvent(draftKey: String, draft: BirthEventDraft, todayDateIso: String) {
        val ready = state as? InitialState.Ready ?: return
        if (synchronized(lifecycleLock) { isCleared }) return
        if (birthSaveState is BirthSaveUiState.Saving) return

        birthSaveState = BirthSaveUiState.Saving(draftKey)
        viewModelScope.launch {
            try {
                when (val res = ready.dependencies.birthEventRepository.saveBirthEventOffline(draft, todayDateIso, draftKey)) {
                    is BirthSaveResult.Success -> {
                        birthSaveState = BirthSaveUiState.Success(draftKey, draft.localPhotoPath)
                        refreshPendingSyncCount()
                        OfflineSyncWorker.enqueueOnReconnect(getApplication())
                    }
                    is BirthSaveResult.DuplicateFolio -> {
                        birthSaveState = BirthSaveUiState.Error(draftKey, res.message)
                    }
                    is BirthSaveResult.ValidationError -> {
                        birthSaveState = BirthSaveUiState.Error(draftKey, res.message)
                    }
                    is BirthSaveResult.Error -> {
                        birthSaveState = BirthSaveUiState.Error(draftKey, res.message)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                birthSaveState = BirthSaveUiState.Error(
                    draftKey,
                    e.message ?: "Error guardando el evento de parto."
                )
            }
        }
    }

    fun resetBirthSaveState() {
        birthSaveState = BirthSaveUiState.Idle
    }

    suspend fun loadWeightHistory(animalId: String, ranchId: String): WeightHistory? {
        val ready = state as? InitialState.Ready ?: return null
        return withContext(Dispatchers.IO) {
            val row = appContainer.database().oviAppDatabaseQueries
                .selectAnimalById(animalId)
                .executeAsOneOrNull()
            if (row?.ranch_id != ranchId) return@withContext null
            ready.dependencies.recordWeight.history(animalId)
        }
    }

    suspend fun recordWeight(
        animalId: String,
        ranchId: String,
        input: WeightInput,
    ): RecordWeightResult {
        val ready = state as? InitialState.Ready ?: return RecordWeightResult.AnimalNotFound
        val guard = SessionAuthorizationGuard.authorizeWrite(
            sessionStorage = appContainer.sessionStorage(),
            targetRanchId = ranchId,
            action = SessionWriteAction.CAPTURE,
            missingSessionMessage = "No hay una cuenta activa para registrar pesajes.",
            deniedPermissionMessage = "No tienes permiso para registrar pesajes.",
            deniedRanchMessage = "El ejemplar está fuera del rancho autorizado.",
        )
        if (guard !is SessionAuthorizationResult.Authorized) {
            syncFeedback = when (guard) {
                is SessionAuthorizationResult.DeniedPermission -> guard.message
                is SessionAuthorizationResult.DeniedRanchScope -> guard.message
                is SessionAuthorizationResult.Authorized -> null
            }
            return RecordWeightResult.AnimalNotFound
        }
        val res = withContext(Dispatchers.IO) {
            val row = appContainer.database().oviAppDatabaseQueries
                .selectAnimalById(animalId)
                .executeAsOneOrNull()
            if (row?.ranch_id != ranchId) return@withContext RecordWeightResult.AnimalNotFound
            ready.dependencies.recordWeight.record(animalId, input)
        }
        if (res is RecordWeightResult.Recorded) {
            refreshPendingSyncCount()
            OfflineSyncWorker.enqueueOnReconnect(getApplication())
        }
        return res
    }

    suspend fun loadPendingWeanings(ranchId: String): WeaningList {
        val ready = state as? InitialState.Ready ?: return WeaningList(emptyList(), emptyList())
        return withContext(Dispatchers.IO) {
            ready.dependencies.pendingWeanings.list(ranchId)
        }
    }

    suspend fun loadExistingWeaningWeight(animalId: String, ranchId: String): ExistingWeaningWeight? {
        val ready = state as? InitialState.Ready ?: return null
        return withContext(Dispatchers.IO) {
            val row = appContainer.database().oviAppDatabaseQueries
                .selectAnimalById(animalId)
                .executeAsOneOrNull()
            if (row?.ranch_id != ranchId) return@withContext null
            ready.dependencies.confirmWeaning.existingWeaningWeight(animalId)
        }
    }

    suspend fun confirmWeaning(
        animalId: String,
        ranchId: String,
        input: ConfirmWeaningInput,
    ): ConfirmWeaningResult {
        val ready = state as? InitialState.Ready ?: return ConfirmWeaningResult.AnimalNotFound
        val guard = SessionAuthorizationGuard.authorizeWrite(
            sessionStorage = appContainer.sessionStorage(),
            targetRanchId = ranchId,
            action = SessionWriteAction.CAPTURE,
            missingSessionMessage = "No hay una cuenta activa para confirmar destetes.",
            deniedPermissionMessage = "No tienes permiso para confirmar destetes.",
            deniedRanchMessage = "El ejemplar está fuera del rancho autorizado.",
        )
        if (guard !is SessionAuthorizationResult.Authorized) {
            syncFeedback = when (guard) {
                is SessionAuthorizationResult.DeniedPermission -> guard.message
                is SessionAuthorizationResult.DeniedRanchScope -> guard.message
                is SessionAuthorizationResult.Authorized -> null
            }
            return ConfirmWeaningResult.AnimalNotFound
        }
        val res = withContext(Dispatchers.IO) {
            val row = appContainer.database().oviAppDatabaseQueries
                .selectAnimalById(animalId)
                .executeAsOneOrNull()
            if (row?.ranch_id != ranchId) return@withContext ConfirmWeaningResult.AnimalNotFound
            ready.dependencies.confirmWeaning.confirm(animalId, input)
        }
        if (res is ConfirmWeaningResult.Confirmed) {
            refreshPendingSyncCount()
            OfflineSyncWorker.enqueueOnReconnect(getApplication())
        }
        return res
    }

    suspend fun recordDeath(
        animalId: String,
        ranchId: String,
        input: MortalityInput,
    ): DisposalResult = executeDisposal(animalId, ranchId) {
        it.recordDeath(animalId, input)
    }

    suspend fun recordSale(
        animalId: String,
        ranchId: String,
    ): DisposalResult = executeDisposal(animalId, ranchId) {
        it.recordSale(animalId)
    }

    private suspend fun executeDisposal(
        animalId: String,
        ranchId: String,
        action: (DisposeAnimalUseCase) -> DisposalResult,
    ): DisposalResult {
        val ready = state as? InitialState.Ready ?: return DisposalResult.AnimalNotFound
        val guard = SessionAuthorizationGuard.authorizeWrite(
            sessionStorage = appContainer.sessionStorage(),
            targetRanchId = ranchId,
            action = SessionWriteAction.EDIT_GENERAL,
            missingSessionMessage = "No hay una cuenta activa para dar de baja ejemplares.",
            deniedPermissionMessage = "No tienes permiso para dar de baja ejemplares.",
            deniedRanchMessage = "El ejemplar está fuera del rancho autorizado.",
        )
        if (guard !is SessionAuthorizationResult.Authorized) {
            syncFeedback = when (guard) {
                is SessionAuthorizationResult.DeniedPermission -> guard.message
                is SessionAuthorizationResult.DeniedRanchScope -> guard.message
                is SessionAuthorizationResult.Authorized -> null
            }
            return DisposalResult.AnimalNotFound
        }
        val res = withContext(Dispatchers.IO) {
            val row = appContainer.database().oviAppDatabaseQueries
                .selectAnimalById(animalId)
                .executeAsOneOrNull()
            if (row?.ranch_id != ranchId) return@withContext DisposalResult.AnimalNotFound
            action(ready.dependencies.disposeAnimal)
        }
        if (res == DisposalResult.Done) {
            refreshPendingSyncCount()
            OfflineSyncWorker.enqueueOnReconnect(getApplication())
        }
        return res
    }

    fun retryInitialization() {
        if (isBusy) return
        initialize()
    }

    fun resetStorageAndRetry() {
        if (isBusy) return
        isBusy = true
        viewModelScope.launch {
            try {
                val deleted = appContainer.resetEncryptedSessionStorage()
                if (deleted) {
                    initializeInternal()
                } else {
                    state = InitialState.Error("No se pudo restablecer el almacenamiento seguro.")
                    isBusy = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state = InitialState.Error(e.message ?: "No se pudo restablecer el almacenamiento seguro.")
                isBusy = false
            }
        }
    }

    private fun initialize() {
        isBusy = true
        viewModelScope.launch {
            initializeInternal()
        }
    }

    private suspend fun initializeInternal() {
        state = InitialState.Loading
        try {
            val snapshot = withContext(Dispatchers.IO) {
                if (synchronized(lifecycleLock) { isCleared }) return@withContext null
                val deps = appContainer.appDependencies()
                val cachedSession = deps.authRepository.getCachedSession()
                val (initialPendingCount, initialUnownedCount) =
                    appContainer.pendingSyncCounts(cachedSession?.username)
                InitSnapshot(
                    dependencies = deps,
                    session = cachedSession,
                    pendingSyncCount = initialPendingCount,
                    unownedPendingSyncCount = initialUnownedCount,
                )
            } ?: return
            if (synchronized(lifecycleLock) { isCleared }) return
            currentSession = snapshot.session
            pendingSyncCount = snapshot.pendingSyncCount
            unownedPendingSyncCount = snapshot.unownedPendingSyncCount
            onSessionChanged(null, snapshot.session)
            state = InitialState.Ready(snapshot.dependencies)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            state = InitialState.Error(
                message = e.message ?: "No se pudo inicializar el almacenamiento seguro."
            )
        } finally {
            isBusy = false
        }
    }

    override fun onCleared() {
        super.onCleared()
        synchronized(lifecycleLock) {
            isCleared = true
        }
    }
}

internal fun shouldRefreshPendingSyncCount(wasRunning: Boolean, states: List<WorkInfo.State>): Boolean {
    val isRunning = WorkInfo.State.RUNNING in states
    val succeeded = WorkInfo.State.SUCCEEDED in states
    return (wasRunning && !isRunning) || succeeded
}

internal suspend fun performLogout(
    authRepository: AuthRepository,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    onSessionCleared: () -> Unit,
) {
    withContext(NonCancellable) {
        withContext(ioDispatcher) { authRepository.logout() }
        onSessionCleared()
    }
}

private const val WEANING_ALERT_KEY = "pending_weaning_alert"

sealed interface AnimalSaveUiState {
    data object Idle : AnimalSaveUiState
    data class Saving(val draftKey: String) : AnimalSaveUiState
    data class Success(val draftKey: String, val localPhotoPath: String?) : AnimalSaveUiState
    data class Error(val draftKey: String, val message: String) : AnimalSaveUiState
}

sealed interface BirthSaveUiState {
    data object Idle : BirthSaveUiState
    data class Saving(val draftKey: String) : BirthSaveUiState
    data class Success(val draftKey: String, val localPhotoPath: String?) : BirthSaveUiState
    data class Error(val draftKey: String, val message: String) : BirthSaveUiState
}

data class AppDependencies(
    val authRepository: AuthRepository,
    val inventoryRepository: AnimalInventoryRepository,
    val commandRepository: AnimalCommandRepository,
    val birthEventRepository: BirthEventRepository,
    val ranchSummary: RanchSummaryUseCase,
    val recordWeight: RecordWeightUseCase,
    val pendingWeanings: PendingWeaningsUseCase,
    val confirmWeaning: ConfirmWeaningUseCase,
    val disposeAnimal: DisposeAnimalUseCase,
)

sealed interface InitialState {
    data object Loading : InitialState
    data class Ready(val dependencies: AppDependencies) : InitialState
    data class Error(val message: String) : InitialState
}
