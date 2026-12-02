package com.agrotech.oviapp.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.agrotech.oviapp.android.AnimalSaveUiState
import com.agrotech.oviapp.android.BirthSaveUiState
import com.agrotech.oviapp.android.InitialState
import com.agrotech.oviapp.android.MainAppViewModel
import com.agrotech.oviapp.android.performLogout
import com.agrotech.oviapp.animals.domain.model.AnimalFormState
import com.agrotech.oviapp.animals.domain.repository.AnimalCommandRepository
import com.agrotech.oviapp.animals.domain.repository.AnimalInventoryRepository
import com.agrotech.oviapp.auth.domain.AuthRepository
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.births.domain.model.BirthEventDraft
import com.agrotech.oviapp.births.domain.repository.BirthEventRepository
import com.agrotech.oviapp.domain.model.LifeStage
import com.agrotech.oviapp.domain.model.ReproductiveStatus
import com.agrotech.oviapp.notifications.WeaningAlert
import com.agrotech.oviapp.summary.RanchSummaryUseCase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MainApp(viewModel: MainAppViewModel) {
    val state = viewModel.state
    val isBusy = viewModel.isBusy

    when (state) {
        is InitialState.Loading -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(48.dp),
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 3.dp
                )
            }
        }
        is InitialState.Ready -> {
            Column(modifier = Modifier.fillMaxSize()) {
                SyncStatusBanner(
                    isOnline = viewModel.isOnline,
                    pendingCount = if (viewModel.currentSession != null) viewModel.pendingSyncCount else 0L,
                    isSyncing = viewModel.isSyncing,
                    unownedPendingCount = viewModel.unownedPendingSyncCount,
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .consumeWindowInsets(WindowInsets.statusBars)
                ) {
                    AppNavigation(
                        authRepository = state.dependencies.authRepository,
                        inventoryRepository = state.dependencies.inventoryRepository,
                        commandRepository = state.dependencies.commandRepository,
                        birthEventRepository = state.dependencies.birthEventRepository,
                        ranchSummary = state.dependencies.ranchSummary,
                        session = viewModel.currentSession,
                        onSessionChange = { viewModel.updateSession(it) },
                        animalSaveState = viewModel.animalSaveState,
                        onSaveAnimal = { draftKey, form -> viewModel.saveAnimal(draftKey, form) },
                        onResetAnimalSaveState = { viewModel.resetAnimalSaveState() },
                        birthSaveState = viewModel.birthSaveState,
                        onSaveBirthEvent = { key, draft, today -> viewModel.saveBirthEvent(key, draft, today) },
                        onResetBirthSaveState = { viewModel.resetBirthSaveState() },
                        weaningAlert = viewModel.pendingWeaningAlert,
                        onWeaningAlertHandled = { viewModel.weaningAlertHandled() },
                        pendingSyncCount = viewModel.pendingSyncCount,
                        unownedPendingSyncCount = viewModel.unownedPendingSyncCount,
                        isSyncing = viewModel.isSyncing,
                        syncFeedback = viewModel.syncFeedback,
                        onSyncFeedbackShown = { viewModel.clearSyncFeedback() },
                        onSyncNowClick = { viewModel.syncNow() },
                        onClaimUnownedPendingClick = { viewModel.claimUnownedPendingMutations() },
                        isLoggingOut = viewModel.isLoggingOut,
                        onLogoutClick = { viewModel.logout() }
                    )
                }
            }
        }
        is InitialState.Error -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Aviso de Almacenamiento",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        Button(
                            onClick = { viewModel.retryInitialization() },
                            enabled = !isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Text("Reintentar Inicio")
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { viewModel.resetStorageAndRetry() },
                            enabled = !isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Restablecer Sesión", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

private sealed interface AppScreen {
    data object Home : AppScreen
    data object Inventory : AppScreen
    data class AnimalDetail(val animalId: String) : AppScreen
    data class AnimalForm(val animalId: String? = null) : AppScreen
    data object BirthEvent : AppScreen
    data object SavedBirthEvents : AppScreen
}

private val AppScreenSaver = listSaver<AppScreen, String>(
    save = { screen ->
        when (screen) {
            is AppScreen.Home -> listOf("Home")
            is AppScreen.Inventory -> listOf("Inventory")
            is AppScreen.AnimalDetail -> listOf("AnimalDetail", screen.animalId)
            is AppScreen.AnimalForm -> listOf("AnimalForm", screen.animalId ?: "")
            is AppScreen.BirthEvent -> listOf("BirthEvent")
            is AppScreen.SavedBirthEvents -> listOf("SavedBirthEvents")
        }
    },
    restore = { saved ->
        when (saved.firstOrNull()) {
            "Inventory" -> AppScreen.Inventory
            "AnimalDetail" -> {
                val id = saved.getOrNull(1)
                if (!id.isNullOrBlank()) AppScreen.AnimalDetail(id) else AppScreen.Inventory
            }
            "AnimalForm" -> AppScreen.AnimalForm(saved.getOrNull(1)?.takeIf { it.isNotEmpty() })
            "BirthEvent" -> AppScreen.BirthEvent
            "SavedBirthEvents" -> AppScreen.SavedBirthEvents
            else -> AppScreen.Home
        }
    }
)

private val StringListSaver = listSaver<List<String>, String>(
    save = { it },
    restore = { it }
)

@Composable
fun AppNavigation(
    authRepository: AuthRepository,
    inventoryRepository: AnimalInventoryRepository,
    commandRepository: AnimalCommandRepository,
    birthEventRepository: BirthEventRepository,
    ranchSummary: RanchSummaryUseCase? = null,
    session: AuthSession?,
    onSessionChange: (AuthSession?) -> Unit,
    animalSaveState: AnimalSaveUiState = AnimalSaveUiState.Idle,
    onSaveAnimal: (String, AnimalFormState) -> Unit = { _, _ -> },
    onResetAnimalSaveState: () -> Unit = {},
    birthSaveState: BirthSaveUiState = BirthSaveUiState.Idle,
    onSaveBirthEvent: (String, BirthEventDraft, String) -> Unit = { _, _, _ -> },
    onResetBirthSaveState: () -> Unit = {},
    weaningAlert: WeaningAlert? = null,
    onWeaningAlertHandled: () -> Unit = {},
    pendingSyncCount: Long = 0L,
    unownedPendingSyncCount: Long = 0L,
    isSyncing: Boolean = false,
    syncFeedback: String? = null,
    onSyncFeedbackShown: () -> Unit = {},
    onSyncNowClick: () -> Unit = {},
    onClaimUnownedPendingClick: () -> Unit = {},
    isLoggingOut: Boolean = false,
    onLogoutClick: (() -> Unit)? = null
) {
    var currentScreen by rememberSaveable(stateSaver = AppScreenSaver) {
        mutableStateOf<AppScreen>(AppScreen.Home)
    }
    var detailBackStack by rememberSaveable(stateSaver = StringListSaver) {
        mutableStateOf(emptyList())
    }
    var returnToDetailId by rememberSaveable { mutableStateOf<String?>(null) }
    var inventoryTabIndex by rememberSaveable { mutableIntStateOf(0) }
    var inventorySearchQuery by rememberSaveable { mutableStateOf("") }
    var inventoryReproductiveStatus by rememberSaveable { mutableStateOf<ReproductiveStatus?>(null) }
    var inventoryLifeStage by rememberSaveable { mutableStateOf<LifeStage?>(null) }
    val inventoryListState = rememberLazyListState()
    var isLoading by remember { mutableStateOf(false) }
    var localIsLoggingOut by remember { mutableStateOf(false) }
    val logoutInProgress = isLoggingOut || localIsLoggingOut
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(session) {
        if (session == null) {
            detailBackStack = emptyList()
            returnToDetailId = null
            inventoryTabIndex = 0
            inventorySearchQuery = ""
            inventoryReproductiveStatus = null
            inventoryLifeStage = null
            currentScreen = AppScreen.Home
            errorMessage = null
        }
    }

    // Tocar un aviso de destete abre la ficha del cordero, solo si es del rancho de la sesión activa.
    LaunchedEffect(weaningAlert, session, logoutInProgress) {
        if (logoutInProgress) return@LaunchedEffect
        val alert = weaningAlert ?: return@LaunchedEffect
        val activeSession = session ?: return@LaunchedEffect
        if (alert.ranchId == activeSession.ranchId) {
            // Como al entrar desde el inventario: sin historial previo, "atrás" no repite el mismo cordero.
            detailBackStack = emptyList()
            currentScreen = AppScreen.AnimalDetail(alert.animalId)
        }
        onWeaningAlertHandled()
    }

    if (session != null) {
        val currentRanchId = session.ranchId
        val capabilities = session.uiCapabilities()
        when (val screen = currentScreen) {
            is AppScreen.Inventory -> {
                if (!currentRanchId.isNullOrBlank() && capabilities.canReadInventory) {
                    InventoryScreen(
                        ranchId = currentRanchId,
                        inventoryRepository = inventoryRepository,
                        onBackClick = { currentScreen = AppScreen.Home },
                        onAnimalClick = { animalId ->
                            detailBackStack = emptyList()
                            currentScreen = AppScreen.AnimalDetail(animalId)
                        },
                        onEditAnimalClick = if (capabilities.canEditGeneralRecords) {
                            { animalId ->
                                returnToDetailId = null
                                currentScreen = AppScreen.AnimalForm(animalId = animalId)
                            }
                        } else {
                            null
                        },
                        selectedTabIndex = inventoryTabIndex,
                        onSelectedTabIndexChange = { inventoryTabIndex = it },
                        searchQuery = inventorySearchQuery,
                        onSearchQueryChange = { inventorySearchQuery = it },
                        selectedReproductiveStatus = inventoryReproductiveStatus,
                        onSelectedReproductiveStatusChange = { inventoryReproductiveStatus = it },
                        selectedLifeStage = inventoryLifeStage,
                        onSelectedLifeStageChange = { inventoryLifeStage = it },
                        listState = inventoryListState
                    )
                } else {
                    LaunchedEffect(screen, currentRanchId, capabilities.canReadInventory) {
                        currentScreen = AppScreen.Home
                    }
                }
            }
            is AppScreen.AnimalDetail -> {
                if (!currentRanchId.isNullOrBlank() && capabilities.canReadInventory) {
                    AnimalDetailScreen(
                        animalId = screen.animalId,
                        ranchId = currentRanchId,
                        inventoryRepository = inventoryRepository,
                        onBackClick = {
                            if (detailBackStack.isNotEmpty()) {
                                val previousId = detailBackStack.last()
                                detailBackStack = detailBackStack.dropLast(1)
                                currentScreen = AppScreen.AnimalDetail(previousId)
                            } else {
                                currentScreen = AppScreen.Inventory
                            }
                        },
                        onNavigateToAnimal = { targetAnimalId ->
                            if (targetAnimalId != screen.animalId) {
                                detailBackStack = detailBackStack + screen.animalId
                                currentScreen = AppScreen.AnimalDetail(targetAnimalId)
                            }
                        },
                        onEditAnimalClick = if (capabilities.canEditGeneralRecords) {
                            { animalId ->
                                returnToDetailId = animalId
                                currentScreen = AppScreen.AnimalForm(animalId = animalId)
                            }
                        } else {
                            null
                        }
                    )
                } else {
                    LaunchedEffect(screen, currentRanchId, capabilities.canReadInventory) {
                        detailBackStack = emptyList()
                        currentScreen = AppScreen.Home
                    }
                }
            }
            is AppScreen.AnimalForm -> {
                val canOpenForm = if (screen.animalId != null) {
                    capabilities.canEditGeneralRecords
                } else {
                    capabilities.canCapture
                }
                if (!currentRanchId.isNullOrBlank() && canOpenForm) {
                    AnimalFormScreen(
                        ranchId = currentRanchId,
                        animalIdToEdit = screen.animalId,
                        commandRepository = commandRepository,
                        saveState = animalSaveState,
                        onSaveAnimal = onSaveAnimal,
                        onResetSaveState = onResetAnimalSaveState,
                        onNavigateBack = {
                            val detailTarget = returnToDetailId
                            returnToDetailId = null
                            currentScreen = when {
                                detailTarget != null -> AppScreen.AnimalDetail(detailTarget)
                                screen.animalId != null -> AppScreen.Inventory
                                else -> AppScreen.Home
                            }
                        }
                    )
                } else {
                    LaunchedEffect(screen, currentRanchId, canOpenForm) {
                        returnToDetailId = null
                        currentScreen = if (screen.animalId != null && capabilities.canReadInventory) {
                            AppScreen.Inventory
                        } else {
                            AppScreen.Home
                        }
                    }
                }
            }
            is AppScreen.BirthEvent -> {
                if (!currentRanchId.isNullOrBlank() && capabilities.canCapture) {
                    BirthEventScreen(
                        ranchId = currentRanchId,
                        registeredByUsername = session.username,
                        birthEventRepository = birthEventRepository,
                        saveState = birthSaveState,
                        onSaveBirthEvent = onSaveBirthEvent,
                        onResetSaveState = onResetBirthSaveState,
                        onNavigateBack = { currentScreen = AppScreen.Home }
                    )
                } else {
                    LaunchedEffect(screen, currentRanchId, capabilities.canCapture) {
                        currentScreen = AppScreen.Home
                    }
                }
            }
            is AppScreen.SavedBirthEvents -> {
                if (!currentRanchId.isNullOrBlank() && capabilities.canReadInventory) {
                    SavedBirthEventsScreen(
                        ranchId = currentRanchId,
                        capabilities = capabilities,
                        birthEventRepository = birthEventRepository,
                        onNavigateBack = { currentScreen = AppScreen.Home }
                    )
                } else {
                    LaunchedEffect(screen, currentRanchId, capabilities.canReadInventory) {
                        currentScreen = AppScreen.Home
                    }
                }
            }
            is AppScreen.Home -> {
                HomeScreen(
                    session = session,
                    loadSummary = ranchSummary?.let { useCase ->
                        { ranchId -> withContext(Dispatchers.IO) { useCase.summary(ranchId) } }
                    },
                    isLoggingOut = logoutInProgress,
                    onLogoutClick = {
                        if (logoutInProgress) return@HomeScreen
                        if (onLogoutClick != null) {
                            onLogoutClick()
                        } else {
                            localIsLoggingOut = true
                            scope.launch {
                                try {
                                    performLogout(authRepository) {
                                        onResetAnimalSaveState()
                                        onResetBirthSaveState()
                                        onSessionChange(null)
                                    }
                                } finally {
                                    localIsLoggingOut = false
                                }
                            }
                        }
                    },
                    onOpenInventoryClick = {
                        if (!logoutInProgress && !session.ranchId.isNullOrBlank() && capabilities.canReadInventory) {
                            currentScreen = AppScreen.Inventory
                        }
                    },
                    onOpenRegisterAnimalClick = {
                        if (!logoutInProgress && !session.ranchId.isNullOrBlank() && capabilities.canCapture) {
                            currentScreen = AppScreen.AnimalForm(animalId = null)
                        }
                    },
                    onOpenBirthEventClick = {
                        if (!logoutInProgress && !session.ranchId.isNullOrBlank() && capabilities.canCapture) {
                            currentScreen = AppScreen.BirthEvent
                        }
                    },
                    onOpenSavedBirthsClick = {
                        if (!logoutInProgress && !session.ranchId.isNullOrBlank() && capabilities.canReadInventory) {
                            currentScreen = AppScreen.SavedBirthEvents
                        }
                    },
                    pendingSyncCount = pendingSyncCount,
                    unownedPendingSyncCount = unownedPendingSyncCount,
                    isSyncing = isSyncing,
                    syncFeedback = syncFeedback,
                    onSyncFeedbackShown = onSyncFeedbackShown,
                    onSyncNowClick = { if (!logoutInProgress) onSyncNowClick() },
                    onClaimUnownedPendingClick = { if (!logoutInProgress) onClaimUnownedPendingClick() }
                )
            }
        }
    } else {
        LoginScreen(
            isLoading = isLoading,
            errorMessage = errorMessage,
            onLoginClick = { user, pass ->
                if (isLoading) return@LoginScreen
                isLoading = true
                errorMessage = null
                scope.launch {
                    val result = authRepository.login(user, pass)
                    isLoading = false
                    result.fold(
                        onSuccess = { newSession ->
                            onSessionChange(newSession)
                        },
                        onFailure = { error ->
                            errorMessage = error.message ?: "No se pudo iniciar sesión. Inténtalo de nuevo."
                        }
                    )
                }
            }
        )
    }
}
