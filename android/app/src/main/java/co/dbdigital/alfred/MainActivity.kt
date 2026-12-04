package co.dbdigital.alfred

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import co.dbdigital.alfred.ui.home.HomeScreen
import co.dbdigital.alfred.ui.lists.ListDetailScreen
import co.dbdigital.alfred.ui.memory.MemoryScreen
import co.dbdigital.alfred.reminders.ReminderNotifier
import co.dbdigital.alfred.ui.people.PeopleScreen
import co.dbdigital.alfred.ui.people.PersonDetailScreen
import co.dbdigital.alfred.ui.reminders.RemindersScreen
import co.dbdigital.alfred.ui.settings.SettingsScreen
import co.dbdigital.alfred.ui.theme.AlfredTheme
import co.dbdigital.alfred.ui.theme.DarkAlfredColors
import dagger.hilt.android.AndroidEntryPoint

private data class Tab(val route: String, val label: String)

private val TABS = listOf(Tab("home", "Lists"), Tab("people", "People"), Tab("memory", "Memory"), Tab("reminders", "Reminders"))

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    /** Tab a notification asked for; consumed once the nav host has switched to it. */
    private var requestedTab by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val barColor = DarkAlfredColors.background.toArgb()
        enableEdgeToEdge(SystemBarStyle.dark(barColor), SystemBarStyle.dark(barColor))
        // Only a fresh launch honours the extra; a recreation (rotation, theme) must not bounce back.
        if (savedInstanceState == null) requestedTab = tabFrom(intent)
        intent?.removeExtra(ReminderNotifier.EXTRA_OPEN_TAB)
        setContent {
            AlfredTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val nav = rememberNavController()
                    val entry by nav.currentBackStackEntryAsState()
                    val destination = entry?.destination
                    val wanted = requestedTab
                    LaunchedEffect(wanted) {
                        if (wanted == ReminderNotifier.TAB_REMINDERS) {
                            nav.navigate("reminders") {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                        if (wanted != null) requestedTab = null
                    }
                    val showBar = destination?.hierarchy?.any { d -> TABS.any { it.route == d.route } } == true
                    Scaffold(
                        // Each screen handles its own insets; the bar only adds its own height.
                        contentWindowInsets = WindowInsets(0),
                        bottomBar = {
                            if (showBar) {
                                NavigationBar {
                                    TABS.forEach { tab ->
                                        NavigationBarItem(
                                            selected = destination?.hierarchy?.any { it.route == tab.route } == true,
                                            onClick = {
                                                nav.navigate(tab.route) {
                                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            },
                                            icon = {},
                                            label = { Text(tab.label) },
                                            alwaysShowLabel = true,
                                        )
                                    }
                                }
                            }
                        },
                    ) { padding ->
                        NavHost(nav, startDestination = "home", modifier = Modifier.padding(padding)) {
                            composable("home") {
                                HomeScreen(
                                    onOpenSettings = { nav.navigate("settings") },
                                    onOpenList = { id -> nav.navigate("list/${Uri.encode(id)}") },
                                )
                            }
                            composable("people") {
                                PeopleScreen(onOpenPerson = { id -> nav.navigate("person/${Uri.encode(id)}") })
                            }
                            composable("memory") { MemoryScreen() }
                            composable("reminders") { RemindersScreen() }
                            composable(
                                "list/{id}",
                                arguments = listOf(navArgument("id") { type = NavType.StringType }),
                            ) { ListDetailScreen(onBack = { nav.popBackStack() }) }
                            composable(
                                "person/{id}",
                                arguments = listOf(navArgument("id") { type = NavType.StringType }),
                            ) { PersonDetailScreen(onBack = { nav.popBackStack() }) }
                            composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }) }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedTab = tabFrom(intent)
        intent.removeExtra(ReminderNotifier.EXTRA_OPEN_TAB)
    }

    private fun tabFrom(intent: Intent?): String? = intent?.getStringExtra(ReminderNotifier.EXTRA_OPEN_TAB)
}
