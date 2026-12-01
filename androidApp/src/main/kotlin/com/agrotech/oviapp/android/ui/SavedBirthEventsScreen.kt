package com.agrotech.oviapp.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agrotech.oviapp.android.ui.theme.FieldPalette
import com.agrotech.oviapp.auth.domain.UiAccessCapabilities
import com.agrotech.oviapp.births.domain.model.BirthImmutabilityPolicy
import com.agrotech.oviapp.births.domain.model.SavedBirthEvent
import com.agrotech.oviapp.births.domain.repository.BirthEventRepository
import kotlinx.coroutines.CancellationException

/**
 * Read-only view of saved birth events (APP-13 / RF-AND-04).
 *
 * Neither OWNER nor WORKER_BRANCH can edit offspring quantities or delete a saved birth.
 * All saved birth records are strictly read-only and display the audited correction notice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedBirthEventsScreen(
    ranchId: String,
    capabilities: UiAccessCapabilities,
    birthEventRepository: BirthEventRepository,
    onNavigateBack: () -> Unit
) {
    var births by remember { mutableStateOf<List<SavedBirthEvent>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var retryCounter by remember { mutableIntStateOf(0) }

    BackHandler { onNavigateBack() }

    LaunchedEffect(ranchId, retryCounter) {
        isLoading = true
        errorMessage = null
        try {
            births = birthEventRepository.getSavedBirthEvents(ranchId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorMessage = e.message ?: "No se pudieron cargar los nacimientos guardados."
        } finally {
            isLoading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Nacimientos Guardados", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    TextButton(
                        onClick = onNavigateBack,
                        modifier = Modifier.heightIn(min = 56.dp)
                    ) {
                        Text("← Volver", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.SemiBold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
        ) {
            if (capabilities.showBirthImmutabilityNotice) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(FieldPalette.WARNING_CONTAINER), RoundedCornerShape(10.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = BirthImmutabilityPolicy.AUDITED_CORRECTION_NOTICE,
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = Color(FieldPalette.WARNING_INK),
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            when {
                isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }
                errorMessage != null -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = errorMessage ?: "",
                                style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.error)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = { retryCounter += 1 },
                                modifier = Modifier.heightIn(min = 56.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                            ) {
                                Text("Reintentar")
                            }
                        }
                    }
                }
                births.isEmpty() -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Text(
                            text = "Aún no hay nacimientos guardados localmente en este rancho.",
                            style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(births, key = { it.id }) { birth ->
                            SavedBirthEventCard(birth = birth)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedBirthEventCard(birth: SavedBirthEvent) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Fecha: ${birth.birthDateIso}",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                )
                Box(
                    modifier = Modifier
                        .background(Color(FieldPalette.SOFT_PASTURE), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = birth.parturitionType,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color(FieldPalette.PASTURE),
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Madre: ${birth.damFolio ?: birth.damId}",
                style = MaterialTheme.typography.bodyMedium
            )
            if (!birth.sireFolio.isNullOrBlank() || !birth.sireId.isNullOrBlank()) {
                Text(
                    text = "Padre: ${birth.sireFolio ?: birth.sireId}",
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Nacidos vivos: ${birth.liveBirths} · Nacidos muertos: ${birth.stillborns}",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
            )
            Text(
                text = "Concepción: ${birth.conceptionMethod} · Evidencia: ${if (birth.hasPhoto) "Foto adjunta" else "Sin foto"}",
                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            )

            if (!birth.notes.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Notas: ${birth.notes}",
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
            }
        }
    }
}
