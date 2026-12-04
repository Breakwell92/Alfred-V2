package co.dbdigital.alfred.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavRoutesTest {
    @Test fun barShowsOnTopLevelTabs() {
        assertTrue(NavRoutes.showsBar("home"))
        assertTrue(NavRoutes.showsBar("lists"))
    }

    @Test fun barHiddenOnDetailScreens() {
        assertFalse(NavRoutes.showsBar("tools"))
        assertFalse(NavRoutes.showsBar("person/{id}"))
        assertFalse(NavRoutes.showsBar("reminders"))
        assertFalse(NavRoutes.showsBar(null))
    }

    @Test fun tabsAreInBarOrder() {
        assertEquals(listOf("home", "lists", "people", "memory"), NavRoutes.tabs.map { it.route })
    }

    @Test fun remindersOpensOverHome() {
        assertEquals(listOf("home", "reminders"), backStackForOpenTab("reminders"))
    }

    @Test fun tabRouteOpensAlone() {
        assertEquals(listOf("people"), backStackForOpenTab("people"))
    }

    @Test fun nullOrUnknownOpensHome() {
        assertEquals(listOf("home"), backStackForOpenTab(null))
        assertEquals(listOf("home"), backStackForOpenTab("nonsense"))
    }
}
