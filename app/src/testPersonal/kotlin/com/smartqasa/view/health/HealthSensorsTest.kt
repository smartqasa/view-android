package com.smartqasa.view.health

import android.content.pm.PackageManager
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.*
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class HealthSensorsTest {
    private val now = ZonedDateTime.parse("2026-03-08T13:30:00-04:00[America/New_York]")
    private val end = now.toInstant().minusSeconds(60)
    private val start = end.minusSeconds(600)
    private val metadata = Metadata.manualEntry()

    private inner class Source : HealthSource {
        var grants = healthMetrics.values.map { it.permission }.toSet()
        val requests = mutableListOf<KClass<out Record>>()
        val aggregates = mutableListOf<Set<AggregateMetric<*>>>()
        var records = emptyMap<KClass<out Record>, Record>()
        var totals = emptyMap<AggregateMetric<*>, Any>()
        var permissionChecks = 0
        var duringRead: () -> Unit = {}
        override suspend fun permissions(): Set<String> {
            permissionChecks++
            return grants
        }

        override suspend fun latest(type: KClass<out Record>, period: TimeRangeFilter): Record? {
            val instant = now.toInstant()
            assertEquals(TimeRangeFilter.between(instant.minus(30, ChronoUnit.DAYS), instant), period)
            requests.add(type)
            duringRead()
            return records[type]
        }

        override suspend fun totals(metrics: Set<AggregateMetric<*>>, period: TimeRangeFilter): Map<AggregateMetric<*>, Any> {
            val day = now.toLocalDate()
            assertEquals(TimeRangeFilter.between(day.atStartOfDay(), day.plusDays(1).atStartOfDay()), period)
            aggregates.add(metrics)
            return totals
        }
    }

    @Test @Config(sdk = [31, 37])
    fun manifestCoversOnlyTheExactReadPermissions() {
        val app = RuntimeEnvironment.getApplication()
        @Suppress("DEPRECATION")
        val manifest = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val declared = manifest.requestedPermissions.orEmpty().filter { it.startsWith("android.permission.health.") }
        assertEquals(25, declared.size)
        assertTrue(declared.all { it.startsWith("android.permission.health.READ_") })
        assertEquals(healthMetrics.values.map { it.permission }.toSet(), declared.toSet())
        assertEquals(37, HealthSensors.labels.values.toSet().size)
        assertTrue(HealthSensors.labels.keys.all { it.startsWith("health_connect_") })
    }

    @Test fun allCompanionKeysAndUnitsFromSyntheticRecords() = runBlocking {
        val source = Source()
        val stages = (0..7).map { stage ->
            SleepSessionRecord.Stage(start.plusSeconds(60L * stage), start.plusSeconds(60L * (stage + 1)), stage)
        }
        source.records = listOf(
            ActiveCaloriesBurnedRecord(start, null, end, null, Energy.kilocalories(8.2), metadata),
            BasalBodyTemperatureRecord(end, null, metadata, Temperature.celsius(36.5)),
            BasalMetabolicRateRecord(end, null, Power.kilocaloriesPerDay(1550.0), metadata),
            BloodGlucoseRecord(end, null, metadata, BloodGlucose.milligramsPerDeciliter(99.0)),
            BloodPressureRecord(end, null, metadata, Pressure.millimetersOfMercury(119.0),
                Pressure.millimetersOfMercury(71.0)),
            BodyFatRecord(end, null, Percentage(19.0), metadata),
            BodyTemperatureRecord(end, null, metadata, Temperature.celsius(37.0)),
            BodyWaterMassRecord(end, null, Mass.kilograms(42.0), metadata),
            BoneMassRecord(end, null, Mass.kilograms(3.0), metadata),
            HeartRateRecord(start, null, end, null,
                listOf(HeartRateRecord.Sample(start, 71), HeartRateRecord.Sample(end.minusSeconds(1), 84)), metadata),
            HeartRateVariabilityRmssdRecord(end, null, 44.0, metadata),
            HeightRecord(end, null, Length.meters(1.75), metadata),
            LeanBodyMassRecord(end, null, Mass.kilograms(61.0), metadata),
            OxygenSaturationRecord(end, null, Percentage(99.0), metadata),
            RespiratoryRateRecord(end, null, 16.0, metadata),
            RestingHeartRateRecord(end, null, 61, metadata),
            SleepSessionRecord(start, null, end, null, metadata, "private title", "private note", stages),
            Vo2MaxRecord(end, null, metadata, 41.6),
            WeightRecord(end, null, Mass.kilograms(72.5), metadata)
        ).associateBy { it::class }
        source.totals = mapOf(
            StepsRecord.COUNT_TOTAL to 1245L,
            DistanceRecord.DISTANCE_TOTAL to Length.meters(973.0),
            FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL to 4.5,
            ElevationGainedRecord.ELEVATION_GAINED_TOTAL to Length.meters(6.0),
            HydrationRecord.VOLUME_TOTAL to Volume.milliliters(350.0),
            ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL to Energy.kilocalories(123.0),
            TotalCaloriesBurnedRecord.ENERGY_TOTAL to Energy.kilocalories(1061.0)
        )
        val values = sampleHealth(source, HealthSensors.labels.keys, now) { true }
        val expected = mapOf(
            "active_calories_burned" to 8.2, "basal_body_temperature" to 36.5,
            "basal_metabolic_rate" to 1550.0, "blood_glucose" to 99.0, "body_fat" to 19.0,
            "body_water_mass" to 42000.0, "body_temperature" to 37.0, "bone_mass" to 3000.0,
            "diastolic_blood_pressure" to 71.0, "distance" to 973.0, "elevation_gained" to 6.0,
            "floors_climbed" to 4.5, "heart_rate" to 84L, "heart_rate_variability" to 44.0,
            "height" to 1.75, "hydration" to 350.0, "lean_body_mass" to 61000.0,
            "oxygen_saturation" to 99.0, "respiratory_rate" to 16.0, "resting_heart_rate" to 61L,
            "sleep_duration" to 5L, "sleep_start" to start.toString(), "sleep_end" to end.toString(),
            "sleep_light_duration" to 1L, "sleep_deep_duration" to 1L, "sleep_rem_duration" to 1L,
            "sleep_awake_duration" to 1L, "sleep_awake_in_bed_duration" to 1L, "sleep_out_of_bed_duration" to 1L,
            "sleep_unspecified_duration" to 1L, "sleep_unknown_duration" to 1L, "steps" to 1245L,
            "systolic_blood_pressure" to 119.0, "total_active_calories_burned" to 123.0,
            "total_calories_burned" to 1061.0, "vo2_max" to 41.6, "weight" to 72500.0
        ).mapKeys { "health_connect_" + it.key }
        assertEquals(expected, values)
        assertEquals(source.records.size, source.requests.size)
        assertEquals(source.records.keys, source.requests.toSet())
        assertEquals(source.totals.keys, source.aggregates.single())
    }

    @Test fun sharedRecordPermissionOnlyEmitsTheChosenField() = runBlocking {
        val source = Source()
        source.records = mapOf(SleepSessionRecord::class to SleepSessionRecord(start, null, end, null, metadata,
            "private title", "private note"))
        source.grants = setOf("android.permission.health.READ_SLEEP")
        val keys = setOf("health_connect_sleep_end", "health_connect_sleep_rem_duration", "health_connect_steps",
            "health_connect_weight", "unrecognized")
        assertEquals(mapOf<String, Any>("health_connect_sleep_end" to end.toString()),
            sampleHealth(source, keys, now) { true })
        assertEquals(SleepSessionRecord::class, source.requests.single())
        assertTrue(source.aggregates.isEmpty())
    }

    @Test fun permissionDenialAndAnInactiveViewCannotRead() = runBlocking {
        val source = Source()
        assertTrue(sampleHealth(source, HealthSensors.labels.keys, now) { false }.isEmpty())
        assertTrue(sampleHealth(source, setOf("garbage"), now) { true }.isEmpty())
        assertEquals(0, source.permissionChecks)
        source.grants = emptySet()
        assertTrue(sampleHealth(source, HealthSensors.labels.keys, now) { true }.isEmpty())
        assertTrue(source.requests.isEmpty())
        assertTrue(source.aggregates.isEmpty())
        val app = RuntimeEnvironment.getApplication()
        assertFalse(HealthSensors.available(app))
        assertFalse(HealthSensors.granted(app, "health_connect_steps"))
        assertTrue(HealthSensors.read(app, HealthSensors.labels.keys).isEmpty())
    }

    @Test fun changesDuringReadAndProviderErrorsDropAffectedValues() = runBlocking {
        val source = Source()
        source.records = mapOf(WeightRecord::class to WeightRecord(end, null, Mass.kilograms(72.5), metadata))
        source.totals = mapOf(StepsRecord.COUNT_TOTAL to 0L, FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL to Double.NaN)
        val keys = setOf("health_connect_steps", "health_connect_weight", "health_connect_floors_climbed")
        val steps = mapOf<String, Any>("health_connect_steps" to 0L)
        source.duringRead = { throw SecurityException() }
        assertEquals(steps, sampleHealth(source, keys, now) { true })
        var visible = true
        source.duringRead = { visible = false }
        assertTrue(sampleHealth(source, keys, now) { visible }.isEmpty())
        source.duringRead = { source.grants = setOf("android.permission.health.READ_STEPS") }
        assertEquals(steps, sampleHealth(source, keys, now) { true })
        source.totals = emptyMap()
        assertTrue(sampleHealth(source, keys, now) { true }.isEmpty())
    }

    @Test fun cancellationIsNeverTurnedIntoAReading() {
        val source = Source()
        source.duringRead = { throw CancellationException("stopped") }
        assertFailsWith<CancellationException> {
            runBlocking { sampleHealth(source, setOf("health_connect_weight"), now) { true } }
        }
    }
}
