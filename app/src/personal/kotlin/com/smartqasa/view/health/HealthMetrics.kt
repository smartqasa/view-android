package com.smartqasa.view.health

import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.BasalBodyTemperatureRecord
import androidx.health.connect.client.records.BasalMetabolicRateRecord
import androidx.health.connect.client.records.BloodGlucoseRecord
import androidx.health.connect.client.records.BloodPressureRecord
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.BodyTemperatureRecord
import androidx.health.connect.client.records.BodyWaterMassRecord
import androidx.health.connect.client.records.BoneMassRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HeightRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.LeanBodyMassRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import java.time.Duration
import kotlin.reflect.KClass

/** A selected reading projects one scalar from a record or today's Health Connect aggregate. */
internal class HealthMetric(
    val label: String,
    val type: KClass<out Record>,
    val total: AggregateMetric<*>?,
    val value: (Any) -> Any?,
) {
    val permission = HealthPermission.getReadPermission(type)
}

private inline fun <reified T : Record> latest(label: String, crossinline read: (T) -> Any?) =
    HealthMetric(label, T::class, null) { (it as? T)?.let { record -> read(record) } }

private inline fun <reified T : Any> daily(
    label: String, type: KClass<out Record>, metric: AggregateMetric<T>, crossinline read: (T) -> Number,
) = HealthMetric(label, type, metric) { (it as? T)?.let { total -> read(total) } }

private fun sleep(label: String, vararg included: Int) = latest<SleepSessionRecord>(label) { session ->
    // Sum before rounding. No unrecorded stages, notes, timeline or data sources are reported.
    session.stages.filter { it.stage in included }.takeIf { it.isNotEmpty() }?.fold(Duration.ZERO) { sum, stage ->
        sum.plus(Duration.between(stage.startTime, stage.endTime))
    }?.toMinutes()
}

internal val healthMetrics = mapOf(
    "health_connect_active_calories_burned" to latest<ActiveCaloriesBurnedRecord>("Active calories burned") {
        it.energy.inKilocalories
    },
    "health_connect_basal_body_temperature" to latest<BasalBodyTemperatureRecord>("Basal body temperature") {
        it.temperature.inCelsius
    },
    "health_connect_basal_metabolic_rate" to latest<BasalMetabolicRateRecord>("Basal metabolic rate") {
        it.basalMetabolicRate.inKilocaloriesPerDay
    },
    "health_connect_blood_glucose" to latest<BloodGlucoseRecord>("Blood glucose") {
        it.level.inMilligramsPerDeciliter
    },
    "health_connect_body_fat" to latest<BodyFatRecord>("Body fat") { it.percentage.value },
    "health_connect_body_water_mass" to latest<BodyWaterMassRecord>("Body water mass") { it.mass.inGrams },
    "health_connect_body_temperature" to latest<BodyTemperatureRecord>("Body temperature") { it.temperature.inCelsius },
    "health_connect_bone_mass" to latest<BoneMassRecord>("Bone mass") { it.mass.inGrams },
    "health_connect_diastolic_blood_pressure" to latest<BloodPressureRecord>("Diastolic blood pressure") {
        it.diastolic.inMillimetersOfMercury
    },
    "health_connect_distance" to daily("Daily distance", DistanceRecord::class, DistanceRecord.DISTANCE_TOTAL) {
        it.inMeters
    },
    "health_connect_elevation_gained" to daily("Daily elevation gained", ElevationGainedRecord::class,
        ElevationGainedRecord.ELEVATION_GAINED_TOTAL) { it.inMeters },
    "health_connect_floors_climbed" to daily("Daily floors climbed", FloorsClimbedRecord::class,
        FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL) { it },
    "health_connect_heart_rate" to latest<HeartRateRecord>("Heart rate") {
        it.samples.maxByOrNull { beat -> beat.time }?.beatsPerMinute
    },
    "health_connect_heart_rate_variability" to latest<HeartRateVariabilityRmssdRecord>("Heart rate variability") {
        it.heartRateVariabilityMillis
    },
    "health_connect_height" to latest<HeightRecord>("Height") { it.height.inMeters },
    "health_connect_hydration" to daily("Daily hydration", HydrationRecord::class, HydrationRecord.VOLUME_TOTAL) {
        it.inMilliliters
    },
    "health_connect_lean_body_mass" to latest<LeanBodyMassRecord>("Lean body mass") { it.mass.inGrams },
    "health_connect_oxygen_saturation" to latest<OxygenSaturationRecord>("Oxygen saturation") { it.percentage.value },
    "health_connect_respiratory_rate" to latest<RespiratoryRateRecord>("Respiratory rate") { it.rate },
    "health_connect_resting_heart_rate" to latest<RestingHeartRateRecord>("Resting heart rate") { it.beatsPerMinute },
    "health_connect_sleep_duration" to sleep("Sleep duration", SleepSessionRecord.STAGE_TYPE_UNKNOWN,
        SleepSessionRecord.STAGE_TYPE_SLEEPING, SleepSessionRecord.STAGE_TYPE_LIGHT,
        SleepSessionRecord.STAGE_TYPE_DEEP, SleepSessionRecord.STAGE_TYPE_REM),
    "health_connect_sleep_start" to latest<SleepSessionRecord>("Sleep start") { it.startTime.toString() },
    "health_connect_sleep_end" to latest<SleepSessionRecord>("Sleep end") { it.endTime.toString() },
    "health_connect_sleep_light_duration" to sleep("Light sleep duration", SleepSessionRecord.STAGE_TYPE_LIGHT),
    "health_connect_sleep_deep_duration" to sleep("Deep sleep duration", SleepSessionRecord.STAGE_TYPE_DEEP),
    "health_connect_sleep_rem_duration" to sleep("REM sleep duration", SleepSessionRecord.STAGE_TYPE_REM),
    "health_connect_sleep_awake_duration" to sleep("Awake duration", SleepSessionRecord.STAGE_TYPE_AWAKE),
    "health_connect_sleep_awake_in_bed_duration" to sleep("Awake in bed duration",
        SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED),
    "health_connect_sleep_out_of_bed_duration" to sleep("Out of bed duration", SleepSessionRecord.STAGE_TYPE_OUT_OF_BED),
    "health_connect_sleep_unspecified_duration" to sleep("Unspecified sleep duration",
        SleepSessionRecord.STAGE_TYPE_SLEEPING),
    "health_connect_sleep_unknown_duration" to sleep("Unknown sleep stage duration", SleepSessionRecord.STAGE_TYPE_UNKNOWN),
    "health_connect_steps" to daily("Daily steps", StepsRecord::class, StepsRecord.COUNT_TOTAL) { it },
    "health_connect_systolic_blood_pressure" to latest<BloodPressureRecord>("Systolic blood pressure") {
        it.systolic.inMillimetersOfMercury
    },
    "health_connect_total_active_calories_burned" to daily("Daily active calories burned",
        ActiveCaloriesBurnedRecord::class, ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL) { it.inKilocalories },
    "health_connect_total_calories_burned" to daily("Daily calories burned",
        TotalCaloriesBurnedRecord::class, TotalCaloriesBurnedRecord.ENERGY_TOTAL) { it.inKilocalories },
    "health_connect_vo2_max" to latest<Vo2MaxRecord>("VO2 max") { it.vo2MillilitersPerMinuteKilogram },
    "health_connect_weight" to latest<WeightRecord>("Weight") { it.weight.inGrams },
)
