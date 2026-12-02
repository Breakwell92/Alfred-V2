package co.dbdigital.alfred.memory

import co.dbdigital.alfred.lists.FactEntity
import co.dbdigital.alfred.lists.PersonEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemorySummaryTest {
    private fun fact(key: String, value: String, updatedAt: Long, pinned: Boolean = true, deletedAt: Long? = null) =
        FactEntity("id-$key", key, value, null, "said", pinned, 1, 0, updatedAt, deletedAt, null)

    private fun person(name: String, relationship: String?, deletedAt: Long? = null) =
        PersonEntity("id-$name", name, emptyList(), relationship, null, null, null, null, 1, 0, 0, deletedAt, null)

    @Test fun onlyPinnedFactsNewestFirst() {
        val text = MemorySummary.build(
            listOf(
                fact("car_reg", "AB12 CDE", 1),
                fact("passport", "123", 5, pinned = false),
                fact("shoe_size", "9", 3),
                fact("gone", "x", 9, deletedAt = 10),
            ),
            emptyList(),
        )
        assertEquals("What you know about Dan:\nShoe size: 9\nCar reg: AB12 CDE", text)
    }

    @Test fun peopleLineOnlyWithRelationship() {
        val text = MemorySummary.build(
            emptyList(),
            listOf(
                person("Mum", "mum"),
                person("Kate", "sister"),
                person("Bob", null),
                person("Sam", "  "),
                person("Old", "friend", deletedAt = 3),
            ),
        )
        assertEquals("What you know about Dan:\nPeople: Kate (sister), Mum (mum).", text)
    }

    @Test fun respectsCap() {
        val facts = (1..30).map { fact("key_$it", "v".repeat(100), it.toLong()) }
        val text = MemorySummary.build(facts, listOf(person("Kate", "sister")))!!
        assertTrue(text.length.toString(), text.length <= 1200)
        assertTrue(text.startsWith("What you know about Dan:\n"))
        assertTrue(text.lines().all { it.startsWith("What") || it.startsWith("Key ") || it.startsWith("People:") })
        assertTrue(text.contains("Key 30: "))
        assertFalse(text.contains("Key 1: "))
        assertEquals("What you know about Dan:\nCar: x", MemorySummary.build(listOf(fact("car", "x", 1)), emptyList(), cap = 40))
        assertNull(MemorySummary.build(listOf(fact("car", "x", 1)), emptyList(), cap = 30))
    }

    @Test fun emptyGivesNull() {
        assertNull(MemorySummary.build(emptyList(), emptyList()))
        assertNull(MemorySummary.build(listOf(fact("a", "b", 1, pinned = false)), listOf(person("Bob", null))))
    }

    @Test fun longAndMultilineValuesAreFlattened() {
        val text = MemorySummary.build(
            listOf(fact("notes", "line one\n\n  line   two\tend", 2), fact("long", "x".repeat(500), 1)),
            emptyList(),
        )!!
        val lines = text.lines()
        assertEquals("Notes: line one line two end", lines[1])
        val long = lines[2].removePrefix("Long: ")
        assertEquals(200, long.length)
        assertTrue(long.endsWith("…"))
        assertNotNull(text)
    }
}
