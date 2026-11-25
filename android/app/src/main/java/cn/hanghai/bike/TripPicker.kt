package cn.hanghai.bike

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun TripPicker(
    origin: Place?,
    destination: Place?,
    working: Boolean,
    onSelect: (Endpoint) -> Unit,
    onSwap: () -> Unit,
    onImport: (Boolean) -> Unit,
    onPlan: () -> Unit,
    rentalTiming: RentalTiming,
    editTiming: () -> Unit,
    planned: Boolean,
    compact: Boolean = false,
    onToggleCompact: () -> Unit = {},
    fareBadge: String? = null,
    onOpenComparison: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.65f)),
    ) {
        AnimatedContent(
            targetState = compact && planned,
            transitionSpec = {
                (fadeIn(tween(200)) + expandVertically(tween(220)))
                    .togetherWith(fadeOut(tween(150)) + shrinkVertically(tween(200)))
                    .using(SizeTransform(clip = true))
            },
            label = "tripPickerCompact",
        ) { isCompact ->
            if (isCompact) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier =
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onToggleCompact)
                                .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "${origin?.name ?: "起点"}  →  ${destination?.name ?: "终点"}",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "修改地点",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = editTiming,
                            shape = RoundedCornerShape(9.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                "换车上限 ${rentalTiming.rideLimitMinutes} 分钟",
                                style = tabularStyle(MaterialTheme.typography.labelMedium),
                            )
                        }
                        if (
                            rentalTiming.pace != RidePace.Standard ||
                                rentalTiming.style != RideStyle.Standard
                        ) {
                            StationBadge(
                                text = "${rentalTiming.pace.label} · ${rentalTiming.style.label}",
                                accent = colors.onSurfaceVariant,
                                onClick = editTiming,
                            )
                        }
                        if (onOpenComparison != null && fareBadge != null) {
                            FilledTonalButton(
                                onClick = onOpenComparison,
                                shape = RoundedCornerShape(9.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    "重选方案 · $fareBadge",
                                    style = tabularStyle(MaterialTheme.typography.labelMedium),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "规划骑行",
                            Modifier.weight(1f).padding(start = 3.dp),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        TextButton(onClick = editTiming) {
                            Text("换车上限 ${rentalTiming.rideLimitMinutes} 分钟")
                        }
                        if (planned) {
                            TextButton(
                                onClick = onToggleCompact,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Text("收起")
                            }
                        }
                    }
                    if (
                        rentalTiming.pace != RidePace.Standard ||
                            rentalTiming.style != RideStyle.Standard
                    ) {
                        Text(
                            "${rentalTiming.pace.label} · ${rentalTiming.style.label}",
                            Modifier.align(Alignment.End).padding(end = 12.dp, bottom = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onImport(true) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("去高德选终点")
                        }
                        OutlinedButton(
                            onClick = { onImport(false) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("粘贴高德分享")
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            EndpointRow(Endpoint.Origin, origin) { onSelect(Endpoint.Origin) }
                            EndpointRow(Endpoint.Destination, destination) {
                                onSelect(Endpoint.Destination)
                            }
                        }
                        FilledTonalIconButton(
                            onClick = onSwap,
                            enabled = !working && origin != null && destination != null,
                            modifier = Modifier.size(44.dp).semantics { contentDescription = "交换起点和终点" },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("⇅", fontSize = 23.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    if (!planned) {
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = onPlan,
                            enabled = !working && origin != null && destination != null,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            if (working) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(if (working) "正在规划路线" else "规划路线", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EndpointRow(endpoint: Endpoint, station: Place?, clicked: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = clicked,
        shape =
            if (endpoint == Endpoint.Origin) RoundedCornerShape(16.dp, 16.dp, 6.dp, 6.dp)
            else RoundedCornerShape(6.dp, 6.dp, 16.dp, 16.dp),
        color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "选择${endpoint.label}" },
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(Modifier.size(29.dp), shape = CircleShape, color = endpoint.tint) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        endpoint.mark,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    endpoint.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    station?.name ?: "请选择${endpoint.label}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
