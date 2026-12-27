package `fun`.tapps.firingorder.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import `fun`.tapps.firingorder.ui.theme.FiringColors
import kotlin.math.roundToInt

@Composable
fun PedalDeck(
    isPropeller: Boolean,
    touchGas: Float,
    touchBrake: Float,
    touchClutch: Float,
    latchedThrottle: Float,
    onGasChange: (Float) -> Unit,
    onBrakeChange: (Float) -> Unit,
    onClutchChange: (Float) -> Unit,
    onLatchedThrottleChange: (Float) -> Unit,
    onBlip: () -> Unit,
    onShift: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Hold-throttle slider (equivalent to 0-9 keys) + BLIP
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(FiringColors.Surface)
                .border(1.dp, FiringColors.Outline, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "HOLD ${(latchedThrottle * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = if (latchedThrottle > 0f) FiringColors.Green else FiringColors.TextSecondary,
            )
            Slider(
                value = latchedThrottle,
                onValueChange = onLatchedThrottleChange,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = FiringColors.Green,
                    activeTrackColor = FiringColors.Green,
                    inactiveTrackColor = FiringColors.SurfaceElevated,
                ),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(FiringColors.CyanDim)
                    .border(1.dp, FiringColors.Cyan.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                    .clickable(onClick = onBlip)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "BLIP",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = FiringColors.Cyan,
                )
            }
        }

        // Main multi-touch pedal row — each pedal has its own pointerInput scope so
        // holding Brake + Gas simultaneously triggers Launch Control.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!isPropeller) {
                // Gear shifter column
                Column(
                    modifier = Modifier
                        .weight(0.75f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ShiftButton(
                        label = "+",
                        sub = "UP",
                        color = FiringColors.Cyan,
                        onClick = { onShift(1) },
                        modifier = Modifier.weight(1.2f),
                    )
                    ShiftButton(
                        label = "N",
                        sub = "NEUTRAL",
                        color = FiringColors.TextSecondary,
                        onClick = { onShift(0) },
                        modifier = Modifier.weight(0.8f),
                    )
                    ShiftButton(
                        label = "−",
                        sub = "DOWN",
                        color = FiringColors.Cyan,
                        onClick = { onShift(-1) },
                        modifier = Modifier.weight(1.2f),
                    )
                }

                // Clutch pedal
                AnalogPedal(
                    label = "CLUTCH",
                    value = touchClutch,
                    color = FiringColors.Amber,
                    proportional = false,
                    onValueChange = onClutchChange,
                    modifier = Modifier
                        .weight(0.8f)
                        .fillMaxHeight(),
                )
            }

            // Brake pedal
            AnalogPedal(
                label = "BRAKE",
                value = touchBrake,
                color = FiringColors.Red,
                proportional = true,
                minPress = 0.55f,
                onValueChange = onBrakeChange,
                modifier = Modifier
                    .weight(if (isPropeller) 0.9f else 1.1f)
                    .fillMaxHeight(),
            )

            // Gas pedal (tallest, easiest thumb target)
            AnalogPedal(
                label = "GAS",
                value = touchGas,
                color = FiringColors.Green,
                proportional = true,
                minPress = 0.18f,
                onValueChange = onGasChange,
                modifier = Modifier
                    .weight(if (isPropeller) 1.5f else 1.35f)
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun ShiftButton(
    label: String,
    sub: String,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FiringColors.Surface)
            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = label,
                fontSize = 22.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace,
                color = color,
            )
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = FiringColors.TextMuted,
            )
        }
    }
}

@Composable
private fun AnalogPedal(
    label: String,
    value: Float,
    color: Color,
    proportional: Boolean,
    minPress: Float = 0.18f,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val active = value > 0.02f

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(FiringColors.Surface)
            .border(
                width = if (active) 2.dp else 1.dp,
                color = if (active) color else FiringColors.Outline,
                shape = RoundedCornerShape(14.dp),
            )
            .onSizeChanged { boxSize = it }
            .pointerInput(proportional, minPress) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    fun yToLevel(y: Float): Float {
                        if (!proportional || boxSize.height <= 0) return 1.0f
                        val frac = 1f - (y / boxSize.height.toFloat()).coerceIn(0f, 1f)
                        return (minPress + frac * (1f - minPress)).coerceIn(0f, 1f)
                    }
                    onValueChange(yToLevel(down.position.y))
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            onValueChange(yToLevel(change.position.y))
                            change.consume()
                        }
                    } finally {
                        onValueChange(0f)
                    }
                }
            },
    ) {
        // Fill bar growing from bottom to top
        if (active) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(value.coerceIn(0f, 1f))
                    .background(color.copy(alpha = 0.30f)),
            )
        }

        // Pedal grip grooves
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            repeat(5) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(FiringColors.Outline.copy(alpha = if (active) 0.7f else 0.45f)),
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "${(value * 100).roundToInt()}%",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = if (active) color else FiringColors.TextMuted,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (active) FiringColors.TextPrimary else FiringColors.TextSecondary,
            )
        }
    }
}
