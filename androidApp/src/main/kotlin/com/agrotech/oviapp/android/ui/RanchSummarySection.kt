package com.agrotech.oviapp.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agrotech.oviapp.android.ui.theme.FieldPalette
import com.agrotech.oviapp.auth.domain.AuthSession
import com.agrotech.oviapp.summary.RanchSummary
import kotlinx.coroutines.CancellationException

/** Estado de las tarjetas del resumen (APP-25). */
sealed interface RanchSummaryUi {
    data object Loading : RanchSummaryUi
    data class Ready(val summary: RanchSummary) : RanchSummaryUi

    /** Sin permiso de Lectura: igual que el inventario, no se muestran conteos del rancho. */
    data object NoPermission : RanchSummaryUi

    /** La sesión no tiene rancho asignado (o viene vacío). */
    data object Unassigned : RanchSummaryUi

    /** Falló la lectura de la base local; no es culpa de la sesión. */
    data object LoadError : RanchSummaryUi
}

/**
 * Decide qué mostrar en el resumen: exige el mismo permiso que el inventario y un rancho asignado antes
 * de leer la base, y distingue un fallo de lectura de una sesión sin rancho.
 */
internal suspend fun loadRanchSummary(
    session: AuthSession,
    loadSummary: suspend (ranchId: String) -> RanchSummary,
): RanchSummaryUi {
    if (!session.uiCapabilities().canReadInventory) return RanchSummaryUi.NoPermission
    val ranchId = session.ranchId
    if (ranchId.isNullOrBlank()) return RanchSummaryUi.Unassigned
    return try {
        RanchSummaryUi.Ready(loadSummary(ranchId))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        RanchSummaryUi.LoadError
    }
}

/**
 * Resumen moderno del rebaño: tarjeta Hero principal + desglose + fila de alertas.
 */
@Composable
fun RanchSummarySection(state: RanchSummaryUi, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (state) {
            RanchSummaryUi.Loading -> SummaryStateCard("Cargando resumen del rebaño…")
            RanchSummaryUi.NoPermission -> SummaryStateCard(
                "Sin permiso de lectura para ver el resumen del rancho."
            )
            RanchSummaryUi.Unassigned -> SummaryStateCard(
                "El resumen se muestra cuando la sesión tiene un rancho asignado."
            )
            RanchSummaryUi.LoadError -> SummaryStateCard(
                "No se pudieron leer los datos guardados en este celular. Intenta de nuevo al volver.",
                isError = true
            )
            is RanchSummaryUi.Ready -> {
                val s = state.summary

                HeroFlockCard(s)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BreakdownCard(
                        title = "Vientres",
                        accentColor = Color(FieldPalette.FEMALE),
                        detail = "${s.pregnantEwes} gest. · ${s.lactatingEwes} lact. · ${s.emptyEwes} vac.",
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    BreakdownCard(
                        title = "Crías",
                        accentColor = Color(FieldPalette.MALE),
                        detail = "${s.lactatingLambs} lact. · ${s.fatteningLambs} eng. · ${s.replacementLambs} reem.",
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StatusAlertCard(
                        label = "Destetes pendientes",
                        count = s.pendingWeanings,
                        alertStyle = AlertStyle.WARNING,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    StatusAlertCard(
                        label = "Mortalidad del mes",
                        count = s.deathsThisMonth,
                        alertStyle = AlertStyle.DANGER,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryStateCard(message: String, isError: Boolean = false) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun HeroFlockCard(summary: RanchSummary) {
    val heroBrush = Brush.linearGradient(
        colors = listOf(Color(0xFF14452F), Color(FieldPalette.PASTURE), Color(0xFF256D2B))
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(heroBrush)
            .semantics {
                contentDescription =
                    "Animales activos: ${summary.activeAnimals}. Vientres: ${summary.ewes}. Sementales: ${summary.rams}. Crías: ${summary.lambs}."
            }
            .padding(20.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "REBAÑO ACTIVO",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = Color.White.copy(alpha = 0.8f),
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.1.sp,
                ),
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = summary.activeAnimals.toString(),
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    ),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (summary.activeAnimals == 1L) "cabeza" else "cabezas",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = Color.White.copy(alpha = 0.85f),
                        fontWeight = FontWeight.Medium,
                    ),
                    modifier = Modifier.padding(bottom = 7.dp),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.14f))
                    .padding(vertical = 10.dp, horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HeroStatItem("Vientres", summary.ewes, Modifier.weight(1f))
                HeroDivider()
                HeroStatItem("Sementales", summary.rams, Modifier.weight(1f))
                HeroDivider()
                HeroStatItem("Crías", summary.lambs, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun HeroStatItem(label: String, count: Long, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            ),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = Color.White.copy(alpha = 0.85f),
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HeroDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(28.dp)
            .background(Color.White.copy(alpha = 0.22f))
    )
}

@Composable
private fun BreakdownCard(
    title: String,
    accentColor: Color,
    detail: String,
    modifier: Modifier = Modifier,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier.semantics { contentDescription = "$title: $detail" },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                )
            }
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private enum class AlertStyle { WARNING, DANGER }

@Composable
private fun StatusAlertCard(
    label: String,
    count: Long,
    alertStyle: AlertStyle,
    modifier: Modifier = Modifier,
) {
    val active = count > 0L
    val container = when {
        !active -> MaterialTheme.colorScheme.surface
        alertStyle == AlertStyle.WARNING -> Color(FieldPalette.WARNING_CONTAINER)
        else -> Color(FieldPalette.ALERT_CONTAINER)
    }
    val ink = when {
        !active -> MaterialTheme.colorScheme.onSurface
        alertStyle == AlertStyle.WARNING -> Color(FieldPalette.WARNING_INK)
        else -> Color(FieldPalette.ALERT)
    }
    val iconColor = when {
        !active -> MaterialTheme.colorScheme.primary
        alertStyle == AlertStyle.WARNING -> Color(FieldPalette.WARNING_INK)
        else -> Color(FieldPalette.ALERT)
    }
    val border = if (active) {
        ink.copy(alpha = 0.24f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        border = BorderStroke(1.dp, border),
        elevation = CardDefaults.cardElevation(defaultElevation = if (active) 0.dp else 1.dp),
        modifier = modifier
            .heightIn(min = 84.dp)
            .semantics { contentDescription = "$label: $count" },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        color = ink,
                    ),
                )
                Icon(
                    imageVector = if (active) Icons.Rounded.Warning else Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = iconColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
