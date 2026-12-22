package com.smartqasa.view.sensors

import android.content.Intent
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.EnergyProfile
import androidx.car.app.hardware.info.EvStatus
import androidx.car.app.hardware.info.Mileage
import androidx.car.app.hardware.info.Speed
import androidx.car.app.model.Action
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executor

/** The Auto host owns CarInfo. A session alone never starts phone reporting. */
class HomeCarService : CarAppService() {
    override fun createHostValidator(): HostValidator = HostValidator.Builder(this)
        .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = SharingScreen(carContext)
    }
}

/** Show the status of the device's Home Assistant link without opening a dashboard while driving. */
private class SharingScreen(context: CarContext) : Screen(context), DefaultLifecycleObserver {
    init { lifecycle.addObserver(this) }
    override fun onStart(owner: LifecycleOwner) {
        val info = runCatching { carContext.getCarService(CarHardwareManager::class.java).carInfo }.getOrNull()
        host = this
        source = info
        subscriber?.attach(info, ContextCompat.getMainExecutor(carContext))
        invalidate()
    }

    override fun onStop(owner: LifecycleOwner) {
        if (host !== this) return
        host = null
        source = null
        subscriber?.detach()
    }

    override fun onGetTemplate(): Template {
        val status = when {
            source == null -> "This car does not provide vehicle readings."
            subscriber == null -> "Vehicle sharing is inactive. Use Phone sensors in View when parked."
            else -> "View is connected to Home Assistant. Selected vehicle sensors are active."
        }
        return MessageTemplate.Builder(status).setTitle("SmartQasa View")
            .setHeaderAction(Action.APP_ICON).build()
    }
}

// All transitions below run on the main thread. Late results belong only to their original attachment.
private var host: SharingScreen? = null
private var source: CarInfo? = null
private var subscriber: VehicleReadings? = null

@androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
internal class VehicleReadings(private val selected: Set<String>) {
    private val readings = mutableMapOf<String, Any>()
    val values: Map<String, Any> get() = readings.toMap()
    private val unsubscribe = mutableListOf<() -> Unit>()
    private var epoch = 0

    init {
        subscriber?.detach()
        subscriber = this
        host?.let {
            attach(source, ContextCompat.getMainExecutor(it.carContext))
            it.invalidate()
        }
    }

    fun close() {
        detach()
        if (subscriber === this) {
            subscriber = null
            host?.invalidate()
        }
    }

    fun detach() {
        epoch++
        unsubscribe.forEach { runCatching(it) }
        unsubscribe.clear()
        readings.clear()
    }

    fun attach(info: CarInfo?, executor: Executor) {
        detach()
        if (info == null) return
        val stamp = epoch
        fun record(key: String, value: Any?) {
            if (stamp != epoch || key !in selected) return
            if (value == null) readings.remove(key) else readings[key] = value
        }
        if ("phone_car_name" in selected) runCatching {
            info.fetchModel(executor) { model ->
                record("phone_car_name", listOfNotNull(model.manufacturer.valid(), model.name.valid(),
                    model.year.valid()?.toString()).joinToString(" ").filterNot { it.isISOControl() }
                    .trim().take(240).ifBlank { null })
            }
        }
        if ("phone_car_ev_connector" in selected || "phone_car_fuel_type" in selected) runCatching {
            info.fetchEnergyProfile(executor) { profile ->
                record("phone_car_fuel_type", profile.fuelTypes.valid()?.mapNotNull { fuels[it] }
                    ?.distinct()?.joinToString()?.ifBlank { null })
                record("phone_car_ev_connector", profile.evConnectorTypes.valid()?.mapNotNull { ports[it] }
                    ?.distinct()?.joinToString()?.ifBlank { null })
            }
        }
        if (selected.any { it in setOf("phone_car_battery", "phone_car_fuel", "phone_car_range") }) runCatching {
            val listener = OnCarDataAvailableListener<EnergyLevel> {
                record("phone_car_battery", it.batteryPercent.number(100f))
                record("phone_car_fuel", it.fuelPercent.number(100f))
                record("phone_car_range", it.rangeRemainingMeters.number())
            }
            info.addEnergyLevelListener(executor, listener)
            unsubscribe += { info.removeEnergyLevelListener(listener) }
        }
        if ("phone_car_charging" in selected) runCatching {
            val listener = OnCarDataAvailableListener<EvStatus> {
                record("phone_car_charging", it.evChargePortConnected.valid())
            }
            info.addEvStatusListener(executor, listener)
            unsubscribe += { info.removeEvStatusListener(listener) }
        }
        if ("phone_car_speed" in selected) runCatching {
            val listener = OnCarDataAvailableListener<Speed> {
                record("phone_car_speed", it.displaySpeedMetersPerSecond.number() ?: it.rawSpeedMetersPerSecond.number())
            }
            info.addSpeedListener(executor, listener)
            unsubscribe += { info.removeSpeedListener(listener) }
        }
        if ("phone_car_odometer" in selected) runCatching {
            val listener = OnCarDataAvailableListener<Mileage> { record("phone_car_odometer", it.odometerMeters.number()) }
            info.addMileageListener(executor, listener)
            unsubscribe += { info.removeMileageListener(listener) }
        }
    }

    companion object {
        private fun <T> CarValue<T>.valid() = value?.takeIf { status == CarValue.STATUS_SUCCESS }
        private fun CarValue<Float>.number(max: Float = 1e10f) = valid()?.takeIf { it in 0f..max }
        private val fuels = mapOf(
            EnergyProfile.FUEL_TYPE_UNLEADED to "Unleaded", EnergyProfile.FUEL_TYPE_LEADED to "Leaded",
            EnergyProfile.FUEL_TYPE_DIESEL_1 to "Diesel 1", EnergyProfile.FUEL_TYPE_DIESEL_2 to "Diesel 2",
            EnergyProfile.FUEL_TYPE_BIODIESEL to "Biodiesel", EnergyProfile.FUEL_TYPE_E85 to "E85",
            EnergyProfile.FUEL_TYPE_LPG to "LPG", EnergyProfile.FUEL_TYPE_CNG to "CNG",
            EnergyProfile.FUEL_TYPE_LNG to "LNG", EnergyProfile.FUEL_TYPE_ELECTRIC to "Electric",
            EnergyProfile.FUEL_TYPE_HYDROGEN to "Hydrogen", EnergyProfile.FUEL_TYPE_OTHER to "Other",
        )
        private val ports = mapOf(
            EnergyProfile.EVCONNECTOR_TYPE_J1772 to "J1772", EnergyProfile.EVCONNECTOR_TYPE_MENNEKES to "Mennekes",
            EnergyProfile.EVCONNECTOR_TYPE_CHADEMO to "CHAdeMO", EnergyProfile.EVCONNECTOR_TYPE_COMBO_1 to "CCS1",
            EnergyProfile.EVCONNECTOR_TYPE_COMBO_2 to "CCS2", EnergyProfile.EVCONNECTOR_TYPE_TESLA_ROADSTER to "Tesla Roadster",
            EnergyProfile.EVCONNECTOR_TYPE_TESLA_HPWC to "Tesla HPWC", EnergyProfile.EVCONNECTOR_TYPE_TESLA_SUPERCHARGER to "Tesla Supercharger",
            EnergyProfile.EVCONNECTOR_TYPE_GBT to "GB/T", EnergyProfile.EVCONNECTOR_TYPE_GBT_DC to "GB/T DC",
            EnergyProfile.EVCONNECTOR_TYPE_SCAME to "Scame", EnergyProfile.EVCONNECTOR_TYPE_OTHER to "Other",
        )
    }
}
