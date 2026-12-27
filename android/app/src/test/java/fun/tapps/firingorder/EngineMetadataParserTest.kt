package `fun`.tapps.firingorder

import `fun`.tapps.firingorder.audio.EngineMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineMetadataParserTest {

    @Test
    fun parsesValidMetadataLine() {
        val raw = "Muscle V8\t6.2 L cross-plane, X-pipe, street mufflers\t6600\t750\t6\t0\t6.2\t0\t8"
        val parsed = EngineMetadata.parse(0, raw)
        assertNotNull(parsed)
        assertEquals(0, parsed!!.index)
        assertEquals("Muscle V8", parsed.name)
        assertEquals(6600.0, parsed.redline, 0.001)
        assertEquals(750.0, parsed.idle, 0.001)
        assertEquals(6, parsed.gears)
        assertEquals(false, parsed.propeller)
        assertEquals("6.2 L", parsed.displacementLabel)
        assertNull(parsed.blownLabel)
        assertEquals(8, parsed.cylCount)
    }

    @Test
    fun formatsSmallDisplacementAndBlownLabels() {
        val raw = "Two-stroke Dirt Bike\t200 cc single\t11000\t1500\t5\t0\t0.2\t1\t1"
        val parsed = EngineMetadata.parse(14, raw)!!
        assertEquals("200 cc", parsed.displacementLabel)
        assertEquals("TURBO", parsed.blownLabel)
    }

    @Test
    fun parsesPropellerFlag() {
        val raw = "Radial Aircraft\t30 L nine-cylinder\t2700\t600\t1\t1\t30.0\t2\t9"
        val parsed = EngineMetadata.parse(16, raw)!!
        assertTrue(parsed.propeller)
        assertEquals("SUPERCHARGED", parsed.blownLabel)
    }

    @Test
    fun rejectsMalformedMetadataLine() {
        assertNull(EngineMetadata.parse(0, "too\tfew\tfields"))
    }

    @Test
    fun mixesThrottleCorrectly() {
        assertEquals(0.0, PedalMixer.mixThrottle(0.0, 0.0, false), 0.0001)
        assertEquals(0.85, PedalMixer.mixThrottle(0.2, 0.3, true), 0.0001)
        assertEquals(0.95, PedalMixer.mixThrottle(0.95, 0.3, true), 0.0001)
        assertEquals(0.6, PedalMixer.mixThrottle(0.0, 0.6, false), 0.0001)
    }

    @Test
    fun formatsGearLabels() {
        assertEquals("N", PedalMixer.formatGear(0, false))
        assertEquals("3", PedalMixer.formatGear(3, false))
        assertEquals("PROP", PedalMixer.formatGear(0, true))
        assertEquals("PROP", PedalMixer.formatGear(1, true))
    }

    @Test
    fun mapsMicLabels() {
        assertEquals("Outside", PedalMixer.micLabel(0))
        assertEquals("Engine bay", PedalMixer.micLabel(1))
        assertEquals("Cabin", PedalMixer.micLabel(2))
    }

    @Test
    fun speedFollowerIdlesWhenStopped() {
        val follower = `fun`.tapps.firingorder.auto.SpeedFollower()
        follower.reset(idleRpm = 800.0)
        val out = follower.update(0.0, 0.04, redline = 7000.0, idle = 800.0, gears = 6, propeller = false)
        assertEquals(0, out.gear)
        assertEquals(800.0, out.rpm, 10.0)
        assertEquals(0.0, out.gas, 0.01)
    }

    @Test
    fun speedFollowerClosesThrottleOnDeceleration() {
        val follower = `fun`.tapps.firingorder.auto.SpeedFollower()
        follower.reset(idleRpm = 800.0)
        var out = follower.update(80.0, 0.04, redline = 7000.0, idle = 800.0, gears = 6, propeller = false)
        repeat(20) {
            out = follower.update(80.0 - it * 2.5, 0.05, redline = 7000.0, idle = 800.0, gears = 6, propeller = false)
        }
        assertTrue("Expected lift-off throttle near zero, got ${out.gas}", out.gas < 0.15)
        assertTrue("Expected engine RPM above idle while rolling, got ${out.rpm}", out.rpm > 800.0)
    }
}
