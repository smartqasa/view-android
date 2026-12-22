package com.smartqasa.view.sensors

import android.Manifest.permission.ACTIVITY_RECOGNITION
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.EnergyProfile
import androidx.car.app.hardware.info.EvStatus
import androidx.car.app.hardware.info.Mileage
import androidx.car.app.hardware.info.Model
import androidx.car.app.hardware.info.Speed
import com.google.android.gms.common.internal.safeparcel.SafeParcelableSerializer
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.SleepSegmentEvent
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** In-memory callbacks only. No projection host, Play services subscription or actual trip. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37])
@androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
class TravelSensorsTest {
    private val direct = Executor { it.run() }
    private fun <T : Any> ok(value: T) = CarValue(value, 10L, CarValue.STATUS_SUCCESS)

    @Test @Config(sdk = [31, 37])
    fun motionSpeedMileageAndEnergyGrantsAreIndependent() {
        val context = RuntimeEnvironment.getApplication()
        val app = shadowOf(context)
        val speed = "com.google.android.gms.permission.CAR_SPEED"
        val mileage = "com.google.android.gms.permission.CAR_MILEAGE"
        val energy = "com.google.android.gms.permission.CAR_FUEL"
        val selected = TravelSensors.keys + "phone_unrelated"
        val basic = setOf("phone_android_auto", "phone_car_name")
        app.denyPermissions(ACTIVITY_RECOGNITION, speed, mileage, energy)
        assertEquals(basic, TravelSensors.granted(context, selected))
        app.grantPermissions(speed, ACTIVITY_RECOGNITION)
        assertEquals(basic + TravelSensors.movements.keys + "phone_car_speed", TravelSensors.granted(context, selected))
        app.denyPermissions(speed, ACTIVITY_RECOGNITION)
        app.grantPermissions(mileage, energy)
        assertEquals(TravelSensors.car.keys - "phone_car_speed", TravelSensors.granted(context, selected))
        assertEquals(setOf("phone_car_range"), TravelSensors.granted(context, setOf("phone_car_range")))
    }

    @Test fun movementRequiresAnActiveMatchingSubscription() {
        val receiver = MovementReceiver()
        val context = RuntimeEnvironment.getApplication()
        var events = 0
        MovementReceiver.subscriptions["test.active"] = { events++ }
        try {
            for (action in listOf<String?>(null, "test.stale", "test.active"))
                receiver.onReceive(context, Intent().setAction(action))
            assertEquals(1, events)
        } finally { MovementReceiver.subscriptions.remove("test.active") }
        receiver.onReceive(context, Intent("test.active"))
        assertEquals(1, events)
        assertEquals("walking", TravelWindow.activityName(DetectedActivity.WALKING))
        assertEquals("in_vehicle", TravelWindow.activityName(DetectedActivity.IN_VEHICLE))
        assertEquals("unknown", TravelWindow.activityName(-1))
    }

    @Test fun latestSuccessfulSleepSegmentUsesMinutes() {
        val host = Robolectric.buildActivity(AppCompatActivity::class.java).get()
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(ACTIVITY_RECOGNITION)
        val window = TravelWindow(host)
        val selection = setOf("phone_sleep_segment")
        val event = Intent()
        SafeParcelableSerializer.serializeIterableToIntentExtra(listOf(
            SleepSegmentEvent(1000, 6000, SleepSegmentEvent.STATUS_SUCCESSFUL, 0, 0),
            SleepSegmentEvent(10000, 100000, SleepSegmentEvent.STATUS_SUCCESSFUL, 0, 0),
            SleepSegmentEvent(120000, 240000, SleepSegmentEvent.STATUS_MISSING_DATA, 0, 0),
        ), event, "com.google.android.location.internal.EXTRA_SLEEP_SEGMENT_RESULT")
        try {
            // Inject a batch at the parser boundary without requesting a real Google subscription.
            ReflectionHelpers.setField(window, "active", selection)
            ReflectionHelpers.callInstanceMethod<Unit>(window, "sleepData",
                ReflectionHelpers.ClassParameter.from(Intent::class.java, event))
            assertEquals(mapOf<String, Any>("phone_sleep_segment" to 1.5), window.read(selection))
        } finally { window.close() }
    }

    /** Capture each requested listener. Removed listeners remain available to simulate delayed callbacks. */
    private class Car(private val missing: String? = null) {
        val callbacks = mutableMapOf<String, OnCarDataAvailableListener<Any>>()
        val removed = mutableSetOf<String>()
        @Suppress("UNCHECKED_CAST")
        val info = Proxy.newProxyInstance(CarInfo::class.java.classLoader, arrayOf(CarInfo::class.java)) { _, method, args ->
            val name = method.name
            if (name == missing) throw UnsupportedOperationException()
            if (name.startsWith("remove")) removed += name
            else callbacks[name] = checkNotNull(args).last() as OnCarDataAvailableListener<Any>
            null
        } as CarInfo
        fun emit(method: String, sample: Any) = callbacks.getValue(method).onCarDataAvailable(sample)
    }

    @Test fun selectionMissingProvidersAndLateCarEventsStayIsolated() {
        val reading = VehicleReadings(setOf("phone_car_battery", "phone_car_speed"))
        val first = Car("addSpeedListener")
        val second = Car()
        val energy = EnergyLevel.Builder().setBatteryPercent(ok(0f)).setFuelPercent(ok(35f)).build()
        try {
            reading.attach(null, direct)
            assertTrue(reading.values.isEmpty())
            reading.attach(first.info, direct)
            assertEquals(setOf("addEnergyLevelListener"), first.callbacks.keys)
            first.emit("addEnergyLevelListener", energy)
            assertEquals(mapOf<String, Any>("phone_car_battery" to 0f), reading.values)
            reading.attach(second.info, direct)
            assertEquals(setOf("removeEnergyLevelListener"), first.removed)
            first.emit("addEnergyLevelListener", energy)
            assertTrue(reading.values.isEmpty())
            second.emit("addEnergyLevelListener", energy)
            assertEquals(0f, reading.values["phone_car_battery"])
        } finally { reading.close() }
        second.emit("addEnergyLevelListener", energy)
        assertTrue(reading.values.isEmpty())
        assertEquals(setOf("removeEnergyLevelListener", "removeSpeedListener"), second.removed)
    }

    @Test fun vehicleReadingsUseMetersAndSecondsAndDiscardUnavailableOrInvalidValues() {
        val car = Car()
        val reading = VehicleReadings(TravelSensors.car.keys)
        try {
            reading.attach(car.info, direct)
            car.emit("fetchModel", Model.Builder().setManufacturer(ok("Test")).setName(ok("Car\n")).setYear(ok(2026)).build())
            car.emit("fetchEnergyProfile", EnergyProfile.Builder().setFuelTypes(ok(listOf(
                EnergyProfile.FUEL_TYPE_ELECTRIC, EnergyProfile.FUEL_TYPE_ELECTRIC))).build())
            car.emit("addEvStatusListener", EvStatus.Builder().setEvChargePortConnected(ok(false)).build())
            car.emit("addMileageListener", Mileage.Builder().setOdometerMeters(ok(123456f)).build())
            car.emit("addEnergyLevelListener", EnergyLevel.Builder().setBatteryPercent(ok(100f))
                .setFuelPercent(ok(101f)).setRangeRemainingMeters(ok(15500f)).build())
            car.emit("addSpeedListener", Speed.Builder().setDisplaySpeedMetersPerSecond(
                CarValue(80f, 1L, CarValue.STATUS_UNAVAILABLE)).setRawSpeedMetersPerSecond(ok(12.5f)).build())
            assertEquals(mapOf<String, Any>("phone_car_name" to "Test Car 2026", "phone_car_fuel_type" to "Electric",
                "phone_car_battery" to 100f, "phone_car_charging" to false, "phone_car_odometer" to 123456f,
                "phone_car_range" to 15500f, "phone_car_speed" to 12.5f), reading.values)
            car.emit("addSpeedListener", Speed.Builder().setRawSpeedMetersPerSecond(ok(Float.NaN)).build())
            car.emit("addEnergyLevelListener", EnergyLevel.Builder().setBatteryPercent(ok(-1f))
                .setRangeRemainingMeters(ok(Float.POSITIVE_INFINITY)).build())
            assertTrue(reading.values.keys.none { it in setOf("phone_car_speed", "phone_car_battery", "phone_car_range") })
        } finally { reading.close() }
    }
}
