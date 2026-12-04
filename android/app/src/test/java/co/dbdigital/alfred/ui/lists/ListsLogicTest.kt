package co.dbdigital.alfred.ui.lists

import co.dbdigital.alfred.lists.ItemEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class ListsLogicTest {
    private fun item(id: String, done: Boolean) = ItemEntity(
        id = id, listId = "L", text = id, done = done, dueDate = null, notes = null,
        position = 0.0, rev = 0, createdAt = 0, updatedAt = 0, deletedAt = null,
    )

    @Test fun progressCountsDoneOutOfTotal() {
        val items = List(7) { item("i$it", done = it < 3) }
        val progress = progressOf(items)
        assertEquals(Progress(3, 7), progress)
        assertEquals(42, progress.percent)
    }

    @Test fun emptyListHasZeroProgress() {
        val progress = progressOf(emptyList())
        assertEquals(Progress(0, 0), progress)
        assertEquals(0, progress.percent)
    }

    @Test fun orderedItemsKeepsOpenOrderAndPutsDoneLast() {
        val items = listOf(item("a", true), item("b", false), item("c", true), item("d", false))
        assertEquals(listOf("b", "d", "a", "c"), orderedItems(items).map { it.id })
    }
}
