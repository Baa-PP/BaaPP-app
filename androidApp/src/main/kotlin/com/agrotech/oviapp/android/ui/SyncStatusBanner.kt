package com.agrotech.oviapp.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.agrotech.oviapp.android.ui.theme.FieldPalette

enum class SyncStatusTone {
    ONLINE_SYNCED,
    PENDING_OR_SYNCING,
    OFFLINE_PENDING,
    OFFLINE_IDLE,
}

data class SyncStatusPresentation(
    val label: String,
    val tone: SyncStatusTone,
)

fun resolveSyncStatusPresentation(
    isOnline: Boolean,
    pendingCount: Long,
    isSyncing: Boolean = false,
    unownedPendingCount: Long = 0L,
): SyncStatusPresentation {
    val safePending = pendingCount.coerceAtLeast(0L)
    val safeUnowned = unownedPendingCount.coerceAtLeast(0L)
    val savedCopy = if (safePending == 1L) {
        "1 cambio guardado en teléfono"
    } else {
        "$safePending cambios guardados en teléfono"
    }
    val unownedCopy = if (safeUnowned == 1L) {
        "1 cambio sin cuenta por asignar"
    } else {
        "$safeUnowned cambios sin cuenta por asignar"
    }
    return when {
        isSyncing && isOnline -> SyncStatusPresentation(
            label = if (safePending > 0L) {
                "En línea · Sincronizando ($safePending)..."
            } else {
                "En línea · Sincronizando..."
            },
            tone = SyncStatusTone.PENDING_OR_SYNCING,
        )
        isOnline && safePending == 0L && safeUnowned == 0L -> SyncStatusPresentation(
            label = "En línea · Todo sincronizado",
            tone = SyncStatusTone.ONLINE_SYNCED,
        )
        isOnline && safePending == 0L -> SyncStatusPresentation(
            label = "En línea · $unownedCopy",
            tone = SyncStatusTone.PENDING_OR_SYNCING,
        )
        isOnline -> SyncStatusPresentation(
            label = if (safeUnowned > 0L) {
                "En línea · $savedCopy (+$safeUnowned sin cuenta)"
            } else {
                "En línea · $savedCopy"
            },
            tone = SyncStatusTone.PENDING_OR_SYNCING,
        )
        safePending == 0L && safeUnowned == 0L -> SyncStatusPresentation(
            label = "Sin señal · Todo sincronizado",
            tone = SyncStatusTone.OFFLINE_IDLE,
        )
        safePending == 0L -> SyncStatusPresentation(
            label = "Sin señal · $unownedCopy",
            tone = SyncStatusTone.OFFLINE_PENDING,
        )
        else -> SyncStatusPresentation(
            label = if (safeUnowned > 0L) {
                "Sin señal · $savedCopy (+$safeUnowned sin cuenta)"
            } else {
                "Sin señal · $savedCopy"
            },
            tone = SyncStatusTone.OFFLINE_PENDING,
        )
    }
}

/**
 * Barra superior permanente en Compose con el estado de conectividad y mutaciones PENDING (APP-24).
 */
@Composable
fun SyncStatusBanner(
    isOnline: Boolean,
    pendingCount: Long,
    isSyncing: Boolean = false,
    unownedPendingCount: Long = 0L,
    modifier: Modifier = Modifier,
) {
    val presentation = resolveSyncStatusPresentation(
        isOnline = isOnline,
        pendingCount = pendingCount,
        isSyncing = isSyncing,
        unownedPendingCount = unownedPendingCount,
    )
    val (containerHex, inkHex) = when (presentation.tone) {
        SyncStatusTone.ONLINE_SYNCED -> FieldPalette.SOFT_PASTURE to FieldPalette.PASTURE
        SyncStatusTone.PENDING_OR_SYNCING -> FieldPalette.WARNING_CONTAINER to FieldPalette.WARNING_INK
        SyncStatusTone.OFFLINE_PENDING -> FieldPalette.ALERT_CONTAINER to FieldPalette.ALERT
        SyncStatusTone.OFFLINE_IDLE -> FieldPalette.NEUTRAL_CONTAINER to FieldPalette.NEUTRAL_INK
    }

    Surface(
        color = Color(containerHex),
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = presentation.label
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(Color(inkHex), shape = CircleShape),
            )
            Text(
                text = presentation.label,
                style = MaterialTheme.typography.labelLarge.copy(
                    color = Color(inkHex),
                    fontWeight = FontWeight.Bold,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
