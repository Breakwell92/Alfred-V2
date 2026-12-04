package co.dbdigital.alfred.ui.memory

import co.dbdigital.alfred.lists.FactEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class MemoryFilterTest {
    private fun fact(id: String, key: String, value: String, source: String, updatedAt: Long = 0) = FactEntity(
        id = id, key = key, value = value, personId = null, source = source, pinned = false, rev = 1,
        createdAt = 0, updatedAt = updatedAt, deletedAt = null, mergedInto = null,
    )

    private val said = fact("A", "car_reg", "AB12 CDE", "said")
    private val extracted = fact("B", "kate_shoe_size", "Size 5", "extracted")
    private val other = fact("C", "coffee", "Oat flat white", "manual")
    private val all = listOf(said, extracted, other)

    @Test fun all_keepsEverything() {
        assertEquals(all, filterFacts(all, FactFilter.ALL, ""))
    }

    @Test fun said_isAnythingNotExtracted() {
        assertEquals(listOf(said, other), filterFacts(all, FactFilter.SAID, ""))
    }

    @Test fun extracted_isOnlyExtracted() {
        assertEquals(listOf(extracted), filterFacts(all, FactFilter.EXTRACTED, ""))
    }

    @Test fun query_matchesKeyAndValueIgnoringCase() {
        assertEquals(listOf(extracted), filterFacts(all, FactFilter.ALL, "SHOE"))
        assertEquals(listOf(other), filterFacts(all, FactFilter.ALL, "flat WHITE"))
        assertEquals(listOf(said), filterFacts(all, FactFilter.ALL, "car reg"))
        assertEquals(listOf(said), filterFacts(all, FactFilter.ALL, "car_reg"))
    }

    @Test fun query_combinesWithFilter() {
        assertEquals(emptyList<FactEntity>(), filterFacts(all, FactFilter.EXTRACTED, "coffee"))
        assertEquals(listOf(other), filterFacts(all, FactFilter.SAID, "coffee"))
    }

    @Test fun subtitle_usesLondonDateAndSource() {
        val zone = ZoneId.of("Europe/London")
        val at = ZonedDateTime.of(2026, 11, 3, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("Extracted · 3 Nov", factSubtitle(extracted.copy(updatedAt = at), zone))
        assertEquals("Said · 3 Nov", factSubtitle(said.copy(updatedAt = at), zone))
    }

    @Test fun subtitle_dateIsInTheGivenZone() {
        val zone = ZoneId.of("Europe/London")
        // 23:30 UTC on 3 Jul is already 4 Jul in London (BST).
        val at = ZonedDateTime.of(2026, 7, 3, 23, 30, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals("Said · 4 Jul", factSubtitle(said.copy(updatedAt = at), zone))
    }
}
