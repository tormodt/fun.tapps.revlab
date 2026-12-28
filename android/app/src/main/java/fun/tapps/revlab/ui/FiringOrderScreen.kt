package `fun`.tapps.revlab.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import `fun`.tapps.revlab.FiringOrderUiState
import `fun`.tapps.revlab.FiringOrderViewModel
import `fun`.tapps.revlab.PedalMixer
import `fun`.tapps.revlab.TelemetryUiState
import `fun`.tapps.revlab.audio.EngineMetadata
import `fun`.tapps.revlab.ui.components.EngineList
import `fun`.tapps.revlab.ui.components.InstrumentCluster
import `fun`.tapps.revlab.ui.components.PedalDeck
import `fun`.tapps.revlab.ui.theme.FiringColors
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FiringOrderScreen(
    state: FiringOrderUiState,
    telemetryFlow: StateFlow<TelemetryUiState>,
    windowWidthClass: WindowWidthSizeClass,
    viewModel: FiringOrderViewModel,
) {
    var showEngineSheet by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FiringColors.Background)
            .safeDrawingPadding(),
    ) {
        when (windowWidthClass) {
            WindowWidthSizeClass.Expanded -> {
                ExpandedCockpit(
                    state = state,
                    telemetryFlow = telemetryFlow,
                    viewModel = viewModel,
                    onOpenAbout = { showAboutDialog = true },
                )
            }
            WindowWidthSizeClass.Medium -> {
                MediumCockpit(
                    state = state,
                    telemetryFlow = telemetryFlow,
                    viewModel = viewModel,
                    onOpenGarage = { showEngineSheet = true },
                    onOpenAbout = { showAboutDialog = true },
                )
            }
            else -> {
                CompactCockpit(
                    state = state,
                    telemetryFlow = telemetryFlow,
                    viewModel = viewModel,
                    onOpenGarage = { showEngineSheet = true },
                    onOpenAbout = { showAboutDialog = true },
                )
            }
        }

        // Transient status / error banner
        val message = state.audioError ?: state.bannerMessage
        if (message != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp, start = 16.dp, end = 16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (state.audioError != null) FiringColors.RedDim else FiringColors.SurfaceElevated)
                    .border(
                        1.dp,
                        if (state.audioError != null) FiringColors.Red else FiringColors.Amber,
                        RoundedCornerShape(10.dp),
                    )
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = FiringColors.TextPrimary,
                )
            }
        }
    }

    if (showEngineSheet && windowWidthClass != WindowWidthSizeClass.Expanded) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showEngineSheet = false },
            sheetState = sheetState,
            containerColor = FiringColors.Background,
            contentColor = FiringColors.TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.82f)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Engine Garage (${state.engines.size})",
                    style = MaterialTheme.typography.titleLarge,
                    color = FiringColors.TextPrimary,
                )
                Spacer(Modifier.height(10.dp))
                ScopedEngineList(
                    engines = state.engines,
                    selectedIndex = state.selectedEngineIndex,
                    telemetryFlow = telemetryFlow,
                    onSelect = {
                        viewModel.selectEngine(it)
                        showEngineSheet = false
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (showAboutDialog) {
        AboutCreditsDialog(onDismiss = { showAboutDialog = false })
    }
}

@Composable
private fun ScopedInstrumentCluster(
    engine: EngineMetadata?,
    telemetryFlow: StateFlow<TelemetryUiState>,
    compact: Boolean,
) {
    val tState by telemetryFlow.collectAsStateWithLifecycle()
    InstrumentCluster(
        engine = engine,
        telemetry = tState.telemetry,
        peakPosG = tState.peakPosG,
        peakNegG = tState.peakNegG,
        compact = compact,
    )
}

@Composable
private fun ScopedEngineList(
    engines: List<EngineMetadata>,
    selectedIndex: Int,
    telemetryFlow: StateFlow<TelemetryUiState>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tState by telemetryFlow.collectAsStateWithLifecycle()
    EngineList(
        engines = engines,
        selectedIndex = selectedIndex,
        switching = tState.telemetry.switchingEngine,
        onSelect = onSelect,
        modifier = modifier,
    )
}

@Composable
private fun ExpandedCockpit(
    state: FiringOrderUiState,
    telemetryFlow: StateFlow<TelemetryUiState>,
    viewModel: FiringOrderViewModel,
    onOpenAbout: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Permanent Engine Garage sidebar on tablets
        Column(
            modifier = Modifier
                .width(320.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(16.dp))
                .background(FiringColors.Surface.copy(alpha = 0.65f))
                .border(1.dp, FiringColors.Outline, RoundedCornerShape(16.dp))
                .padding(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "REV LAB",
                    style = MaterialTheme.typography.titleLarge,
                    color = FiringColors.TextPrimary,
                )
                Text(
                    text = if (state.ecoMode) "ECO 48kHz" else "LIVE 96kHz",
                    style = MaterialTheme.typography.labelSmall,
                    color = FiringColors.Cyan,
                )
            }
            Spacer(Modifier.height(8.dp))
            ScopedEngineList(
                engines = state.engines,
                selectedIndex = state.selectedEngineIndex,
                telemetryFlow = telemetryFlow,
                onSelect = viewModel::selectEngine,
                modifier = Modifier.weight(1f),
            )
        }

        // Right cockpit area
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TopEngineBar(
                state = state,
                telemetryFlow = telemetryFlow,
                showGarageButton = false,
                onPrev = viewModel::prevEngine,
                onNext = viewModel::nextEngine,
                onOpenGarage = {},
                onOpenAbout = onOpenAbout,
                onToggleRecord = viewModel::toggleRecording,
                onShareLast = viewModel::shareLastRecording,
            )

            ScopedInstrumentCluster(
                engine = state.currentEngine,
                telemetryFlow = telemetryFlow,
                compact = false,
            )

            ControlStrip(
                state = state,
                telemetryFlow = telemetryFlow,
                viewModel = viewModel,
                showInlineVolume = true,
            )

            PedalDeck(
                isPropeller = state.currentEngine?.propeller == true,
                touchGas = state.touchGas,
                touchBrake = state.touchBrake,
                touchClutch = state.touchClutch,
                latchedThrottle = state.latchedThrottle,
                onGasChange = viewModel::setGasTouch,
                onBrakeChange = viewModel::setBrakeTouch,
                onClutchChange = viewModel::setClutchTouch,
                onLatchedThrottleChange = viewModel::setLatchedThrottle,
                onBlip = viewModel::blipThrottle,
                onShift = viewModel::shift,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MediumCockpit(
    state: FiringOrderUiState,
    telemetryFlow: StateFlow<TelemetryUiState>,
    viewModel: FiringOrderViewModel,
    onOpenGarage: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TopEngineBar(
                state = state,
                telemetryFlow = telemetryFlow,
                showGarageButton = true,
                onPrev = viewModel::prevEngine,
                onNext = viewModel::nextEngine,
                onOpenGarage = onOpenGarage,
                onOpenAbout = onOpenAbout,
                onToggleRecord = viewModel::toggleRecording,
                onShareLast = viewModel::shareLastRecording,
            )
            ScopedInstrumentCluster(
                engine = state.currentEngine,
                telemetryFlow = telemetryFlow,
                compact = true,
            )
            ControlStrip(
                state = state,
                telemetryFlow = telemetryFlow,
                viewModel = viewModel,
                showInlineVolume = false,
            )
            VolumeBar(
                volume = state.volume,
                onVolumeChange = viewModel::setVolume,
            )
        }

        PedalDeck(
            isPropeller = state.currentEngine?.propeller == true,
            touchGas = state.touchGas,
            touchBrake = state.touchBrake,
            touchClutch = state.touchClutch,
            latchedThrottle = state.latchedThrottle,
            onGasChange = viewModel::setGasTouch,
            onBrakeChange = viewModel::setBrakeTouch,
            onClutchChange = viewModel::setClutchTouch,
            onLatchedThrottleChange = viewModel::setLatchedThrottle,
            onBlip = viewModel::blipThrottle,
            onShift = viewModel::shift,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        )
    }
}

@Composable
private fun CompactCockpit(
    state: FiringOrderUiState,
    telemetryFlow: StateFlow<TelemetryUiState>,
    viewModel: FiringOrderViewModel,
    onOpenGarage: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TopEngineBar(
            state = state,
            telemetryFlow = telemetryFlow,
            showGarageButton = true,
            onPrev = viewModel::prevEngine,
            onNext = viewModel::nextEngine,
            onOpenGarage = onOpenGarage,
            onOpenAbout = onOpenAbout,
            onToggleRecord = viewModel::toggleRecording,
            onShareLast = viewModel::shareLastRecording,
        )

        ScopedInstrumentCluster(
            engine = state.currentEngine,
            telemetryFlow = telemetryFlow,
            compact = true,
        )

        ControlStrip(
            state = state,
            telemetryFlow = telemetryFlow,
            viewModel = viewModel,
            showInlineVolume = false,
        )

        VolumeBar(
            volume = state.volume,
            onVolumeChange = viewModel::setVolume,
        )

        PedalDeck(
            isPropeller = state.currentEngine?.propeller == true,
            touchGas = state.touchGas,
            touchBrake = state.touchBrake,
            touchClutch = state.touchClutch,
            latchedThrottle = state.latchedThrottle,
            onGasChange = viewModel::setGasTouch,
            onBrakeChange = viewModel::setBrakeTouch,
            onClutchChange = viewModel::setClutchTouch,
            onLatchedThrottleChange = viewModel::setLatchedThrottle,
            onBlip = viewModel::blipThrottle,
            onShift = viewModel::shift,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TopEngineBar(
    state: FiringOrderUiState,
    telemetryFlow: StateFlow<TelemetryUiState>,
    showGarageButton: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onOpenGarage: () -> Unit,
    onOpenAbout: () -> Unit,
    onToggleRecord: () -> Unit,
    onShareLast: () -> Unit,
) {
    val engine = state.currentEngine
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(FiringColors.Surface)
            .border(1.dp, FiringColors.Outline, RoundedCornerShape(14.dp))
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrev, modifier = Modifier.size(38.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous engine", tint = FiringColors.TextPrimary)
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = showGarageButton, onClick = onOpenGarage)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = engine?.let { "${it.index + 1}. ${it.name}" } ?: "Loading…",
                    style = MaterialTheme.typography.titleMedium,
                    color = FiringColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                SwitchingSpinner(telemetryFlow = telemetryFlow)
            }
            Text(
                text = engine?.blurb ?: "",
                style = MaterialTheme.typography.labelSmall,
                color = FiringColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(onClick = onNext, modifier = Modifier.size(38.dp)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next engine", tint = FiringColors.TextPrimary)
        }

        if (showGarageButton) {
            IconButton(onClick = onOpenGarage, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Tune, contentDescription = "Engine list", tint = FiringColors.Cyan)
            }
        }

        IconButton(onClick = onToggleRecord, modifier = Modifier.size(36.dp)) {
            Icon(
                imageVector = if (state.isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                contentDescription = if (state.isRecording) "Stop recording" else "Record WAV",
                tint = if (state.isRecording) FiringColors.Red else FiringColors.TextSecondary,
            )
        }

        if (state.lastRecordingFile != null && !state.isRecording) {
            IconButton(onClick = onShareLast, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Share, contentDescription = "Share WAV", tint = FiringColors.Cyan)
            }
        }

        IconButton(onClick = onOpenAbout, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Default.Info, contentDescription = "About & Credits", tint = FiringColors.TextSecondary)
        }
    }
}

@Composable
private fun SwitchingSpinner(telemetryFlow: StateFlow<TelemetryUiState>) {
    val tState by telemetryFlow.collectAsStateWithLifecycle()
    if (tState.telemetry.switchingEngine) {
        CircularProgressIndicator(
            modifier = Modifier.size(13.dp),
            strokeWidth = 2.dp,
            color = FiringColors.Cyan,
        )
    }
}

@Composable
private fun IgnitionChip(
    telemetryFlow: StateFlow<TelemetryUiState>,
    onClick: () -> Unit,
) {
    val tState by telemetryFlow.collectAsStateWithLifecycle()
    val running = tState.telemetry.running
    ToggleChip(
        label = if (running) "IGN ON" else "START",
        active = running,
        activeColor = FiringColors.Green,
        onClick = onClick,
        leadingIcon = {
            Icon(
                Icons.Default.PowerSettingsNew,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = if (running) FiringColors.Green else FiringColors.Amber,
            )
        },
    )
}

@Composable
private fun ControlStrip(
    state: FiringOrderUiState,
    telemetryFlow: StateFlow<TelemetryUiState>,
    viewModel: FiringOrderViewModel,
    showInlineVolume: Boolean,
) {
    val isProp = state.currentEngine?.propeller == true
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IgnitionChip(
            telemetryFlow = telemetryFlow,
            onClick = viewModel::toggleIgnition,
        )
        ToggleChip(
            label = "COLD START",
            active = false,
            activeColor = FiringColors.Cyan,
            onClick = viewModel::coldStart,
        )
        ToggleChip(
            label = "AUTO DRIVE",
            active = state.autoDrive,
            activeColor = FiringColors.Amber,
            onClick = viewModel::toggleAutoDrive,
        )
        ToggleChip(
            label = if (state.carSpeedMode) "CAR · ${state.carSpeedSource}" else "CAR SPEED",
            active = state.carSpeedMode,
            activeColor = FiringColors.Cyan,
            onClick = viewModel::toggleCarSpeedMode,
        )
        if (!isProp) {
            ToggleChip(
                label = if (state.autoGearbox) "AUTO GBX" else "MANUAL GBX",
                active = state.autoGearbox,
                activeColor = FiringColors.Cyan,
                onClick = viewModel::toggleAutoGearbox,
            )
            ToggleChip(
                label = if (state.tractionControl) "TC ON" else "TC OFF",
                active = state.tractionControl,
                activeColor = FiringColors.Green,
                onClick = viewModel::toggleTractionControl,
            )
        }
        ToggleChip(
            label = if (state.ecoMode) "ECO 48k" else "HQ 96k",
            active = state.ecoMode,
            activeColor = FiringColors.Cyan,
            onClick = viewModel::toggleEcoMode,
        )
        ToggleChip(
            label = PedalMixer.micLabel(state.mic).uppercase(),
            active = state.mic != 0,
            activeColor = FiringColors.Cyan,
            onClick = viewModel::cycleMic,
            leadingIcon = {
                Icon(
                    Icons.Default.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = if (state.mic != 0) FiringColors.Cyan else FiringColors.TextSecondary,
                )
            },
        )

        if (showInlineVolume) {
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .width(200.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(FiringColors.Surface)
                    .border(1.dp, FiringColors.Outline, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = FiringColors.TextSecondary, modifier = Modifier.size(16.dp))
                Slider(
                    value = state.volume,
                    onValueChange = viewModel::setVolume,
                    valueRange = 0f..1.5f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = FiringColors.Cyan,
                        activeTrackColor = FiringColors.Cyan,
                        inactiveTrackColor = FiringColors.SurfaceElevated,
                    ),
                )
                Text(
                    text = "${(state.volume * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = FiringColors.TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun VolumeBar(
    volume: Float,
    onVolumeChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(FiringColors.Surface)
            .border(1.dp, FiringColors.Outline, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = "Volume", tint = FiringColors.TextSecondary, modifier = Modifier.size(18.dp))
        Slider(
            value = volume,
            onValueChange = onVolumeChange,
            valueRange = 0f..1.5f,
            modifier = Modifier
                .weight(1f)
                .height(28.dp),
            colors = SliderDefaults.colors(
                thumbColor = FiringColors.Cyan,
                activeTrackColor = FiringColors.Cyan,
                inactiveTrackColor = FiringColors.SurfaceElevated,
            ),
        )
        Text(
            text = "${(volume * 100).roundToInt()}%",
            style = MaterialTheme.typography.labelSmall,
            color = FiringColors.TextSecondary,
            modifier = Modifier.width(36.dp),
        )
    }
}

@Composable
private fun ToggleChip(
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) activeColor.copy(alpha = 0.18f) else FiringColors.Surface)
            .border(
                width = 1.dp,
                color = if (active) activeColor else FiringColors.Outline,
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (leadingIcon != null) {
            leadingIcon()
        } else {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (active) activeColor else FiringColors.TextMuted),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = if (active) activeColor else FiringColors.TextSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun AboutCreditsDialog(onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    val mitText = """
        MIT License

        Copyright (c) 2026 Meenic

        Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

        The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

        THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
    """.trimIndent()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FiringColors.Surface,
        titleContentColor = FiringColors.TextPrimary,
        textContentColor = FiringColors.TextSecondary,
        title = { Text("About Rev Lab", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Rev Lab (fun.tapps.revlab) synthesizes 25 engines live at up to 96 kHz with zero audio samples.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = FiringColors.TextPrimary,
                )
                Text(
                    text = "Engine physics simulation originally created by Meenic in Meenic/firing-order (MIT License).",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { uriHandler.openUri("https://github.com/Meenic/firing-order") }) {
                        Text("Original Repo", color = FiringColors.Cyan)
                    }
                    TextButton(onClick = { uriHandler.openUri("https://revlab.tapps.fun/info.html") }) {
                        Text("Info & Web", color = FiringColors.Cyan)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(FiringColors.Background)
                        .border(1.dp, FiringColors.Outline, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                ) {
                    Text(
                        text = mitText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = FiringColors.TextSecondary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = FiringColors.Cyan)
            }
        },
    )
}

