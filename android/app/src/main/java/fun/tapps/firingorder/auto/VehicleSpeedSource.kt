package `fun`.tapps.firingorder.auto

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.reflect.Proxy
import kotlin.math.abs

data class SpeedReading(
    val kmh: Double = 0.0,
    val source: String = "WAIT",
    val active: Boolean = false,
)

/**
 * Reads live vehicle speed from Android Automotive OS CarPropertyManager (PERF_VEHICLE_SPEED)
 * via reflection, falling back automatically to GPS LocationManager.
 */
class VehicleSpeedSource(private val context: Context) {

    private val _speedFlow = MutableStateFlow(SpeedReading())
    val speedFlow: StateFlow<SpeedReading> = _speedFlow.asStateFlow()

    private var carInstance: Any? = null
    private var carPropertyManager: Any? = null
    private var carCallbackProxy: Any? = null
    private var locationManager: LocationManager? = null
    private var usingVhal = false
    private var started = false

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val kmh = if (location.hasSpeed()) (location.speed * 3.6).toDouble().coerceAtLeast(0.0) else 0.0
            _speedFlow.value = SpeedReading(kmh = kmh, source = "GPS", active = true)
        }

        @Deprecated("Deprecated in Android API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    fun start(): Boolean {
        if (started) return true
        usingVhal = tryStartCarVhal()
        if (usingVhal) {
            started = true
            _speedFlow.value = SpeedReading(kmh = 0.0, source = "CAR VHAL", active = true)
            return true
        }
        val gpsOk = tryStartGps()
        if (gpsOk) {
            started = true
            _speedFlow.value = SpeedReading(kmh = 0.0, source = "GPS", active = true)
            return true
        }
        _speedFlow.value = SpeedReading(kmh = 0.0, source = "NO PERM", active = false)
        return false
    }

    fun stop() {
        if (!started) return
        stopCarVhal()
        stopGps()
        started = false
        usingVhal = false
        _speedFlow.value = SpeedReading(kmh = 0.0, source = "WAIT", active = false)
    }

    private fun tryStartCarVhal(): Boolean {
        return try {
            val carClass = Class.forName("android.car.Car")
            val createCar = carClass.getMethod("createCar", Context::class.java)
            val car = createCar.invoke(null, context) ?: return false
            val propServiceName = carClass.getField("PROPERTY_SERVICE").get(null) as String
            val mgr = carClass.getMethod("getCarManager", String::class.java).invoke(car, propServiceName)
                ?: return false

            val mgrClass = mgr.javaClass
            val callbackClass = Class.forName("android.car.hardware.property.CarPropertyManager\$CarPropertyEventCallback")
            val proxy = Proxy.newProxyInstance(
                callbackClass.classLoader,
                arrayOf(callbackClass),
            ) { _, method, args ->
                if (method.name == "onChangeEvent" && args != null && args.isNotEmpty()) {
                    val event = args[0]
                    val value = event?.javaClass?.getMethod("getValue")?.invoke(event)
                    if (value is Number) {
                        val kmh = abs(value.toDouble()) * 3.6
                        _speedFlow.value = SpeedReading(kmh = kmh, source = "CAR VHAL", active = true)
                    }
                }
                null
            }

            // PERF_VEHICLE_SPEED = 0x11600207, rate = 10 Hz
            val reg = mgrClass.getMethod(
                "registerCallback",
                callbackClass,
                Int::class.javaPrimitiveType,
                Float::class.javaPrimitiveType,
            )
            val ok = reg.invoke(mgr, proxy, PERF_VEHICLE_SPEED, 10.0f) as? Boolean ?: false
            if (!ok) {
                carClass.getMethod("disconnect").invoke(car)
                return false
            }
            carInstance = car
            carPropertyManager = mgr
            carCallbackProxy = proxy
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun stopCarVhal() {
        try {
            val mgr = carPropertyManager
            val proxy = carCallbackProxy
            if (mgr != null && proxy != null) {
                val callbackClass = Class.forName("android.car.hardware.property.CarPropertyManager\$CarPropertyEventCallback")
                mgr.javaClass.getMethod("unregisterCallback", callbackClass).invoke(mgr, proxy)
            }
            carInstance?.javaClass?.getMethod("disconnect")?.invoke(carInstance)
        } catch (_: Throwable) {
            // Ignore cleanup errors on non-AAOS devices
        } finally {
            carInstance = null
            carPropertyManager = null
            carCallbackProxy = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryStartGps(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return false
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 150L, 0.5f, gpsListener, Looper.getMainLooper())
            locationManager = lm
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun stopGps() {
        try {
            locationManager?.removeUpdates(gpsListener)
        } catch (_: Throwable) {
            // Ignore
        } finally {
            locationManager = null
        }
    }

    companion object {
        private const val PERF_VEHICLE_SPEED = 0x11600207
    }
}
