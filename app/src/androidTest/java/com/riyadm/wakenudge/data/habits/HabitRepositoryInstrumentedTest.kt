package com.riyadm.wakenudge.data.habits

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.riyadm.wakenudge.domain.habits.Habit
import com.riyadm.wakenudge.domain.habits.HabitBackup
import com.riyadm.wakenudge.domain.habits.HabitCheckIn
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HabitRepositoryInstrumentedTest {
    private lateinit var db: HabitDatabase
    private lateinit var repository: HabitRepositoryImpl

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, HabitDatabase::class.java).build()
        repository = HabitRepositoryImpl(db, db.habitDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun checkInWindowAndCascadeAreEnforced() = runBlocking {
        val today = LocalDate.of(2026, 11, 24)
        val id = requireNotNull(repository.save(Habit(name = "Read", createdEpochDay = today.minusDays(10).toEpochDay())))

        assertTrue(repository.setDone(id, today.minusDays(6), true, today))
        assertFalse(repository.setDone(id, today.minusDays(7), true, today))
        assertFalse(repository.setDone(id, today.plusDays(1), true, today))
        assertTrue(repository.setDone(id, today.minusDays(6), false, today))
        assertTrue(repository.setDone(id, today, true, today))
        assertEquals(setOf(HabitCheckIn(id, today.toEpochDay())), repository.data().checkIns)

        repository.delete(id)
        assertTrue(repository.data().checkIns.isEmpty())
    }

    @Test
    fun editingAHabitKeepsItsCheckIns() = runBlocking {
        val today = LocalDate.of(2026, 11, 24)
        val created = today.minusDays(10).toEpochDay()
        val id = requireNotNull(repository.save(Habit(name = "Read", createdEpochDay = created)))
        assertTrue(repository.setDone(id, today.minusDays(1), true, today))
        assertTrue(repository.setDone(id, today, true, today))
        val checkIns = setOf(HabitCheckIn(id, today.minusDays(1).toEpochDay()), HabitCheckIn(id, today.toEpochDay()))

        val edited = requireNotNull(repository.habit(id)).copy(name = "Read a chapter", reminderMinutes = 21 * 60, colorIndex = 3)
        assertEquals("an edit keeps the habit's id", id, repository.save(edited))

        val data = repository.data()
        assertEquals(listOf(edited), data.habits)
        assertEquals(checkIns, data.checkIns)
    }

    @Test
    fun reorderingKeepsEveryHabitsCheckIns() = runBlocking {
        val today = LocalDate.of(2026, 11, 24)
        val created = today.minusDays(10).toEpochDay()
        val first = requireNotNull(repository.save(Habit(name = "First", createdEpochDay = created)))
        val second = requireNotNull(repository.save(Habit(name = "Second", createdEpochDay = created)))
        val third = requireNotNull(repository.save(Habit(name = "Third", createdEpochDay = created)))
        for (id in listOf(first, second, third)) assertTrue(repository.setDone(id, today, true, today))
        val checkIns = listOf(first, second, third).mapTo(hashSetOf()) { HabitCheckIn(it, today.toEpochDay()) }

        repository.move(third, upwards = true)
        repository.move(first, upwards = false)

        val data = repository.data()
        assertEquals(listOf(third, first, second), data.habits.map { it.id })
        assertEquals(listOf(0, 1, 2), data.habits.map { it.sortOrder })
        assertEquals(checkIns, data.checkIns)
    }

    @Test
    fun savingAHabitThatWasDeletedMeanwhilePutsItBackUnderItsId() = runBlocking {
        val id = requireNotNull(repository.save(Habit(name = "Read")))
        val open = requireNotNull(repository.habit(id))
        repository.delete(id)

        assertEquals(id, repository.save(open.copy(name = "Read again")))
        assertEquals(listOf("Read again"), repository.data().habits.map { it.name })
    }

    @Test
    fun reorderAndReplaceRoundTripThroughRoom() = runBlocking {
        val first = requireNotNull(repository.save(Habit(name = "First")))
        val second = requireNotNull(repository.save(Habit(name = "Second")))

        repository.move(second, upwards = true)
        assertEquals(listOf(second, first), repository.data().habits.map { it.id })

        val restored = Habit(id = 42, name = "Restored", createdEpochDay = 20_000)
        repository.replace(HabitBackup(
            habits = listOf(restored),
            checkIns = listOf(HabitCheckIn(restored.id, 20_000)),
        ))
        val data = repository.data()
        assertEquals(listOf(restored), data.habits)
        assertEquals(setOf(HabitCheckIn(restored.id, 20_000)), data.checkIns)
    }
}
