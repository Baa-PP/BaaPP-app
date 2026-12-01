package com.agrotech.oviapp.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircle
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agrotech.oviapp.android.ui.theme.FieldDimens
import com.agrotech.oviapp.android.ui.theme.FieldPalette
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.auth.domain.UserRole
import com.agrotech.oviapp.summary.RanchSummary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    session: AuthSession,
    onLogoutClick: () -> Unit,
    onOpenInventoryClick: () -> Unit = {},
    onOpenRegisterAnimalClick: () -> Unit = {},
    onOpenBirthEventClick: () -> Unit = {},
    onOpenSavedBirthsClick: () -> Unit = {},
    loadSummary: (suspend (ranchId: String) -> RanchSummary)? = null,
    pendingSyncCount: Long = 0L,
    unownedPendingSyncCount: Long = 0L,
    isSyncing: Boolean = false,
    isLoggingOut: Boolean = false,
    syncFeedback: String? = null,
    onSyncFeedbackShown: () -> Unit = {},
    onSyncNowClick: () -> Unit = {},
    onClaimUnownedPendingClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val capabilities = remember(session) { session.uiCapabilities() }

    LaunchedEffect(syncFeedback) {
        val message = syncFeedback ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(message)
        onSyncFeedbackShown()
    }

    val showNotice: (String) -> Unit = { message ->
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    val friendlyRole = when (capabilities.role) {
        UserRole.OWNER -> "Propietario"
        UserRole.WORKER_BRANCH -> "Encargado"
        UserRole.VET_TECHNICIAN -> "Técnico Veterinario"
        UserRole.ASSOCIATION_SUPERUSER -> "Asociación"
    }

    val showSyncBanner = pendingSyncCount > 0L || unownedPendingSyncCount > 0L || isSyncing

    val captureActions = buildList {
        if (capabilities.canCapture) {
            add(
                DashboardAction(
                    title = "Alta de ejemplar",
                    subtitle = "Nuevo animal",
                    icon = Icons.Rounded.Add,
                    onClick = {
                        if (session.ranchId.isNullOrBlank()) {
                            showNotice("No tienes un rancho asignado para registrar ejemplares.")
                        } else {
                            onOpenRegisterAnimalClick()
                        }
                    }
                )
            )
            add(
                DashboardAction(
                    title = "Registrar parto",
                    subtitle = "Con foto (≤ 30 días)",
                    icon = Icons.Rounded.AddCircle,
                    onClick = {
                        if (session.ranchId.isNullOrBlank()) {
                            showNotice("No tienes un rancho asignado para registrar nacimientos.")
                        } else {
                            onOpenBirthEventClick()
                        }
                    }
                )
            )
        }
    }

    val browseActions = buildList {
        if (capabilities.canReadInventory) {
            add(
                DashboardAction(
                    title = "Inventario del rebaño",
                    subtitle = if (capabilities.canEditGeneralRecords) "Consultar y editar ejemplares" else "Consultar ejemplares",
                    icon = Icons.AutoMirrored.Rounded.List,
                    onClick = {
                        if (session.ranchId.isNullOrBlank()) {
                            showNotice("No tienes un rancho asignado para consultar inventario.")
                        } else {
                            onOpenInventoryClick()
                        }
                    }
                )
            )
            add(
                DashboardAction(
                    title = "Nacimientos guardados",
                    subtitle = "Historial de partos registrados",
                    icon = Icons.Rounded.DateRange,
                    onClick = {
                        if (session.ranchId.isNullOrBlank()) {
                            showNotice("No tienes un rancho asignado para consultar nacimientos.")
                        } else {
                            onOpenSavedBirthsClick()
                        }
                    }
                )
            )
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "B",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "BaaPP",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                )
                                Text(
                                    text = "${session.username} · $friendlyRole",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        TextButton(onClick = onLogoutClick, enabled = !isLoggingOut) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ExitToApp,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (isLoggingOut) "Saliendo…" else "Salir",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    )
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 16.dp)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (showSyncBanner) {
                SyncPendingBanner(
                    pendingSyncCount = pendingSyncCount,
                    unownedPendingSyncCount = unownedPendingSyncCount,
                    isSyncing = isSyncing,
                    enabled = !isSyncing && !isLoggingOut,
                    onSyncNowClick = onSyncNowClick,
                    onClaimUnownedPendingClick = onClaimUnownedPendingClick
                )
            }

            if (loadSummary != null) {
                var summaryState by remember(session) { mutableStateOf<RanchSummaryUi>(RanchSummaryUi.Loading) }
                LaunchedEffect(session) { summaryState = loadRanchSummary(session, loadSummary) }
                RanchSummarySection(summaryState)
            }

            if (captureActions.isEmpty() && browseActions.isEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                ) {
                    Text(
                        text = "Tu cuenta no tiene módulos habilitados para este rancho.",
                        style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                if (captureActions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Captura rápida",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            captureActions.forEach { action ->
                                PrimaryCaptureCard(
                                    action = action,
                                    enabled = !isLoggingOut,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                )
                            }
                            if (captureActions.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                if (browseActions.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Explorar",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                browseActions.forEachIndexed { idx, action ->
                                    BrowseRowItem(
                                        action = action,
                                        enabled = !isLoggingOut
                                    )
                                    if (idx < browseActions.lastIndex) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class DashboardAction(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val onClick: () -> Unit
)

@Composable
private fun PrimaryCaptureCard(
    action: DashboardAction,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = action.onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primary,
        shadowElevation = 2.dp,
        modifier = modifier.heightIn(min = 108.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = action.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = action.title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = action.subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BrowseRowItem(
    action: DashboardAction,
    enabled: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clickable(enabled = enabled, onClick = action.onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(FieldPalette.SOFT_PASTURE)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = action.icon,
                contentDescription = null,
                tint = Color(FieldPalette.PASTURE),
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = action.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = action.subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun SyncPendingBanner(
    pendingSyncCount: Long,
    unownedPendingSyncCount: Long,
    isSyncing: Boolean,
    enabled: Boolean,
    onSyncNowClick: () -> Unit,
    onClaimUnownedPendingClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(FieldPalette.SOFT_PASTURE)),
        border = BorderStroke(1.dp, Color(FieldPalette.PASTURE).copy(alpha = 0.25f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (pendingSyncCount > 0L || isSyncing) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = Color(FieldPalette.PASTURE),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = if (isSyncing) {
                                    "Sincronizando…"
                                } else {
                                    "$pendingSyncCount cambio(s) pendiente(s)"
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = Color(FieldPalette.PASTURE)
                                )
                            )
                            Text(
                                text = "Toca para subir a la nube",
                                style = MaterialTheme.typography.bodySmall.copy(color = Color(FieldPalette.PASTURE))
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Button(
                        onClick = onSyncNowClick,
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = FieldDimens.MIN_TOUCH_TARGET_DP.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(FieldPalette.PASTURE),
                            contentColor = Color(FieldPalette.ON_PASTURE)
                        )
                    ) {
                        Text(if (isSyncing) "Enviando…" else "Sincronizar")
                    }
                }
            }

            if (unownedPendingSyncCount > 0L) {
                Text(
                    text = "Hay $unownedPendingSyncCount captura(s) previa(s) sin cuenta asignada.",
                    style = MaterialTheme.typography.bodySmall.copy(color = Color(FieldPalette.WARNING_INK)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(FieldPalette.WARNING_CONTAINER), shape = RoundedCornerShape(10.dp))
                        .padding(10.dp)
                )
                OutlinedButton(
                    onClick = onClaimUnownedPendingClick,
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = FieldDimens.MIN_TOUCH_TARGET_DP.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Asignar a mi cuenta y sincronizar")
                }
            }
        }
    }
}
