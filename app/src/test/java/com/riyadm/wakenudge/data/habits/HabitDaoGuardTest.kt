package com.riyadm.wakenudge.data.habits

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A habit row must never be written with `INSERT OR REPLACE`: SQLite deletes the old row first, and the cascade on
 * `habit_check_ins` then deletes every check-in of that habit. Room cannot run on the JVM here, so this reads the DAO;
 * `HabitRepositoryInstrumentedTest` proves the behaviour on a device.
 */
class HabitDaoGuardTest {

    // Unit tests run with the module directory (app/) as the working directory.
    private val sources = File("src/main/java/com/riyadm/wakenudge/data/habits")
    private val dao = File(sources, "HabitDao.kt").readText()

    /** Each `fun` of the DAO with the annotations written above it. */
    private val functions = Regex("""((?:@\w+(?:\([^)]*\))?\s+)+)(?:suspend\s+)?fun\s+(\w+)\(([^)]*)\)""")
        .findAll(dao).map { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }.toList()

    @Test fun `the check-ins still cascade, which is why a habit row must not be replaced`() {
        assertTrue(File(sources, "HabitEntities.kt").readText().contains("onDelete = ForeignKey.CASCADE"))
    }

    @Test fun `no function replaces a habit row`() {
        val writers = functions.filter { (_, _, params) -> params.contains("HabitEntity") }
        assertTrue("the guard found no habit writers: ${functions.map { it.second }}", writers.size >= 3)
        val replacing = writers.filter { (annotations, _, _) -> annotations.contains("REPLACE") }.map { it.second }
        assertEquals("these delete the habit's check-ins through the cascade", emptyList<String>(), replacing)
    }

    @Test fun `no query replaces a habit row either`() {
        val queries = Regex("""@Query\(\s*"([^"]*)"""").findAll(dao).map { it.groupValues[1].uppercase() }.toList()
        assertTrue(queries.isNotEmpty())
        assertEquals(emptyList<String>(), queries.filter { it.contains("REPLACE") && it.contains("HABITS") })
    }
}
