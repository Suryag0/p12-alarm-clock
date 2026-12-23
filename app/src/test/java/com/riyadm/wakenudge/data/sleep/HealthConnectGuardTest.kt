package com.riyadm.wakenudge.data.sleep

import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import com.riyadm.wakenudge.domain.sleep.HealthStageType
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * What the Health Connect texts promise: sleep is only read, by one class, while a screen shows it, and never copied into a
 * file. Also the mapping of Health Connect's own types, which the rest of the tests replace with a fake.
 */
class HealthConnectGuardTest {
    // Unit tests run with the module directory (app/) as the working directory.
    private val sources = File("src/main/java/com/riyadm/wakenudge")
    private val files = sources.walkTopDown().filter { it.extension == "kt" }.associate { it.relativeTo(sources).path to it.readText() }

    private fun using(pattern: String) = files.filterValues { Regex(pattern).containsMatchIn(it) }.keys

    @Test fun `one class reads Health Connect, and the switch only asks and opens its settings`() {
        assertEquals(setOf("data/sleep/HealthConnectSource.kt", "ui/sleeptrack/HealthConnectRow.kt"), using("""androidx\.health\.|android\.health\."""))
        assertEquals(
            listOf("androidx.health.connect.client.HealthConnectClient", "androidx.health.connect.client.PermissionController"),
            Regex("""import (androidx\.health\S+)""").findAll(files.getValue("ui/sleeptrack/HealthConnectRow.kt")).map { it.groupValues[1] }.toList(),
        )
    }

    @Test fun `nothing is written to Health Connect, and only sleep is read`() {
        val text = files.getValue("data/sleep/HealthConnectSource.kt")
        for (call in listOf("insertRecords", "updateRecords", "deleteRecords", "aggregate", "getChanges")) assertFalse(call, text.contains(call))
        assertEquals(setOf("SleepSessionRecord"), Regex("""records\.(\w+Record)\b""").findAll(text).map { it.groupValues[1] }.toSet())
        assertEquals(HealthPermission.getReadPermission(SleepSessionRecord::class), HealthConnectSource.READ_SLEEP)
    }

    @Test fun `only the screens' own path reaches the nights of other apps - no export, no backup, no service, no smart wake`() {
        assertEquals(
            setOf(
                "data/sleep/HealthConnectSource.kt", "data/sleep/HealthSleepSource.kt", "data/sleep/SleepNights.kt",
                "ui/sleep/SleepViewModel.kt", "ui/sleeptrack/HealthConnectRow.kt", "ui/sleeptrack/SleepViewModels.kt",
            ),
            using("""\b(SleepNights|HealthSleepSource|HealthConnectSource)\b"""),
        )
        // The CSV export and the database code know nothing of them.
        assertFalse(files.getValue("domain/sleep/SleepCsv.kt").contains("health"))
        assertFalse(files.getValue("data/sleep/SleepDatabase.kt").contains("health", ignoreCase = true))
        assertFalse(files.getValue("data/sleep/SleepNights.kt").contains("SleepDao"))
    }

    @Test fun `a record becomes a session`() {
        val start = Instant.parse("2026-12-01T22:00:00Z")
        fun at(minutes: Long) = start.plusSeconds(minutes * 60)
        val types = listOf(
            SleepSessionRecord.STAGE_TYPE_UNKNOWN to HealthStageType.UNKNOWN, SleepSessionRecord.STAGE_TYPE_AWAKE to HealthStageType.AWAKE,
            SleepSessionRecord.STAGE_TYPE_SLEEPING to HealthStageType.SLEEPING, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED to HealthStageType.OUT_OF_BED,
            SleepSessionRecord.STAGE_TYPE_LIGHT to HealthStageType.LIGHT, SleepSessionRecord.STAGE_TYPE_DEEP to HealthStageType.DEEP,
            SleepSessionRecord.STAGE_TYPE_REM to HealthStageType.REM, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED to HealthStageType.AWAKE_IN_BED,
        )
        val record = SleepSessionRecord(
            startTime = start, startZoneOffset = ZoneOffset.ofHours(1), endTime = at(80), endZoneOffset = null, metadata = Metadata.manualEntry(),
            stages = types.mapIndexed { i, (theirs, _) -> SleepSessionRecord.Stage(at(i * 10L), at(i * 10L + 10), theirs) },
        )
        val session = HealthConnectSource.toSession(record)
        assertEquals(start.toEpochMilli() to at(80).toEpochMilli(), session.startMs to session.endMs)
        assertEquals(ZoneOffset.ofHours(1) to null, session.startOffset to session.endOffset)
        assertEquals(types.map { it.second }, session.stages.map { it.type })
        assertEquals(at(10).toEpochMilli(), session.stages[1].startMs)
        assertEquals("a stage a later version adds", HealthStageType.UNKNOWN, HealthConnectSource.stageType(99))
    }
}
