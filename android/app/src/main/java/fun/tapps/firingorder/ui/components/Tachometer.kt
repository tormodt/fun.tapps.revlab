package `fun`.tapps.firingorder.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `fun`.tapps.firingorder.PedalMixer
import `fun`.tapps.firingorder.audio.EngineMetadata
import `fun`.tapps.firingorder.audio.TelemetrySnapshot
import `fun`.tapps.firingorder.ui.theme.FiringColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun InstrumentCluster(
    engine: EngineMetadata?,
    telemetry: TelemetrySnapshot,
    peakPosG: Double,
    peakNegG: Double,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val redline = engine?.redline ?: 7000.0
    val scale = redline * 1.08
    val rpmFrac = (telemetry.rpm / scale).coerceIn(0.0, 1.0).toFloat()
    val shiftZone = (redline * 0.93 / scale).toFloat()
    val redZone = (redline / scale).toFloat()
    val isPropeller = engine?.propeller == true
    val shiftNow = !isPropeller && telemetry.gear > 0 && telemetry.gear < (engine?.gears ?: 6) &&
        telemetry.rpm > redline * 0.93

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(FiringColors.Surface)
            .border(1.dp, FiringColors.Outline, RoundedCornerShape(16.dp))
            .padding(horizontal = if (compact) 12.dp else 18.dp, vertical = if (compact) 10.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
    ) {
        // Top row: RPM + Gear + Speed
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = String.format(Locale.US, "%5d", telemetry.rpm.roundToInt()),
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontSize = if (compact) 28.sp else 40.sp,
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = when {
                            telemetry.limiter -> FiringColors.Red
                            shiftNow -> FiringColors.Amber
                            else -> FiringColors.TextPrimary
                        },
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "RPM",
                        style = MaterialTheme.typography.labelMedium,
                        color = FiringColors.TextSecondary,
                        modifier = Modifier.padding(bottom = if (compact) 4.dp else 6.dp),
                    )
                }
                if (telemetry.limiter || shiftNow) {
                    StatusBadge(
                        text = if (telemetry.limiter) "LIMIT" else "▲ SHIFT",
                        color = if (telemetry.limiter) FiringColors.Red else FiringColors.Green,
                    )
                } else {
                    StatusBadge(
                        text = if (telemetry.running) "RUNNING" else "OFF",
                        color = if (telemetry.running) FiringColors.Green else FiringColors.Amber,
                    )
                }
            }

            // Center Gear Badge
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(FiringColors.SurfaceElevated)
                    .border(
                        width = 1.5.dp,
                        color = when {
                            telemetry.limiter -> FiringColors.Red
                            shiftNow -> FiringColors.Green
                            else -> FiringColors.Outline
                        },
                        shape = RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = if (compact) 16.dp else 22.dp, vertical = if (compact) 6.dp else 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "GEAR",
                        style = MaterialTheme.typography.labelSmall,
                        color = FiringColors.TextMuted,
                    )
                    Text(
                        text = PedalMixer.formatGear(telemetry.gear, isPropeller),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Black,
                        fontSize = if (compact) 24.sp else 32.sp,
                        color = if (telemetry.gear == 0 && !isPropeller) FiringColors.Cyan else FiringColors.TextPrimary,
                    )
                }
            }

            // Right: Speed
            Column(horizontalAlignment = Alignment.End) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = String.format(Locale.US, "%3d", telemetry.kmh.roundToInt()),
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontSize = if (compact) 26.sp else 36.sp,
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum",
                        ),
                        color = FiringColors.TextPrimary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "km/h",
                        style = MaterialTheme.typography.labelMedium,
                        color = FiringColors.TextSecondary,
                        modifier = Modifier.padding(bottom = if (compact) 4.dp else 6.dp),
                    )
                }
                val cpuPct = (telemetry.cpuLoad * 100.0).roundToInt()
                val xruns = telemetry.xrunCount
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (telemetry.ecoMode) {
                        Text(
                            text = "ECO",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = FiringColors.Cyan,
                        )
                    }
                    Text(
                        text = if (xruns > 0) "CPU $cpuPct% · $xruns xrun" else "CPU $cpuPct%",
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            cpuPct > 85 -> FiringColors.Red
                            xruns > 0 -> FiringColors.Amber
                            else -> FiringColors.TextMuted
                        },
                    )
                }
            }
        }

        // Segmented LED RPM Bar
        RpmBar(
            fraction = rpmFrac,
            shiftZone = shiftZone,
            redZone = redZone,
            limiter = telemetry.limiter,
            height = if (compact) 18.dp else 24.dp,
        )

        // Bipolar G-Meter with Peak markers
        GMeterBar(
            g = telemetry.g,
            peakPosG = peakPosG,
            peakNegG = peakNegG,
            height = if (compact) 12.dp else 16.dp,
        )

        // Telemetry Metrics Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            MetricCell("POWER", "${telemetry.kw.roundToInt()} kW")
            MetricCell("TORQUE", "${telemetry.nm.roundToInt()} Nm")
            val bar = if (engine != null && engine.blown > 0) {
                String.format(Locale.US, "%+.2f bar", telemetry.boost)
            } else {
                String.format(Locale.US, "%.2f bar", telemetry.map * 1.013)
            }
            MetricCell(if (engine != null && engine.blown > 0) "BOOST" else "MAP", bar, highlight = telemetry.boost > 0.05)
            MetricCell("GAS", "${(telemetry.throttle * 100).roundToInt()}%")
            MetricCell("BRAKE", "${(telemetry.brake * 100).roundToInt()}%")
        }

        // Live event / state strip
        val statusText = when {
            telemetry.launchControl -> "LAUNCH CONTROL — RELEASE BRAKE" to FiringColors.Amber
            abs(telemetry.slip) > 0.3 && telemetry.kmh > 1.0 ->
                (if (telemetry.slip > 0) "WHEELSPIN" else "WHEELS LOCKING") to FiringColors.Red
            telemetry.tractionActive -> "TRACTION CONTROL" to FiringColors.Amber
            telemetry.clutchSlip -> "CLUTCH SLIPPING" to FiringColors.TextSecondary
            else -> null
        }
        if (statusText != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(statusText.second.copy(alpha = 0.16f))
                    .border(1.dp, statusText.second.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = statusText.first,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = statusText.second,
                )
            }
        }
    }
}

@Composable
private fun RpmBar(
    fraction: Float,
    shiftZone: Float,
    redZone: Float,
    limiter: Boolean,
    height: androidx.compose.ui.unit.Dp,
) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
    ) {
        val segments = 32
        val gap = 3.dp.toPx()
        val segW = (size.width - gap * (segments - 1)) / segments
        val litCount = (fraction * segments).toInt()

        for (i in 0 until segments) {
            val pos = (i + 0.5f) / segments
            val baseColor = when {
                pos >= redZone -> FiringColors.Red
                pos >= shiftZone -> FiringColors.Amber
                pos >= 0.65f -> Color(0xFF84CC16)
                else -> FiringColors.Green
            }
            val isLit = i < litCount || (limiter && pos >= redZone)
            val x = i * (segW + gap)
            drawRoundRect(
                color = if (isLit) baseColor else baseColor.copy(alpha = 0.14f),
                topLeft = Offset(x, 0f),
                size = Size(segW, size.height),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx()),
            )
        }
    }
}

@Composable
private fun GMeterBar(
    g: Double,
    peakPosG: Double,
    peakNegG: Double,
    height: androidx.compose.ui.unit.Dp,
) {
    val maxG = 1.6
    val displayG = if (abs(g) < 0.005) 0.0 else g
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = String.format(Locale.US, "%+.2f g", displayG),
            style = MaterialTheme.typography.labelSmall,
            color = when {
                displayG > 0.05 -> FiringColors.Green
                displayG < -0.05 -> FiringColors.Red
                else -> FiringColors.TextSecondary
            },
            modifier = Modifier.width(54.dp),
        )
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(height)
                .clip(RoundedCornerShape(4.dp))
                .background(FiringColors.SurfaceElevated),
        ) {
            val mid = size.width / 2f
            val clamped = (displayG / maxG).coerceIn(-1.0, 1.0).toFloat()
            if (clamped > 0f) {
                drawRect(
                    color = FiringColors.Green,
                    topLeft = Offset(mid, 0f),
                    size = Size(mid * clamped, size.height),
                )
            } else if (clamped < 0f) {
                val w = mid * (-clamped)
                drawRect(
                    color = FiringColors.Red,
                    topLeft = Offset(mid - w, 0f),
                    size = Size(w, size.height),
                )
            }

            // Peak markers
            if (peakPosG > 0.03) {
                val px = mid + mid * (peakPosG / maxG).coerceIn(0.0, 1.0).toFloat()
                drawRect(
                    color = FiringColors.Amber,
                    topLeft = Offset((px - 1.5.dp.toPx()).coerceIn(0f, size.width - 3.dp.toPx()), 0f),
                    size = Size(3.dp.toPx(), size.height),
                )
            }
            if (peakNegG < -0.03) {
                val nx = mid + mid * (peakNegG / maxG).coerceIn(-1.0, 0.0).toFloat()
                drawRect(
                    color = FiringColors.Amber,
                    topLeft = Offset((nx - 1.5.dp.toPx()).coerceIn(0f, size.width - 3.dp.toPx()), 0f),
                    size = Size(3.dp.toPx(), size.height),
                )
            }

            // Center tick
            drawRect(
                color = FiringColors.TextMuted,
                topLeft = Offset(mid - 1.dp.toPx(), 0f),
                size = Size(2.dp.toPx(), size.height),
            )
        }
        Text(
            text = String.format(Locale.US, "PK %.2f", maxOf(abs(peakPosG), abs(peakNegG))),
            style = MaterialTheme.typography.labelSmall,
            color = FiringColors.TextMuted,
            modifier = Modifier.width(50.dp),
        )
    }
}

@Composable
private fun MetricCell(label: String, value: String, highlight: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = FiringColors.TextMuted,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            color = if (highlight) FiringColors.Cyan else FiringColors.TextPrimary,
        )
    }
}

@Composable
private fun StatusBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = color,
        )
    }
}
