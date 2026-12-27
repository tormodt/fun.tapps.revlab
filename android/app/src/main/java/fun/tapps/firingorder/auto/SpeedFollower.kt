package `fun`.tapps.firingorder.auto

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

data class SpeedFollowOutput(
    val rpm: Double,
    val gas: Double,
    val gear: Int,
    val cut: Boolean,
)

/** Maps real-world vehicle speed (km/h) and acceleration into believable RPM, gear, and throttle. */
class SpeedFollower {
    private var lastKmh: Double = 0.0
    private var smoothedAccel: Double = 0.0  // m/s^2
    private var gear: Int = 1
    private var shiftCutSec: Double = 0.0
    private var currentRpm: Double = 850.0
    private var currentGas: Double = 0.0
    private var initialized: Boolean = false

    fun reset(idleRpm: Double = 850.0) {
        lastKmh = 0.0
        smoothedAccel = 0.0
        gear = 1
        shiftCutSec = 0.0
        currentRpm = idleRpm
        currentGas = 0.0
        initialized = false
    }

    fun update(
        kmh: Double,
        dtSeconds: Double,
        redline: Double,
        idle: Double,
        gears: Int,
        propeller: Boolean,
    ): SpeedFollowOutput {
        val safeKmh = kmh.coerceIn(0.0, 400.0)
        val dt = dtSeconds.coerceIn(0.005, 0.5)
        if (!initialized) {
            lastKmh = safeKmh
            currentRpm = idle
            initialized = true
        }

        val rawAccel = ((safeKmh - lastKmh) / 3.6) / dt
        lastKmh = safeKmh
        smoothedAccel += (rawAccel.coerceIn(-12.0, 12.0) - smoothedAccel) * min(1.0, dt * 4.5)

        if (propeller || gears <= 1) {
            val targetRpm = (idle + (safeKmh / 180.0) * (redline - idle)).coerceIn(idle, redline * 0.98)
            currentRpm += (targetRpm - currentRpm) * min(1.0, dt * 8.0)
            val gas = if (safeKmh < 1.0) 0.0 else ((smoothedAccel + 0.3) / 3.0 + safeKmh / 240.0).coerceIn(0.0, 1.0)
            currentGas += (gas - currentGas) * min(1.0, dt * 10.0)
            return SpeedFollowOutput(currentRpm, currentGas, 1, false)
        }

        // Virtual top speed in km/h for gear ratios with a realistic 4.2 spread.
        val vmax = 220.0
        val numGears = gears.coerceIn(2, 8)
        gear = gear.coerceIn(1, numGears)

        fun ratioForGear(g: Int): Double {
            return 4.2.pow((numGears - g).toDouble() / (numGears - 1).toDouble())
        }

        fun rpmForGear(g: Int): Double {
            val frac = safeKmh / vmax
            return frac * redline * ratioForGear(g) * 0.95
        }

        if (safeKmh < 2.5) {
            gear = 1
            shiftCutSec = 0.0
            currentRpm += (idle - currentRpm) * min(1.0, dt * 8.0)
            currentGas += (0.0 - currentGas) * min(1.0, dt * 10.0)
            return SpeedFollowOutput(currentRpm, currentGas, 0, false)
        }

        // Upshift point rises with acceleration (light cruise ~42%, hard pull ~78%).
        val pull = ((smoothedAccel - 0.1) / 3.5).coerceIn(0.0, 1.0)
        val upshiftRpm = redline * (0.42 + 0.36 * pull)
        val downshiftRpm = redline * 0.24

        val gearRpm = rpmForGear(gear)
        if (gear < numGears && gearRpm > upshiftRpm && smoothedAccel > -0.3) {
            gear += 1
            shiftCutSec = 0.14
        } else if (gear > 1 && (gearRpm < downshiftRpm || (smoothedAccel > 1.8 && rpmForGear(gear - 1) < redline * 0.82))) {
            gear -= 1
        }

        shiftCutSec = max(0.0, shiftCutSec - dt)
        val targetRpm = max(idle, rpmForGear(gear)).coerceAtMost(redline * 0.99)
        currentRpm += (targetRpm - currentRpm) * min(1.0, dt * 12.0)

        // Throttle closes on lift-off / deceleration for realistic exhaust overrun burble.
        val desiredGas = when {
            shiftCutSec > 0.0 -> 0.1
            smoothedAccel < -0.25 -> 0.0
            else -> (0.14 + 0.26 * (safeKmh / 140.0) + 0.28 * smoothedAccel).coerceIn(0.0, 1.0)
        }
        currentGas += (desiredGas - currentGas) * min(1.0, dt * 10.0)

        return SpeedFollowOutput(
            rpm = currentRpm,
            gas = currentGas,
            gear = gear,
            cut = shiftCutSec > 0.02,
        )
    }
}
