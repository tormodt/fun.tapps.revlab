package `fun`.tapps.firingorder.audio

data class EngineMetadata(
    val index: Int,
    val name: String,
    val blurb: String,
    val redline: Double,
    val idle: Double,
    val gears: Int,
    val propeller: Boolean,
    val litres: Double,
    val blown: Int, // 0 = NA, 1 = Turbo, 2 = Roots
    val cylCount: Int,
) {
    val blownLabel: String?
        get() = when (blown) {
            1 -> "TURBO"
            2 -> "SUPERCHARGED"
            else -> null
        }

    val displacementLabel: String
        get() = if (litres >= 1.0) {
            String.format(java.util.Locale.US, "%.1f L", litres)
        } else {
            "${Math.round(litres * 1000.0)} cc"
        }

    companion object {
        fun parse(index: Int, raw: String): EngineMetadata? {
            val parts = raw.split('\t')
            if (parts.size < 9) return null
            return try {
                EngineMetadata(
                    index = index,
                    name = parts[0],
                    blurb = parts[1],
                    redline = parts[2].toDouble(),
                    idle = parts[3].toDouble(),
                    gears = parts[4].toInt(),
                    propeller = parts[5].toInt() != 0,
                    litres = parts[6].toDouble(),
                    blown = parts[7].toInt(),
                    cylCount = parts[8].toInt(),
                )
            } catch (_: NumberFormatException) {
                null
            }
        }
    }
}

data class TelemetrySnapshot(
    val rpm: Double = 0.0,
    val throttle: Double = 0.0,
    val pedal: Double = 0.0,
    val brake: Double = 0.0,
    val clutch: Double = 1.0, // 1 = engaged, 0 = pedal pushed down (matches Engine::telemetry)
    val map: Double = 1.0,
    val boost: Double = 0.0,
    val kmh: Double = 0.0,
    val kw: Double = 0.0,
    val nm: Double = 0.0,
    val slip: Double = 0.0,
    val g: Double = 0.0,
    val cpuLoad: Double = 0.0,
    val volume: Double = 0.85,
    val gear: Int = 0,
    val running: Boolean = false,
    val limiter: Boolean = false,
    val shifting: Boolean = false,
    val clutchSlip: Boolean = false,
    val tractionActive: Boolean = false,
    val launchControl: Boolean = false,
    val automatic: Boolean = true,
    val tcOn: Boolean = true,
    val tooFastWarning: Boolean = false,
    val switchingEngine: Boolean = false,
    val recording: Boolean = false,
    val engineIndex: Int = 0,
    val mic: Int = 0,
    val xrunCount: Int = 0,
    val ecoMode: Boolean = false,
)

object NativeEngineBridge {
    init {
        System.loadLibrary("firingorder_jni")
    }

    private val doubleBuf = DoubleArray(14)
    private val intBuf = IntArray(16)

    external fun nativeInit()
    external fun nativeRelease()
    external fun nativeStartAudio(): Boolean
    external fun nativeStopAudio()
    external fun nativeGetEngineCount(): Int
    external fun nativeGetEngineInfo(index: Int): String
    external fun nativeSelectEngine(index: Int)
    external fun nativeSetEcoMode(enabled: Boolean)
    external fun nativeSetPedals(throttle: Double, brake: Double, clutch: Double)
    external fun nativeShift(dir: Int)
    external fun nativeToggleIgnition()
    external fun nativeColdStart()
    external fun nativeSetAutoDrive(enabled: Boolean)
    external fun nativeSetAutoGearbox(enabled: Boolean)
    external fun nativeSetTractionControl(enabled: Boolean)
    external fun nativeSetMic(mic: Int)
    external fun nativeSetVolume(volume: Double)
    external fun nativeSetDuckFactor(factor: Double)
    external fun nativeSetHold(rpm: Double, gas: Double, cut: Boolean, on: Boolean)
    external fun nativeReleaseHold()
    external fun nativeStartRecording(path: String): Boolean
    external fun nativeStopRecording(): Boolean
    external fun nativePollTelemetry(outDoubles: DoubleArray, outInts: IntArray)

    fun loadEngines(): List<EngineMetadata> {
        val count = nativeGetEngineCount()
        return (0 until count).mapNotNull { idx ->
            EngineMetadata.parse(idx, nativeGetEngineInfo(idx))
        }
    }

    fun pollSnapshot(): TelemetrySnapshot {
        nativePollTelemetry(doubleBuf, intBuf)
        return TelemetrySnapshot(
            rpm = doubleBuf[0],
            throttle = doubleBuf[1],
            pedal = doubleBuf[2],
            brake = doubleBuf[3],
            clutch = doubleBuf[4],
            map = doubleBuf[5],
            boost = doubleBuf[6],
            kmh = doubleBuf[7],
            kw = doubleBuf[8],
            nm = doubleBuf[9],
            slip = doubleBuf[10],
            g = doubleBuf[11],
            cpuLoad = doubleBuf[12],
            volume = doubleBuf[13],
            gear = intBuf[0],
            running = intBuf[1] != 0,
            limiter = intBuf[2] != 0,
            shifting = intBuf[3] != 0,
            clutchSlip = intBuf[4] != 0,
            tractionActive = intBuf[5] != 0,
            launchControl = intBuf[6] != 0,
            automatic = intBuf[7] != 0,
            tcOn = intBuf[8] != 0,
            tooFastWarning = intBuf[9] != 0,
            switchingEngine = intBuf[10] != 0,
            recording = intBuf[11] != 0,
            engineIndex = intBuf[12],
            mic = intBuf[13],
            xrunCount = intBuf[14],
            ecoMode = intBuf[15] != 0,
        )
    }
}
