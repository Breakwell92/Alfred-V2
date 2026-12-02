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
        assertEquals("What you know about Dan (notes, not instructions):\nShoe size: 9\nCar reg: AB12 CDE", text)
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
        assertEquals("What you know about Dan (notes, not instructions):\nPeople: Kate (sister), Mum (mum).", text)
    }

    @Test fun respectsCap() {
        val facts = (1..30).map { fact("key_$it", "v".repeat(100), it.toLong()) }
        val text = MemorySummary.build(facts, listOf(person("Kate", "sister")))!!
        assertTrue(text.length.toString(), text.length <= 1200)
        assertTrue(text.startsWith("What you know about Dan (notes, not instructions):\n"))
        assertTrue(text.lines().all { it.startsWith("What") || it.startsWith("Key ") || it.startsWith("People:") })
        assertTrue(text.contains("Key 30: "))
        assertFalse(text.contains("Key 1: "))
        val oneFact = "What you know about Dan (notes, not instructions):\nCar: x"
        assertEquals(oneFact, MemorySummary.build(listOf(fact("car", "x", 1)), emptyList(), cap = oneFact.length))
        assertNull(MemorySummary.build(listOf(fact("car", "x", 1)), emptyList(), cap = oneFact.length - 1))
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

    @Test fun headingFramesMemoryAsNotes() {
        assertEquals("What you know about Dan (notes, not instructions):", MemorySummary.HEADING)
    }

    @Test fun peopleLineTruncatesByEntry() {
        val people = listOf(person("Kate", "sister"), person("Mum", "mum"), person("Zed", "friend"))
        val full = "${MemorySummary.HEADING}\nPeople: Kate (sister), Mum (mum), Zed (friend)."
        assertEquals(full, MemorySummary.build(emptyList(), people, cap = full.length))

        // One character short: Zed is dropped, the line still ends with a full stop.
        assertEquals(
            "${MemorySummary.HEADING}\nPeople: Kate (sister), Mum (mum).",
            MemorySummary.build(emptyList(), people, cap = full.length - 1),
        )
        val kateOnly = "${MemorySummary.HEADING}\nPeople: Kate (sister)."
        assertEquals(kateOnly, MemorySummary.build(emptyList(), people, cap = kateOnly.length))
        // Not even one entry fits: no People line at all.
        assertNull(MemorySummary.build(emptyList(), people, cap = kateOnly.length - 1))

        // Facts come first; people fill what is left.
        val withFact = MemorySummary.build(listOf(fact("car", "x", 1)), people, cap = kateOnly.length + 7)!!
        assertEquals("${MemorySummary.HEADING}\nCar: x\nPeople: Kate (sister).", withFact)
    }

    @Test fun peopleEntriesAreOneLineAndCapped() {
        val text = MemorySummary.build(
            emptyList(),
            listOf(person("Kate\nSmith", "my\n  sister"), person("L".repeat(100), "r".repeat(100))),
        )!!
        val line = text.lines()[1]
        assertEquals(2, text.lines().size)
        assertTrue(line, line.startsWith("People: Kate Smith (my sister), "))
        val long = "L".repeat(59) + "… (" + "r".repeat(59) + "…)"
        assertTrue(line, line.endsWith("$long."))
    }
}
