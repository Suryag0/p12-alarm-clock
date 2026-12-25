package com.riyadm.wakenudge.data.backup

import com.riyadm.wakenudge.R
import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmDefaults
import com.riyadm.wakenudge.domain.model.AlarmEvent
import com.riyadm.wakenudge.domain.model.AlarmGroup
import com.riyadm.wakenudge.domain.model.AlarmOutcome
import com.riyadm.wakenudge.domain.model.AntiOversleepSettings
import com.riyadm.wakenudge.domain.model.Hardness
import com.riyadm.wakenudge.domain.habits.Habit
import com.riyadm.wakenudge.domain.habits.HabitBackup
import com.riyadm.wakenudge.domain.habits.HabitCheckIn
import com.riyadm.wakenudge.domain.model.SoundMode
import com.riyadm.wakenudge.domain.model.SoundSettings
import com.riyadm.wakenudge.domain.model.SoundSource
import com.riyadm.wakenudge.domain.model.VacationMode
import com.riyadm.wakenudge.domain.model.VibrationPattern
import com.riyadm.wakenudge.domain.model.VibrationSettings
import com.riyadm.wakenudge.domain.model.VolumeKeyAction
import com.riyadm.wakenudge.domain.model.VolumeSettings
import com.riyadm.wakenudge.domain.model.WakeCheckSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSanitizerTest {

    private fun sanitize(file: BackupFile) = BackupSanitizer.sanitize(file)

    @Test fun `valid data passes through untouched and without warnings`() {
        val result = sanitize(Sample.file)
        assertEquals(Sample.file, result.file)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
    }

    @Test fun `an app to open and a picture are kept when well formed and dropped when not`() {
        val good = Alarm(id = 1, afterDismissApp = "org.example.news", ringBackground = "a1b2_c3.jpg")
        val bad = listOf(
            Alarm(id = 2, afterDismissApp = "../../etc", ringBackground = "../../shared_prefs/x.xml"),
            Alarm(id = 3, afterDismissApp = "nodots", ringBackground = "photo.gif"),
            Alarm(id = 4, afterDismissApp = "a." + "b".repeat(300), ringBackground = "/abs/path.jpg"),
        )
        val out = sanitize(BackupFile(alarms = listOf(good) + bad)).file.alarms
        assertEquals("org.example.news", out[0].afterDismissApp)
        assertEquals("a1b2_c3.jpg", out[0].ringBackground)
        out.drop(1).forEach {
            assertEquals(null, it.afterDismissApp)
            assertEquals(null, it.ringBackground)
        }
    }

    @Test fun `a light mission restores with its level, and always as one go`() {
        val light = com.riyadm.wakenudge.domain.model.MissionConfig(
            com.riyadm.wakenudge.domain.model.MissionType.LIGHT, com.riyadm.wakenudge.domain.model.Difficulty.HARD, count = 40,
        )
        val restored = sanitize(BackupFile(alarms = listOf(Alarm(id = 1, missions = listOf(light))))).file.alarms.single().missions.single()
        assertEquals(light.copy(count = 1), restored)
    }

    @Test fun `an old backup without an app or a picture restores with neither`() {
        val json = """{"version":1,"alarms":[{"id":1,"hour":7,"minute":0}]}"""
        val file = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(BackupFile.serializer(), json)
        val a = sanitize(file).file.alarms.single()
        assertEquals(null, a.afterDismissApp)
        assertEquals(null, a.ringBackground)
    }

    @Test fun `a repeat pattern restores when complete and as every week when not`() {
        val start = java.time.LocalDate.of(2026, 12, 7).toEpochDay()
        val biweekly = Alarm(id = 1, repeatDaysMask = Alarm.WEEKDAYS_MASK, repeatEveryWeeks = 2, repeatAnchorEpochDay = start)
        val shifts = Alarm(id = 2, repeatDaysMask = Alarm.EVERY_DAY_MASK, cycleOnDays = 4, cycleOffDays = 4, repeatAnchorEpochDay = start)
        val kept = sanitize(BackupFile(alarms = listOf(biweekly, shifts)))
        assertEquals(listOf(biweekly, shifts), kept.file.alarms)
        assertTrue(kept.warnings.toString(), kept.warnings.isEmpty())

        val broken = listOf(
            biweekly.copy(id = 3, repeatEveryWeeks = 9),
            biweekly.copy(id = 4, repeatAnchorEpochDay = null),
            biweekly.copy(id = 5, repeatAnchorEpochDay = Long.MAX_VALUE),
            shifts.copy(id = 6, cycleOffDays = 0),
            shifts.copy(id = 7, cycleOnDays = 40),
        )
        val out = sanitize(BackupFile(alarms = broken)).file.alarms
        out.forEachIndexed { i, a ->
            assertEquals("${broken[i]}", listOf(1, 0, 0), listOf(a.repeatEveryWeeks, a.cycleOnDays, a.cycleOffDays))
            assertEquals(null, a.repeatAnchorEpochDay)
            assertEquals("the weekdays are kept", broken[i].repeatDaysMask, a.repeatDaysMask)
            assertTrue(a.enabled)
        }
        // A cycle uses every day; a mask that says otherwise is not allowed to narrow it.
        assertEquals(Alarm.EVERY_DAY_MASK, sanitize(BackupFile(alarms = listOf(shifts.copy(repeatDaysMask = 3)))).file.alarms.single().repeatDaysMask)
    }

    @Test fun `a monthly pattern restores when valid and as every week when not`() {
        val day15 = Alarm(id = 1, repeatDaysMask = Alarm.EVERY_DAY_MASK, repeatMonthDay = 15)
        val lastSunday = Alarm(id = 2, repeatDaysMask = Alarm.EVERY_DAY_MASK, repeatNthWeekday = 5, repeatNthDay = 7)
        val kept = sanitize(BackupFile(alarms = listOf(day15, lastSunday)))
        assertEquals(listOf(day15, lastSunday), kept.file.alarms)
        assertTrue(kept.warnings.toString(), kept.warnings.isEmpty())

        val broken = listOf(
            day15.copy(id = 3, repeatMonthDay = 32),
            lastSunday.copy(id = 4, repeatNthWeekday = 6),
            lastSunday.copy(id = 5, repeatNthDay = 9),
            day15.copy(id = 6, repeatNthWeekday = 2, repeatNthDay = 2),
        )
        val out = sanitize(BackupFile(alarms = broken)).file.alarms
        out.forEachIndexed { i, a ->
            assertEquals("${broken[i]}", 0, a.repeatMonthDay)
            assertEquals(0, a.repeatNthWeekday)
            assertEquals(0, a.repeatNthDay)
            assertEquals(Alarm.EVERY_DAY_MASK, a.repeatDaysMask)
        }
        // A monthly alarm uses every day; a mask that says otherwise is widened.
        assertEquals(Alarm.EVERY_DAY_MASK, sanitize(BackupFile(alarms = listOf(day15.copy(repeatDaysMask = 31)))).file.alarms.single().repeatDaysMask)
    }

    @Test fun `an old backup without a repeat pattern restores as every week`() {
        val json = """{"version":1,"alarms":[{"id":1,"hour":7,"minute":0,"repeatDaysMask":31}]}"""
        val file = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(BackupFile.serializer(), json)
        val a = sanitize(file).file.alarms.single()
        assertEquals(listOf(1, 0, 0), listOf(a.repeatEveryWeeks, a.cycleOnDays, a.cycleOffDays))
        assertEquals(null, a.repeatAnchorEpochDay)
        assertEquals(31, a.repeatDaysMask)
    }

    @Test fun `sanitising twice changes nothing more`() {
        val messy = BackupFile(
            alarms = listOf(
                Alarm(id = 1, hour = 40, minute = 90, repeatDaysMask = 999, groupId = 12),
                Alarm(id = 1, label = "x".repeat(200)),
            ),
            groups = listOf(AlarmGroup(id = 0, name = "y".repeat(100), accent = -3)),
        )
        val once = sanitize(messy).file
        assertEquals(once, sanitize(once).file)
    }

    @Test fun `extra loud strength from a backup is clamped and old backups keep full strength`() {
        val file = BackupFile(
            alarms = listOf(
                Alarm(id = 1, volume = VolumeSettings(extraLoud = true, extraLoudPercent = 9_999)),
                Alarm(id = 2, volume = VolumeSettings(extraLoud = true, extraLoudPercent = -40)),
                Alarm(id = 3, volume = VolumeSettings(extraLoud = true)),
            ),
        )
        assertEquals(listOf(100, 1, 100), sanitize(file).file.alarms.map { it.volume.extraLoudStrength })
    }

    @Test fun `a custom vibration pattern with no usable timings falls back to pulse`() {
        val file = BackupFile(
            alarms = listOf(
                Alarm(id = 1, vibration = VibrationSettings(pattern = VibrationPattern.CUSTOM, customTimings = emptyList())),
                Alarm(id = 2, vibration = VibrationSettings(pattern = VibrationPattern.CUSTOM, customTimings = listOf(0, 0))),
                Alarm(id = 3, vibration = VibrationSettings(pattern = VibrationPattern.CUSTOM, customTimings = listOf(0, 250, 100, 250))),
            ),
        )
        assertEquals(
            listOf(VibrationPattern.PULSE, VibrationPattern.PULSE, VibrationPattern.CUSTOM),
            sanitize(file).file.alarms.map { it.vibration.pattern },
        )
    }

    @Test fun `custom timings are bounded in length and duration`() {
        val timings = List(200) { 99_999L }
        val cleaned = sanitize(BackupFile(alarms = listOf(Alarm(id = 1, vibration = VibrationSettings(pattern = VibrationPattern.CUSTOM, customTimings = timings))))).file
        val result = cleaned.alarms.single().vibration.customTimings
        assertEquals(64, result.size)
        assertTrue(result.all { it == 10_000L })
    }

    @Test fun `a sound without a file falls back to a bundled tone and an empty playlist to single mode`() {
        val file = BackupFile(
            alarms = listOf(
                Alarm(id = 1, sound = SoundSettings(source = SoundSource.CUSTOM, uri = null)),
                Alarm(id = 2, sound = SoundSettings(mode = SoundMode.RANDOM_CUSTOM, playlist = emptyList())),
                Alarm(id = 3, sound = SoundSettings(source = SoundSource.SYSTEM, uri = "x".repeat(5_000))),
            ),
        )
        val sounds = sanitize(file).file.alarms.map { it.sound }
        assertEquals(SoundSource.BUNDLED, sounds[0].source)
        assertEquals(SoundMode.SINGLE, sounds[1].mode)
        assertEquals(SoundSource.BUNDLED, sounds[2].source)
        assertEquals(null, sounds[2].uri)
    }

    @Test fun `the number of alarms is capped`() {
        val many = List(BackupSanitizer.MAX_ALARMS + 25) { Alarm(id = it + 1L) }
        val result = sanitize(BackupFile(alarms = many))
        assertEquals(BackupSanitizer.MAX_ALARMS, result.file.alarms.size)
        assertTrue(result.warnings.any { it.message == com.riyadm.wakenudge.R.plurals.backup_warn_too_many_alarms })
    }

    @Test fun `a snooze or backup still pending in the file is not brought to this phone`() {
        // Made a few minutes after a snoozed ring on the old phone: on the new one it would re-arm and ring out of nowhere.
        val pending = AlarmEvent(
            id = 1, alarmId = 1, label = "", scheduledAt = 1_000, firedAt = 1_000,
            outcome = AlarmOutcome.RINGING, snoozeUntil = 9_000_000_000_000, pendingBackups = listOf(9_000_000_000_000),
        )
        val kept = sanitize(BackupFile(history = listOf(pending))).file.history!!.single()
        assertEquals(0L, kept.snoozeUntil)
        assertEquals(emptyList<Long>(), kept.pendingBackups)
        assertEquals(AlarmOutcome.MISSED, kept.outcome)
    }

    @Test fun `a vacation with an unreadable end date is switched off instead of pausing alarms for ever`() {
        val broken = Sample.settings.copy(vacation = VacationMode(enabled = true, resumeEpochDay = Long.MAX_VALUE))
        val result = sanitize(Sample.file.copy(settings = broken))
        assertEquals(VacationMode(), result.file.settings.vacation)
        assertTrue(result.warnings.any { it.message == com.riyadm.wakenudge.R.string.backup_warn_vacation })
        // A readable end date, or a vacation with none at all, is kept as it is.
        val fine = Sample.settings.copy(vacation = VacationMode(enabled = true, resumeEpochDay = 20_500))
        assertEquals(fine.vacation, sanitize(Sample.file.copy(settings = fine)).file.settings.vacation)
        val open = Sample.settings.copy(vacation = VacationMode(enabled = true, resumeEpochDay = null))
        assertEquals(open.vacation, sanitize(Sample.file.copy(settings = open)).file.settings.vacation)
    }

    @Test fun `an oversized history keeps the newest entries`() {
        val events = List(BackupSanitizer.MAX_HISTORY + 10) { AlarmEvent(id = it + 1L, alarmId = 1, label = "", scheduledAt = it.toLong(), firedAt = it.toLong()) }
        val kept = sanitize(BackupFile(history = events)).file.history!!
        assertEquals(BackupSanitizer.MAX_HISTORY, kept.size)
        assertEquals(events.last().firedAt, kept.first().firedAt)
        assertTrue(kept.none { it.firedAt < 10 })
    }

    @Test fun `bedtime and general settings are clamped`() {
        val settings = Sample.settings.copy(
            headphoneCapPercent = 3,
            emergencyStopHoldSeconds = 99,
            bedtime = Sample.settings.bedtime.copy(hour = 30, minute = 99, daysMask = 1 shl 12, sleepGoalMinutes = 5),
        )
        val cleaned = sanitize(BackupFile(settings = settings)).file.settings
        assertEquals(10, cleaned.headphoneCapPercent)
        assertEquals(10, cleaned.emergencyStopHoldSeconds)
        assertEquals(23, cleaned.bedtime.hour)
        assertEquals(59, cleaned.bedtime.minute)
        assertEquals(0, cleaned.bedtime.daysMask)
        assertEquals(120, cleaned.bedtime.sleepGoalMinutes)
    }

    @Test fun `update-check state in a file is not taken over and does not warn`() {
        val dictated = Sample.settings.copy(updateChecksEnabled = false, lastUpdateCheckAt = 1_700_000_000_000, skippedUpdateVersion = "99.0.0")
        val result = sanitize(BackupFile(settings = dictated))
        assertEquals(true, result.file.settings.updateChecksEnabled)
        assertEquals(0L, result.file.settings.lastUpdateCheckAt)
        assertEquals("", result.file.settings.skippedUpdateVersion)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertEquals(result.file, sanitize(result.file).file)
    }

    @Test fun `the per-alarm ring settings are clamped to what the engine supports`() {
        val low = AntiOversleepSettings(volumeFloorPercent = -5, muteBudget = -1, muteSeconds = 1, wayOutDelayMinutes = -1, wayOutCount = 0, fallbackCount = 0, resumeWindowMinutes = -9, maxResumes = -2)
        val high = AntiOversleepSettings(volumeFloorPercent = 900, muteBudget = 99, muteSeconds = 999, wayOutDelayMinutes = 99, wayOutCount = 99, fallbackCount = 99, resumeWindowMinutes = 99_999, maxResumes = 500)
        val (a, b) = sanitize(BackupFile(alarms = listOf(Alarm(id = 1, antiOversleep = low), Alarm(id = 2, antiOversleep = high)))).file.alarms.map { it.antiOversleep }
        assertEquals(AntiOversleepSettings(volumeFloorPercent = 0, muteBudget = 0, muteSeconds = 5, wayOutDelayMinutes = 0, wayOutCount = 3, fallbackCount = 1, resumeWindowMinutes = 0, maxResumes = 1), a)
        assertEquals(AntiOversleepSettings(volumeFloorPercent = 100, muteBudget = 5, muteSeconds = 60, wayOutDelayMinutes = 30, wayOutCount = 30, fallbackCount = 20, resumeWindowMinutes = 1_440, maxResumes = 20), b)
    }

    @Test fun `the defaults for new alarms are clamped the same way`() {
        val settings = Sample.settings.copy(defaults = AlarmDefaults(antiOversleep = AntiOversleepSettings(wayOutCount = 0, muteSeconds = 0)))
        val cleaned = sanitize(BackupFile(settings = settings)).file.settings.defaults.antiOversleep
        assertEquals(3, cleaned.wayOutCount)
        assertEquals(5, cleaned.muteSeconds)
    }

    @Test fun `the default level for new alarms survives a restore`() {
        for (level in listOf(Hardness.EASY, Hardness.NORMAL, Hardness.HARD, Hardness.NO_MERCY)) {
            val settings = Sample.settings.copy(defaults = Sample.settings.defaults.copy(level = level))
            val result = sanitize(Sample.file.copy(settings = settings))
            assertEquals(level, result.file.settings.defaults.level)
            assertEquals("everything else in the defaults is as it was", settings.defaults, result.file.settings.defaults)
            assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        }
    }

    @Test fun `a default level that is not a level restores as Normal`() {
        // The defaults are never Custom in the app; only an edited file can say so.
        val settings = Sample.settings.copy(defaults = Sample.settings.defaults.copy(level = Hardness.CUSTOM))
        val result = sanitize(Sample.file.copy(settings = settings))
        assertEquals(Hardness.NORMAL, result.file.settings.defaults.level)
        assertTrue(result.warnings.any { it.message == R.plurals.backup_warn_clamped })
    }

    @Test fun `an id too large for the database is renumbered, for alarms, groups and habits`() {
        // SQLite refuses every later insert into an AUTOINCREMENT table once it has held the largest id, even after that
        // row is deleted: no new alarm, group or habit could ever be saved again.
        val huge = Long.MAX_VALUE
        val created = 20_000L
        val file = BackupFile(
            alarms = listOf(Alarm(id = 3, hour = 1), Alarm(id = huge, hour = 2), Alarm(id = BackupSanitizer.MAX_ID + 1, hour = 3)),
            groups = listOf(AlarmGroup(id = huge, name = "Work"), AlarmGroup(id = 2, name = "Home")),
            habits = HabitBackup(
                habits = listOf(Habit(id = huge, name = "Read", createdEpochDay = created), Habit(id = 5, name = "Walk", createdEpochDay = created)),
                checkIns = listOf(HabitCheckIn(huge, created), HabitCheckIn(5, created + 1)),
            ),
        )
        val result = sanitize(file)
        val out = result.file

        assertEquals(listOf(1, 2, 3), out.alarms.map { it.hour })
        assertEquals(listOf(3L, 4L, 5L), out.alarms.map { it.id })
        assertEquals(listOf("Work", "Home"), out.groups.map { it.name })
        assertEquals(listOf(3L, 2L), out.groups.map { it.id })
        val habits = out.habits!!
        assertEquals(listOf(6L, 5L), habits.habits.map { it.id })
        assertEquals("the check-in follows its habit to the new id", listOf(HabitCheckIn(6, created), HabitCheckIn(5, created + 1)), habits.checkIns)

        val renumbered = result.warnings.first { it.message == R.plurals.backup_warn_renumbered }
        assertEquals(4, renumbered.count)
        assertEquals("sanitising again changes nothing more", out, sanitize(out).file)
    }

    @Test fun `the largest id the app accepts is kept, and a fresh id stays in range beside it`() {
        val top = BackupSanitizer.MAX_ID
        val out = sanitize(BackupFile(alarms = listOf(Alarm(id = top, hour = 1), Alarm(id = 1, hour = 2), Alarm(id = top, hour = 3), Alarm(id = 0, hour = 4)))).file.alarms
        assertEquals(listOf(top, 1L, 2L, 3L), out.map { it.id })
        assertEquals(listOf(1, 2, 3, 4), out.map { it.hour })
    }

    @Test fun `a history row with an id too large for the database gets a new one`() {
        fun event(id: Long, at: Long) = AlarmEvent(id = id, alarmId = 1, label = "", scheduledAt = at, firedAt = at, outcome = AlarmOutcome.DISMISSED)
        val kept = sanitize(BackupFile(history = listOf(event(Long.MAX_VALUE, 1), event(7, 2), event(BackupSanitizer.MAX_ID + 1, 3), event(BackupSanitizer.MAX_ID, 4)))).file.history!!
        // 0 lets the database give the row its own id.
        assertEquals(listOf(0L, 7L, 0L, BackupSanitizer.MAX_ID), kept.map { it.id })
        assertEquals(listOf(1L, 2L, 3L, 4L), kept.map { it.firedAt })
    }

    @Test fun `removing the way out is never brought along by a restore, and the user is told`() {
        val anti = AntiOversleepSettings(wayOutRemoved = true, maxResumes = 10)
        val settings = Sample.settings.copy(defaults = AlarmDefaults(antiOversleep = AntiOversleepSettings(wayOutRemoved = true)))
        val result = sanitize(BackupFile(settings = settings, alarms = listOf(Alarm(id = 1, antiOversleep = anti), Alarm(id = 2, antiOversleep = anti), Alarm(id = 3))))
        assertTrue(result.file.alarms.none { it.antiOversleep.wayOutRemoved })
        assertEquals("nothing else about them changes", 10, result.file.alarms.first().antiOversleep.maxResumes)
        assertFalse(result.file.settings.defaults.antiOversleep.wayOutRemoved)
        val warning = result.warnings.single { it.message == R.plurals.backup_warn_way_out_restored }
        assertEquals("the defaults count as one too", 3, warning.count)
    }

    @Test fun `an alarm that kept its way out restores with no such warning`() {
        val result = sanitize(BackupFile(alarms = listOf(Alarm(id = 1))))
        assertTrue(result.warnings.none { it.message == R.plurals.backup_warn_way_out_restored })
    }

    @Test fun `a strict alarm is never restored without a way out it can finish`() {
        val r = kotlin.random.Random(41)
        repeat(500) {
            val anti = AntiOversleepSettings(emergencyStopEnabled = false, wayOutCount = r.nextInt(-1000, 1000), wayOutDelayMinutes = r.nextInt(-1000, 1000))
            val cleaned = sanitize(BackupFile(alarms = listOf(Alarm(id = 1, antiOversleep = anti)))).file.alarms.single().antiOversleep
            assertTrue("way out of ${cleaned.wayOutCount} sums", cleaned.wayOutCount in 3..30)
            assertTrue("way out after ${cleaned.wayOutDelayMinutes} min", cleaned.wayOutDelayMinutes in 0..30)
        }
    }

    @Test fun `a ring settings value already in range restores unchanged and without a warning`() {
        val anti = AntiOversleepSettings(
            volumeFloorPercent = 50, volumeKeyAction = VolumeKeyAction.NOTHING, returnToAlarm = false, forceReturn = true, muteBudget = 1, muteSeconds = 15,
            wayOutDelayMinutes = 10, wayOutCount = 20, fallbackCount = 8, calmOnlyOnProgress = true, resumeWindowMinutes = 720, maxResumes = 10, rotateMissions = true, lockOverrideMission = true,
            powerGuard = true, fullBrightness = true, forceSpeaker = true, torchWhenIgnored = true,
        )
        val file = BackupFile(alarms = listOf(Alarm(id = 1, antiOversleep = anti, wakeCheck = WakeCheckSettings(requireProof = true))))
        val result = sanitize(file)
        assertEquals(file.alarms, result.file.alarms)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
    }
}
