package com.agrotech.oviapp.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agrotech.oviapp.android.ui.theme.FieldPalette
import com.agrotech.oviapp.android.ui.theme.SexIdentity
import com.agrotech.oviapp.animals.domain.model.EweInventoryItem
import com.agrotech.oviapp.animals.domain.model.InventoryTab
import com.agrotech.oviapp.animals.domain.model.LambInventoryItem
import com.agrotech.oviapp.animals.domain.model.RamInventoryItem
import com.agrotech.oviapp.animals.domain.repository.AnimalInventoryRepository
import com.agrotech.oviapp.domain.model.LifeStage
import com.agrotech.oviapp.domain.model.ReproductiveStatus
import com.agrotech.oviapp.domain.model.Sex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged

private data class PaginationTag(
    val ranchId: String,
    val tab: InventoryTab,
    val query: String,
    val reproductiveStatus: ReproductiveStatus?,
    val lifeStage: LifeStage?
) {
    fun matches(
        currentRanchId: String,
        currentTab: InventoryTab,
        currentQuery: String,
        currentReproductiveStatus: ReproductiveStatus?,
        currentLifeStage: LifeStage?
    ): Boolean = ranchId == currentRanchId &&
        tab == currentTab &&
        query == currentQuery &&
        reproductiveStatus == currentReproductiveStatus &&
        lifeStage == currentLifeStage
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun InventoryScreen(
    ranchId: String,
    inventoryRepository: AnimalInventoryRepository,
    onBackClick: () -> Unit,
    onAnimalClick: (String) -> Unit = {},
    onEditAnimalClick: ((String) -> Unit)? = null,
    selectedTabIndex: Int = 0,
    onSelectedTabIndexChange: (Int) -> Unit = {},
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    selectedReproductiveStatus: ReproductiveStatus? = null,
    onSelectedReproductiveStatusChange: (ReproductiveStatus?) -> Unit = {},
    selectedLifeStage: LifeStage? = null,
    onSelectedLifeStageChange: (LifeStage?) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier
) {
    val tabs = remember { InventoryTab.entries }
    val safeTabIndex = selectedTabIndex.coerceIn(0, tabs.lastIndex)
    val currentTab = tabs[safeTabIndex]

    var ewesList by remember { mutableStateOf<List<EweInventoryItem>>(emptyList()) }
    var ramsList by remember { mutableStateOf<List<RamInventoryItem>>(emptyList()) }
    var lambsList by remember { mutableStateOf<List<LambInventoryItem>>(emptyList()) }

    var isLoading by remember { mutableStateOf(false) }
    var activeRequestGeneration by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var initialRetryTrigger by remember { mutableIntStateOf(0) }
    var paginationRetryTrigger by remember { mutableIntStateOf(0) }
    var canLoadMore by remember { mutableStateOf(true) }
    var currentOffset by remember { mutableLongStateOf(0L) }
    val pageSize = 50L

    val focusManager = LocalFocusManager.current

    BackHandler(onBack = onBackClick)

    // Reload list when ranch, tab, search, or filters change (or initial load retry)
    LaunchedEffect(ranchId, currentTab, searchQuery, selectedReproductiveStatus, selectedLifeStage, initialRetryTrigger) {
        val requestGeneration = ++activeRequestGeneration
        isLoading = true
        loadError = null
        currentOffset = 0L
        canLoadMore = true
        ewesList = emptyList()
        ramsList = emptyList()
        lambsList = emptyList()
        try {
            when (currentTab) {
                InventoryTab.EWES -> {
                    val results = inventoryRepository.getEwesPaged(
                        ranchId = ranchId,
                        query = searchQuery,
                        reproductiveStatus = selectedReproductiveStatus,
                        limit = pageSize,
                        offset = 0L
                    )
                    ewesList = results
                    canLoadMore = results.size.toLong() == pageSize
                }
                InventoryTab.RAMS -> {
                    val results = inventoryRepository.getRamsPaged(
                        ranchId = ranchId,
                        query = searchQuery,
                        limit = pageSize,
                        offset = 0L
                    )
                    ramsList = results
                    canLoadMore = results.size.toLong() == pageSize
                }
                InventoryTab.LAMBS -> {
                    val results = inventoryRepository.getLambsPaged(
                        ranchId = ranchId,
                        query = searchQuery,
                        lifeStage = selectedLifeStage,
                        limit = pageSize,
                        offset = 0L
                    )
                    lambsList = results
                    canLoadMore = results.size.toLong() == pageSize
                }
            }
            currentOffset = pageSize
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (activeRequestGeneration == requestGeneration) {
                loadError = e.message ?: "No se pudo cargar el inventario."
            }
        } finally {
            if (activeRequestGeneration == requestGeneration) {
                isLoading = false
            }
        }
    }

    // Infinite scroll listener
    LaunchedEffect(ranchId, listState, currentTab, searchQuery, selectedReproductiveStatus, selectedLifeStage, paginationRetryTrigger) {
        val requestTag = PaginationTag(ranchId, currentTab, searchQuery, selectedReproductiveStatus, selectedLifeStage)
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val nearBottom = lastVisible >= totalItems - 5 && totalItems > 0
            nearBottom && canLoadMore && !isLoading && loadError == null
        }.distinctUntilChanged().collect { shouldLoadMore ->
            if (shouldLoadMore && canLoadMore && !isLoading && loadError == null) {
                val requestGeneration = ++activeRequestGeneration
                isLoading = true
                loadError = null
                val fetchOffset = currentOffset
                try {
                    when (currentTab) {
                        InventoryTab.EWES -> {
                            val more = inventoryRepository.getEwesPaged(
                                ranchId = ranchId,
                                query = searchQuery,
                                reproductiveStatus = selectedReproductiveStatus,
                                limit = pageSize,
                                offset = fetchOffset
                            )
                            if (requestTag.matches(ranchId, currentTab, searchQuery, selectedReproductiveStatus, selectedLifeStage)) {
                                ewesList = ewesList + more
                                canLoadMore = more.size.toLong() == pageSize
                                currentOffset = fetchOffset + pageSize
                            }
                        }
                        InventoryTab.RAMS -> {
                            val more = inventoryRepository.getRamsPaged(
                                ranchId = ranchId,
                                query = searchQuery,
                                limit = pageSize,
                                offset = fetchOffset
                            )
                            if (requestTag.matches(ranchId, currentTab, searchQuery, selectedReproductiveStatus, selectedLifeStage)) {
                                ramsList = ramsList + more
                                canLoadMore = more.size.toLong() == pageSize
                                currentOffset = fetchOffset + pageSize
                            }
                        }
                        InventoryTab.LAMBS -> {
                            val more = inventoryRepository.getLambsPaged(
                                ranchId = ranchId,
                                query = searchQuery,
                                lifeStage = selectedLifeStage,
                                limit = pageSize,
                                offset = fetchOffset
                            )
                            if (requestTag.matches(ranchId, currentTab, searchQuery, selectedReproductiveStatus, selectedLifeStage)) {
                                lambsList = lambsList + more
                                canLoadMore = more.size.toLong() == pageSize
                                currentOffset = fetchOffset + pageSize
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (activeRequestGeneration == requestGeneration) {
                        loadError = e.message ?: "Error al cargar más registros."
                    }
                } finally {
                    if (activeRequestGeneration == requestGeneration) {
                        isLoading = false
                    }
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Inventario del Rebaño",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                },
                navigationIcon = {
                    androidx.compose.material3.TextButton(
                        onClick = onBackClick,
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
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
        ) {
            // TabRow with exactly 3 tabs: Hembras, Sementales, Crías (strictly Sementales terminology)
            TabRow(
                selectedTabIndex = safeTabIndex,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        Modifier.tabIndicatorOffset(tabPositions[safeTabIndex]),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            ) {
                tabs.forEachIndexed { index, tab ->
                    Tab(
                        selected = safeTabIndex == index,
                        onClick = {
                            onSelectedTabIndexChange(index)
                            onSelectedReproductiveStatusChange(null)
                            onSelectedLifeStageChange(null)
                        },
                        text = {
                            Text(
                                text = tab.title,
                                fontWeight = if (safeTabIndex == index) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        modifier = Modifier.heightIn(min = 56.dp)
                    )
                }
            }

            // Search Bar (Folio / Arete or SINIIGA chip)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Buscar por arete interno o chip SINIIGA...") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                )

                // Tab-specific Filter Chips
                if (currentTab == InventoryTab.EWES) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val softFilterColors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(FieldPalette.SOFT_PASTURE),
                            selectedLabelColor = Color(FieldPalette.PASTURE)
                        )
                        FilterChip(
                            selected = selectedReproductiveStatus == null,
                            onClick = { onSelectedReproductiveStatusChange(null) },
                            label = { Text("Todas") },
                            colors = softFilterColors,
                            modifier = Modifier.heightIn(min = 56.dp)
                        )
                        FilterChip(
                            selected = selectedReproductiveStatus == ReproductiveStatus.EMPTY,
                            onClick = { onSelectedReproductiveStatusChange(ReproductiveStatus.EMPTY) },
                            label = { Text("Vacías") },
                            colors = softFilterColors,
                            modifier = Modifier.heightIn(min = 56.dp)
                        )
                        FilterChip(
                            selected = selectedReproductiveStatus == ReproductiveStatus.PREGNANT,
                            onClick = { onSelectedReproductiveStatusChange(ReproductiveStatus.PREGNANT) },
                            label = { Text("Gestantes") },
                            colors = softFilterColors,
                            modifier = Modifier.heightIn(min = 56.dp)
                        )
                        FilterChip(
                            selected = selectedReproductiveStatus == ReproductiveStatus.LACTATING,
                            onClick = { onSelectedReproductiveStatusChange(ReproductiveStatus.LACTATING) },
                            label = { Text("Lactando") },
                            colors = softFilterColors,
                            modifier = Modifier.heightIn(min = 56.dp)
                        )
                    }
                } else if (currentTab == InventoryTab.LAMBS) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val softFilterColors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(FieldPalette.SOFT_PASTURE),
                            selectedLabelColor = Color(FieldPalette.PASTURE)
                        )
                        FilterChip(
                            selected = selectedLifeStage == null,
                            onClick = { onSelectedLifeStageChange(null) },
                            label = { Text("Todas") },
                            colors = softFilterColors,
                            modifier = Modifier.heightIn(min = 56.dp)
                        )
                        FilterChip(
                            selected = selectedLifeStage == LifeStage.LAMB_LACTATING,
                            onClick = { onSelectedLifeStageChange(LifeStage.LAMB_LACTATING) },
                            label = { Text("Lactancia") },
                            colors = softFilterColors,
                            modifier = Modifier.heightIn(min = 56.dp)
                        )
                        FilterChip(
                            selected = selectedLifeStage == LifeStage.LAMB_FATTENING,
                            onClick = { onSelectedLifeStageChange(LifeStage.LAMB_FATTENING) },
                            label = { Text("Engorda") },
                            colors = softFilterColors,
                            modifier = Modifier.heightIn(min = 56.dp)
                        )
                        FilterChip(
                            selected = selectedLifeStage == LifeStage.EWE_REPLACEMENT,
                            onClick = { onSelectedLifeStageChange(LifeStage.EWE_REPLACEMENT) },
                            label = { Text("Reemplazo") },
                            colors = softFilterColors,
                            modifier = Modifier.heightIn(min = 56.dp)
                        )
                    }
                }
            }

            // LazyColumn (Fluid scroll with 1,000+ records)
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (currentTab) {
                        InventoryTab.EWES -> {
                            if (ewesList.isEmpty() && !isLoading && loadError == null) {
                                item { EmptyInventoryView("No se encontraron hembras activas.") }
                            } else {
                                items(ewesList, key = { it.id }) { ewe ->
                                    EweCard(
                                        ewe = ewe,
                                        onCardClick = { onAnimalClick(ewe.id) },
                                        onEditClick = onEditAnimalClick?.let { handler -> { handler(ewe.id) } }
                                    )
                                }
                            }
                        }
                        InventoryTab.RAMS -> {
                            if (ramsList.isEmpty() && !isLoading && loadError == null) {
                                item { EmptyInventoryView("No se encontraron sementales activos.") }
                            } else {
                                items(ramsList, key = { it.id }) { ram ->
                                    RamCard(
                                        ram = ram,
                                        onCardClick = { onAnimalClick(ram.id) },
                                        onEditClick = onEditAnimalClick?.let { handler -> { handler(ram.id) } }
                                    )
                                }
                            }
                        }
                        InventoryTab.LAMBS -> {
                            if (lambsList.isEmpty() && !isLoading && loadError == null) {
                                item { EmptyInventoryView("No se encontraron crías activas.") }
                            } else {
                                items(lambsList, key = { it.id }) { lamb ->
                                    LambCard(
                                        lamb = lamb,
                                        onCardClick = { onAnimalClick(lamb.id) },
                                        onEditClick = onEditAnimalClick?.let { handler -> { handler(lamb.id) } }
                                    )
                                }
                            }
                        }
                    }

                    if (loadError != null) {
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(FieldPalette.ALERT_CONTAINER))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = loadError!!,
                                        color = Color(FieldPalette.ALERT),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            loadError = null
                                            if (currentOffset == 0L) {
                                                isLoading = true
                                                initialRetryTrigger++
                                            } else {
                                                paginationRetryTrigger++
                                            }
                                        },
                                        modifier = Modifier.heightIn(min = 56.dp)
                                    ) {
                                        Text("Reintentar")
                                    }
                                }
                            }
                        }
                    }

                    if (isLoading) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary, strokeWidth = 3.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EweCard(ewe: EweInventoryItem, onCardClick: () -> Unit, onEditClick: (() -> Unit)?) {
    Card(
        onClick = onCardClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val femaleIdentity = SexIdentity.of(Sex.FEMALE)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = Sex.FEMALE.uiBadgeLabel(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color(femaleIdentity.content),
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = Modifier
                            .background(Color(femaleIdentity.container), shape = RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Arete: ${ewe.folioInterno}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                val (statusBg, statusColor) = when (ewe.reproductiveStatus) {
                    ReproductiveStatus.EMPTY -> Color(FieldPalette.NEUTRAL_CONTAINER) to Color(FieldPalette.NEUTRAL_INK)
                    ReproductiveStatus.PREGNANT -> Color(FieldPalette.PREGNANT_CONTAINER) to Color(FieldPalette.PREGNANT_INK)
                    ReproductiveStatus.LACTATING -> Color(FieldPalette.SOFT_PASTURE) to Color(FieldPalette.PASTURE)
                    else -> Color(FieldPalette.NEUTRAL_CONTAINER) to Color(FieldPalette.MUTED_INK)
                }

                Text(
                    text = ewe.reproductiveStatus.uiLabel(Sex.FEMALE),
                    style = MaterialTheme.typography.labelSmall.copy(color = statusColor, fontWeight = FontWeight.SemiBold),
                    modifier = Modifier
                        .background(statusBg, shape = RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Raza: ${ewe.breed} · Color: ${ewe.color}",
                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            )

            if (!ewe.siniigaChip.isNullOrBlank()) {
                Text(
                    text = "SINIIGA: ${ewe.siniigaChip}",
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
            }

            if (onEditClick != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onEditClick,
                        modifier = Modifier.heightIn(min = 56.dp)
                    ) {
                        Text("Editar Ficha", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun RamCard(ram: RamInventoryItem, onCardClick: () -> Unit, onEditClick: (() -> Unit)?) {
    Card(
        onClick = onCardClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val maleIdentity = SexIdentity.of(Sex.MALE)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "♂ Semental",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color(maleIdentity.content),
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = Modifier
                            .background(Color(maleIdentity.container), shape = RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Arete: ${ram.folioInterno}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                val scrotalText = ram.latestScrotalCircumferenceCm?.let { "CE: ${it} cm" } ?: "CE: Sin registro"
                Text(
                    text = scrotalText,
                    style = MaterialTheme.typography.labelSmall.copy(color = Color(maleIdentity.content), fontWeight = FontWeight.SemiBold),
                    modifier = Modifier
                        .background(Color(maleIdentity.container), shape = RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Raza: ${ram.breed} · Color: ${ram.color}",
                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            )

            if (!ram.siniigaChip.isNullOrBlank()) {
                Text(
                    text = "SINIIGA: ${ram.siniigaChip}",
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Crías engendradas:",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
                Text(
                    text = "${ram.activeOffspringCount} activas (${ram.totalOffspringCount} total)",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                )
            }

            if (onEditClick != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onEditClick,
                        modifier = Modifier.heightIn(min = 56.dp)
                    ) {
                        Text("Editar Ficha", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun LambCard(lamb: LambInventoryItem, onCardClick: () -> Unit, onEditClick: (() -> Unit)?) {
    val sexIdentity = SexIdentity.of(lamb.sex)

    Card(
        onClick = onCardClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = lamb.sex.uiBadgeLabel(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color(sexIdentity.content),
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = Modifier
                            .background(Color(sexIdentity.container), shape = RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Arete: ${lamb.folioInterno}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                Text(
                    text = lamb.lifeStage.uiLabel(),
                    style = MaterialTheme.typography.labelSmall.copy(color = Color(FieldPalette.PASTURE), fontWeight = FontWeight.SemiBold),
                    modifier = Modifier
                        .background(Color(FieldPalette.SOFT_PASTURE), shape = RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Raza: ${lamb.breed} · Color: ${lamb.color}",
                style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
            )

            if (!lamb.siniigaChip.isNullOrBlank()) {
                Text(
                    text = "SINIIGA: ${lamb.siniigaChip}",
                    style = MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                )
            }

            if (onEditClick != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onEditClick,
                        modifier = Modifier.heightIn(min = 56.dp)
                    ) {
                        Text("Editar Ficha", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyInventoryView(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 40.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
        )
    }
}
