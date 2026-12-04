package co.dbdigital.alfred.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Psychology
import co.dbdigital.alfred.ui.components.NavTab

/** Route names and what the bottom bar shows for them. */
object NavRoutes {
    const val HOME = "home"
    const val LISTS = "lists"
    const val PEOPLE = "people"
    const val MEMORY = "memory"
    const val REMINDERS = "reminders"
    const val TOOLS = "tools"

    val tabs: List<NavTab> = listOf(
        NavTab(HOME, "Home", Icons.Outlined.Home),
        NavTab(LISTS, "Lists", Icons.Outlined.Checklist),
        NavTab(PEOPLE, "People", Icons.Outlined.People),
        NavTab(MEMORY, "Memory", Icons.Outlined.Psychology),
    )

    /** The bar belongs to the four top-level tabs; detail screens hide it. */
    fun showsBar(route: String?): Boolean = tabs.any { it.route == route }
}

/** Screens to put on the back stack when a notification asks for [tab]; back from Reminders lands on Home. */
fun backStackForOpenTab(tab: String?): List<String> = when {
    tab == NavRoutes.REMINDERS -> listOf(NavRoutes.HOME, NavRoutes.REMINDERS)
    NavRoutes.tabs.any { it.route == tab } -> listOf(tab!!)
    else -> listOf(NavRoutes.HOME)
}
