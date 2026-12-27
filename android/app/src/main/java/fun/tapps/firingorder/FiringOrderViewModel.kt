package `fun`.tapps.firingorder

import android.app.Application
import android.view.KeyEvent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import `fun`.tapps.firingorder.audio.EngineMetadata
import `fun`.tapps.firingorder.audio.NativeEngineBridge
import `fun`.tapps.firingorder.audio.TelemetrySnapshot
import `fun`.tapps.firingorder.auto.SpeedFollower
import `fun`.tapps.firingorder.auto.VehicleSpeedSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class TelemetryUiState(
    val telemetry: TelemetrySnapshot = TelemetrySnapshot(),
    val peakPosG: Double = 0.0,
    val peakNegG: Double = 0.0,
)

data class FiringOrderUiState(
    val engines: List<EngineMetadata> = emptyList(),
    val selectedEngineIndex: Int = 0,
    val autoDrive: Boolean = false,
    val autoGearbox: Boolean = true,
    val tractionControl: Boolean = true,
    val mic: Int = 0, // 0 Outside, 1 Engine bay, 2 Cabin
    val volume: Float = 0.85f,
    val ecoMode: Boolean = false,
    val carSpeedMode: Boolean = false,
    val carSpeedSource: String = "WAIT",
    val latchedThrottle: Float = 0f,
    val touchGas: Float = 0f,
    val touchBrake: Float = 0f,
    val touchClutch: Float = 0f,
    val isBlipping: Boolean = false,
    val isRecording: Boolean = false,
    val lastRecordingFile: File? = null,
    val audioError: String? = null,
    val bannerMessage: String? = null,
) {
    val currentEngine: EngineMetadata?
        get() = engines.getOrNull(selectedEngineIndex)

    val effectiveThrottle: Double
        get() = max(touchGas.toDouble(), max(latchedThrottle.toDouble(), if (isBlipping) 0.85 else 0.0))
}

internal object PedalMixer {
    fun mixThrottle(touchGas: Double, latchedThrottle: Double, blipping: Boolean): Double {
        return max(touchGas.coerceIn(0.0, 1.0), max(latchedThrottle.coerceIn(0.0, 1.0), if (blipping) 0.85 else 0.0))
    }

    fun formatGear(gear: Int, propeller: Boolean): String {
        return when {
            propeller -> "PROP"
            gear <= 0 -> "N"
            else -> gear.toString()
        }
    }

    fun micLabel(mic: Int): String = when (mic) {
        0 -> "Outside"
        1 -> "Engine bay"
        else -> "Cabin"
    }
}

class FiringOrderViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(FiringOrderUiState())
    val uiState: StateFlow<FiringOrderUiState> = _uiState.asStateFlow()

    private val _telemetryState = MutableStateFlow(TelemetryUiState())
    val telemetryState: StateFlow<TelemetryUiState> = _telemetryState.asStateFlow()

    private val _shareRecordingEvent = MutableSharedFlow<File>(extraBufferCapacity = 1)
    val shareRecordingEvent: SharedFlow<File> = _shareRecordingEvent.asSharedFlow()

    private val _requestSpeedPermEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val requestSpeedPermEvent: SharedFlow<Unit> = _requestSpeedPermEvent.asSharedFlow()

    private val speedSource = VehicleSpeedSource(application)
    private val speedFollower = SpeedFollower()

    private var activeRecordingFile: File? = null
    private var blipUntilMs: Long = 0L
    private var bannerUntilMs: Long = 0L
    private var peakPosTimeMs: Long = 0L
    private var peakNegTimeMs: Long = 0L
    private var peakPosG: Double = 0.0
    private var peakNegG: Double = 0.0

    // Hardware key state (for tablets with keyboards)
    private var keyGasHeld = false
    private var keyBrakeHeld = false
    private var keyClutchHeld = false
    private var touchGasVal = 0f
    private var touchBrakeVal = 0f
    private var touchClutchVal = 0f

    init {
        NativeEngineBridge.nativeInit()
        val engines = NativeEngineBridge.loadEngines()
        _uiState.update {
            it.copy(
                engines = engines,
                selectedEngineIndex = 0,
                autoGearbox = true,
                tractionControl = true,
                mic = 0,
                volume = 0.85f,
                ecoMode = false,
            )
        }
        startTelemetryLoop()
    }

    fun startAudio() {
        val ok = NativeEngineBridge.nativeStartAudio()
        if (!ok) {
            _uiState.update { it.copy(audioError = "Could not start AAudio output") }
        } else {
            _uiState.update { it.copy(audioError = null) }
        }
    }

    fun stopAudio() {
        if (_uiState.value.isRecording) {
            stopRecording(promptShare = false)
        }
        if (_uiState.value.carSpeedMode) {
            disableCarSpeedMode()
        }
        NativeEngineBridge.nativeStopAudio()
    }

    fun setDuckFactor(factor: Double) {
        NativeEngineBridge.nativeSetDuckFactor(factor)
    }

    fun onHeadphonesDisconnected() {
        showBanner("Audio device disconnected")
    }

    private fun startTelemetryLoop() {
        viewModelScope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val blipping = now < blipUntilMs
                val gas = max(touchGasVal.toDouble(), if (keyGasHeld) 1.0 else 0.0)
                val brake = max(touchBrakeVal.toDouble(), if (keyBrakeHeld) 0.85 else 0.0)
                val clutch = max(touchClutchVal.toDouble(), if (keyClutchHeld) 1.0 else 0.0)
                val state = _uiState.value
                val effectiveGas = PedalMixer.mixThrottle(gas, state.latchedThrottle.toDouble(), blipping)

                var speedOverrideSnap: TelemetrySnapshot? = null
                if (state.carSpeedMode) {
                    val reading = speedSource.speedFlow.value
                    val engine = state.currentEngine
                    if (engine != null && reading.active) {
                        val out = speedFollower.update(
                            kmh = reading.kmh,
                            dtSeconds = 0.04,
                            redline = engine.redline,
                            idle = engine.idle,
                            gears = engine.gears,
                            propeller = engine.propeller,
                        )
                        NativeEngineBridge.nativeSetHold(out.rpm, out.gas, out.cut, true)
                        speedOverrideSnap = NativeEngineBridge.pollSnapshot().copy(
                            kmh = reading.kmh,
                            gear = out.gear,
                        )
                    }
                    if (state.carSpeedSource != reading.source) {
                        _uiState.update { it.copy(carSpeedSource = reading.source) }
                    }
                } else if (!state.autoDrive) {
                    NativeEngineBridge.nativeSetPedals(effectiveGas, brake, clutch)
                }

                val snap = speedOverrideSnap ?: NativeEngineBridge.pollSnapshot()
                if (snap.tooFastWarning) {
                    showBanner("Too fast for that gear: it would over-rev the engine")
                }

                // Peak G-meter hold with gentle decay after 1.5s
                if (snap.g >= peakPosG) {
                    peakPosG = snap.g
                    peakPosTimeMs = now
                } else if (now - peakPosTimeMs > 1500L) {
                    peakPosG = max(snap.g, peakPosG * 0.94)
                }
                if (snap.g <= peakNegG) {
                    peakNegG = snap.g
                    peakNegTimeMs = now
                } else if (now - peakNegTimeMs > 1500L) {
                    peakNegG = min(snap.g, peakNegG * 0.94)
                }
                if (abs(peakPosG) < 0.01) peakPosG = 0.0
                if (abs(peakNegG) < 0.01) peakNegG = 0.0

                // Emit hot telemetry only on its own StateFlow so pedals/lists do not recompose.
                _telemetryState.value = TelemetryUiState(
                    telemetry = snap,
                    peakPosG = peakPosG,
                    peakNegG = peakNegG,
                )

                // Update uiState only when a non-telemetry UI property actually changed.
                val nextBanner = if (now < bannerUntilMs) state.bannerMessage else null
                val gasF = gas.toFloat()
                val brakeF = brake.toFloat()
                val clutchF = clutch.toFloat()
                if (state.isBlipping != blipping ||
                    state.touchGas != gasF ||
                    state.touchBrake != brakeF ||
                    state.touchClutch != clutchF ||
                    state.isRecording != snap.recording ||
                    state.bannerMessage != nextBanner
                ) {
                    _uiState.update {
                        it.copy(
                            isBlipping = blipping,
                            touchGas = gasF,
                            touchBrake = brakeF,
                            touchClutch = clutchF,
                            isRecording = snap.recording,
                            bannerMessage = nextBanner,
                        )
                    }
                }
                delay(40L) // ~25 Hz smooth instrumentation with minimal main-thread churn
            }
        }
    }

    fun selectEngine(index: Int) {
        val engines = _uiState.value.engines
        if (engines.isEmpty()) return
        val wrapped = ((index % engines.size) + engines.size) % engines.size
        NativeEngineBridge.nativeSelectEngine(wrapped)
        peakPosG = 0.0
        peakNegG = 0.0
        _uiState.update {
            it.copy(
                selectedEngineIndex = wrapped,
                latchedThrottle = 0f,
            )
        }
    }

    fun nextEngine() = selectEngine(_uiState.value.selectedEngineIndex + 1)

    fun prevEngine() = selectEngine(_uiState.value.selectedEngineIndex - 1)

    fun toggleEcoMode() {
        val next = !_uiState.value.ecoMode
        if (_uiState.value.isRecording) {
            stopRecording(promptShare = false)
        }
        _uiState.update { it.copy(ecoMode = next) }
        NativeEngineBridge.nativeSetEcoMode(next)
        showBanner(if (next) "ECO 48 kHz simulation (lower CPU)" else "HQ 96 kHz simulation")
    }

    fun toggleCarSpeedMode() {
        if (_uiState.value.carSpeedMode) {
            disableCarSpeedMode("Car speed mode off")
            return
        }
        val started = speedSource.start()
        if (!started) {
            _requestSpeedPermEvent.tryEmit(Unit)
            return
        }
        enableCarSpeedMode()
    }

    fun onSpeedPermissionResult(granted: Boolean) {
        if (granted) {
            if (speedSource.start()) {
                enableCarSpeedMode()
            } else {
                showBanner("Enable GPS or Car Speed access to use Car Speed mode")
            }
        } else {
            showBanner("Location/Car Speed permission required for Car Speed mode")
        }
    }

    private fun enableCarSpeedMode() {
        _uiState.value.currentEngine?.let { speedFollower.reset(it.idle) }
        _uiState.update {
            it.copy(
                carSpeedMode = true,
                autoDrive = false,
                latchedThrottle = 0f,
                carSpeedSource = speedSource.speedFlow.value.source,
            )
        }
        NativeEngineBridge.nativeSetAutoDrive(false)
        showBanner("Car speed mode active (${speedSource.speedFlow.value.source})")
    }

    private fun disableCarSpeedMode(message: String? = null) {
        speedSource.stop()
        NativeEngineBridge.nativeReleaseHold()
        _uiState.update { it.copy(carSpeedMode = false, carSpeedSource = "WAIT") }
        if (message != null) showBanner(message)
    }

    fun setGasTouch(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        touchGasVal = clamped
        if (clamped > 0f && _uiState.value.carSpeedMode) {
            disableCarSpeedMode("Car speed mode off, you have the pedals")
        }
        if (clamped > 0f && _uiState.value.autoDrive) {
            setAutoDrive(false, "Auto-drive off, you have the pedals")
        }
        if (clamped > 0f && _uiState.value.latchedThrottle > 0f) {
            _uiState.update { it.copy(latchedThrottle = 0f) }
        }
        pushPedalsNow()
    }

    fun setBrakeTouch(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        touchBrakeVal = clamped
        if (clamped > 0f && _uiState.value.carSpeedMode) {
            disableCarSpeedMode("Car speed mode off, you have the pedals")
        }
        if (clamped > 0f && _uiState.value.autoDrive) {
            setAutoDrive(false, "Auto-drive off, you have the pedals")
        }
        if (clamped > 0f && _uiState.value.latchedThrottle > 0f) {
            _uiState.update { it.copy(latchedThrottle = 0f) }
        }
        pushPedalsNow()
    }

    fun setClutchTouch(level: Float) {
        touchClutchVal = level.coerceIn(0f, 1f)
        pushPedalsNow()
    }

    fun setLatchedThrottle(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        if (clamped > 0f && _uiState.value.carSpeedMode) {
            disableCarSpeedMode("Car speed mode off, you have the pedals")
        }
        if (clamped > 0f && _uiState.value.autoDrive) {
            setAutoDrive(false, "Auto-drive off, you have the pedals")
        }
        _uiState.update { it.copy(latchedThrottle = clamped) }
        pushPedalsNow()
    }

    fun blipThrottle() {
        blipUntilMs = System.currentTimeMillis() + 220L
        if (_uiState.value.carSpeedMode) {
            disableCarSpeedMode("Car speed mode off, you have the pedals")
        }
        if (_uiState.value.autoDrive) {
            setAutoDrive(false, "Auto-drive off, you have the pedals")
        }
        pushPedalsNow()
    }

    private fun pushPedalsNow() {
        val state = _uiState.value
        if (state.autoDrive || state.carSpeedMode) return
        val blipping = System.currentTimeMillis() < blipUntilMs
        val gas = max(touchGasVal.toDouble(), if (keyGasHeld) 1.0 else 0.0)
        val brake = max(touchBrakeVal.toDouble(), if (keyBrakeHeld) 0.85 else 0.0)
        val clutch = max(touchClutchVal.toDouble(), if (keyClutchHeld) 1.0 else 0.0)
        val effGas = PedalMixer.mixThrottle(gas, state.latchedThrottle.toDouble(), blipping)
        NativeEngineBridge.nativeSetPedals(effGas, brake, clutch)
    }

    fun shift(dir: Int) {
        NativeEngineBridge.nativeShift(dir)
    }

    fun toggleIgnition() {
        NativeEngineBridge.nativeToggleIgnition()
    }

    fun coldStart() {
        setAutoDrive(false)
        _uiState.update { it.copy(latchedThrottle = 0f) }
        NativeEngineBridge.nativeColdStart()
        showBanner("Cold start: the engine stops first")
    }

    fun toggleAutoDrive() {
        val next = !_uiState.value.autoDrive
        setAutoDrive(next, if (next) "Auto-drive on" else "Auto-drive off")
    }

    private fun setAutoDrive(enabled: Boolean, message: String? = null) {
        if (enabled && _uiState.value.carSpeedMode) {
            disableCarSpeedMode()
        }
        _uiState.update { it.copy(autoDrive = enabled) }
        NativeEngineBridge.nativeSetAutoDrive(enabled)
        if (message != null) showBanner(message)
    }

    fun toggleAutoGearbox() {
        val next = !_uiState.value.autoGearbox
        _uiState.update { it.copy(autoGearbox = next) }
        NativeEngineBridge.nativeSetAutoGearbox(next)
        showBanner(if (next) "Automatic gearbox on" else "Manual gearbox: use + / - paddles")
    }

    fun toggleTractionControl() {
        val next = !_uiState.value.tractionControl
        _uiState.update { it.copy(tractionControl = next) }
        NativeEngineBridge.nativeSetTractionControl(next)
        showBanner(if (next) "Traction control on" else "Traction control off: expect wheelspin")
    }

    fun cycleMic() {
        setMic((_uiState.value.mic + 1) % 3)
    }

    fun setMic(mic: Int) {
        val clamped = mic.coerceIn(0, 2)
        _uiState.update { it.copy(mic = clamped) }
        NativeEngineBridge.nativeSetMic(clamped)
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1.5f)
        _uiState.update { it.copy(volume = clamped) }
        NativeEngineBridge.nativeSetVolume(clamped.toDouble())
    }

    fun toggleRecording() {
        if (_uiState.value.isRecording) {
            stopRecording(promptShare = true)
        } else {
            startRecording()
        }
    }

    private fun startRecording() {
        val dir = File(getApplication<Application>().cacheDir, "recordings")
        dir.mkdirs()
        val engineSlug = (_uiState.value.currentEngine?.name ?: "engine")
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "firing_order_${engineSlug}_$stamp.wav")
        if (NativeEngineBridge.nativeStartRecording(file.absolutePath)) {
            activeRecordingFile = file
            _uiState.update { it.copy(isRecording = true) }
            showBanner("Recording ${file.name}")
        } else {
            showBanner("Could not start WAV recording")
        }
    }

    private fun stopRecording(promptShare: Boolean) {
        val file = activeRecordingFile
        NativeEngineBridge.nativeStopRecording()
        activeRecordingFile = null
        _uiState.update { it.copy(isRecording = false, lastRecordingFile = file) }
        if (file != null && file.exists()) {
            showBanner("Saved ${file.name}")
            if (promptShare) {
                _shareRecordingEvent.tryEmit(file)
            }
        }
    }

    fun shareLastRecording() {
        val file = _uiState.value.lastRecordingFile
        if (file != null && file.exists()) {
            _shareRecordingEvent.tryEmit(file)
        } else {
            showBanner("No recording to share yet")
        }
    }

    private fun showBanner(message: String) {
        bannerUntilMs = System.currentTimeMillis() + 3500L
        _uiState.update { it.copy(bannerMessage = message) }
    }

    // Hardware keyboard support matching the desktop terminal keys
    fun onKeyDown(keyCode: Int, repeatCount: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_DPAD_UP -> {
                keyGasHeld = true
                if (_uiState.value.autoDrive) setAutoDrive(false, "Auto-drive off, you have the pedals")
                if (_uiState.value.latchedThrottle > 0f) _uiState.update { it.copy(latchedThrottle = 0f) }
                pushPedalsNow()
                return true
            }
            KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_DPAD_DOWN -> {
                keyBrakeHeld = true
                if (_uiState.value.autoDrive) setAutoDrive(false, "Auto-drive off, you have the pedals")
                if (_uiState.value.latchedThrottle > 0f) _uiState.update { it.copy(latchedThrottle = 0f) }
                pushPedalsNow()
                return true
            }
            KeyEvent.KEYCODE_V -> {
                keyClutchHeld = true
                pushPedalsNow()
                return true
            }
            KeyEvent.KEYCODE_SPACE -> {
                if (repeatCount == 0) blipThrottle()
                return true
            }
            KeyEvent.KEYCODE_X -> { if (repeatCount == 0) shift(1); return true }
            KeyEvent.KEYCODE_Z -> { if (repeatCount == 0) shift(-1); return true }
            KeyEvent.KEYCODE_G -> { if (repeatCount == 0) toggleAutoGearbox(); return true }
            KeyEvent.KEYCODE_T -> { if (repeatCount == 0) toggleTractionControl(); return true }
            KeyEvent.KEYCODE_E -> { if (repeatCount == 0) toggleIgnition(); return true }
            KeyEvent.KEYCODE_K -> { if (repeatCount == 0) coldStart(); return true }
            KeyEvent.KEYCODE_A -> { if (repeatCount == 0) toggleAutoDrive(); return true }
            KeyEvent.KEYCODE_C -> { if (repeatCount == 0) cycleMic(); return true }
            KeyEvent.KEYCODE_R -> { if (repeatCount == 0) toggleRecording(); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_N -> { if (repeatCount == 0) nextEngine(); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_P -> { if (repeatCount == 0) prevEngine(); return true }
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> {
                setVolume(_uiState.value.volume + 0.1f); return true
            }
            KeyEvent.KEYCODE_MINUS -> {
                setVolume(_uiState.value.volume - 0.1f); return true
            }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                val digit = keyCode - KeyEvent.KEYCODE_0
                setLatchedThrottle(if (digit == 0) 0f else digit / 9f)
                return true
            }
        }
        return false
    }

    fun onKeyUp(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_DPAD_UP -> {
                keyGasHeld = false; pushPedalsNow(); return true
            }
            KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_DPAD_DOWN -> {
                keyBrakeHeld = false; pushPedalsNow(); return true
            }
            KeyEvent.KEYCODE_V -> {
                keyClutchHeld = false; pushPedalsNow(); return true
            }
        }
        return false
    }

    override fun onCleared() {
        super.onCleared()
        speedSource.stop()
        NativeEngineBridge.nativeReleaseHold()
        NativeEngineBridge.nativeRelease()
    }
}
