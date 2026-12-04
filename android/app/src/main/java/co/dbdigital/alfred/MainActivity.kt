package co.dbdigital.alfred

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import co.dbdigital.alfred.ui.NavRoutes
import co.dbdigital.alfred.ui.backStackForOpenTab
import co.dbdigital.alfred.ui.components.AlfredNavBar
import co.dbdigital.alfred.ui.home.HomeScreen
import co.dbdigital.alfred.ui.lists.ListsOverview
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
import kotlinx.coroutines.launch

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
                    val snackbar = remember { SnackbarHostState() }
                    val scope = rememberCoroutineScope()
                    LaunchedEffect(wanted) {
                        if (wanted != null) {
                            // A notification opens Reminders over Home, so back lands on Home.
                            val stack = backStackForOpenTab(wanted)
                            nav.navigate(stack.last()) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                            requestedTab = null
                        }
                    }
                    val openTab: (String) -> Unit = { route ->
                        nav.navigate(route) {
                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                    Scaffold(
                        // Each screen handles its own insets; the bar only adds its own height.
                        contentWindowInsets = WindowInsets(0),
                        snackbarHost = { SnackbarHost(snackbar) },
                        bottomBar = {
                            if (NavRoutes.showsBar(destination?.route)) {
                                AlfredNavBar(
                                    tabs = NavRoutes.tabs,
                                    selectedRoute = destination?.route,
                                    onSelect = openTab,
                                    onMic = {
                                        if (!this@MainActivity.showAssist(null)) {
                                            scope.launch { snackbar.showSnackbar(MIC_SETUP_MESSAGE) }
                                        }
                                    },
                                )
                            }
                        },
                    ) { padding ->
                        NavHost(nav, startDestination = "home", modifier = Modifier.padding(padding)) {
                            composable("home") {
                                HomeScreen(
                                    onOpenTools = { nav.navigate(NavRoutes.TOOLS) },
                                    onOpenLists = { openTab(NavRoutes.LISTS) },
                                    onOpenPeople = { openTab(NavRoutes.PEOPLE) },
                                    onOpenMemory = { openTab(NavRoutes.MEMORY) },
                                    onOpenReminders = { nav.navigate(NavRoutes.REMINDERS) },
                                    onOpenPerson = { id -> nav.navigate("person/${Uri.encode(id)}") },
                                    onMessage = { message -> scope.launch { snackbar.showSnackbar(message) } },
                                )
                            }
                            composable("people") {
                                PeopleScreen(onOpenPerson = { id -> nav.navigate("person/${Uri.encode(id)}") })
                            }
                            composable("lists") {
                                // Temporary: Task 10 replaces this with the canvas Lists screen.
                                Column(
                                    Modifier.fillMaxSize()
                                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                                        .verticalScroll(rememberScrollState())
                                        .padding(16.dp),
                                ) { ListsOverview(onOpenList = { id -> nav.navigate("list/${Uri.encode(id)}") }) }
                            }
                            composable("memory") { MemoryScreen() }
                            composable("reminders") { RemindersScreen(onBack = { nav.popBackStack() }) }
                            composable(
                                "list/{id}",
                                arguments = listOf(navArgument("id") { type = NavType.StringType }),
                            ) { ListDetailScreen(onBack = { nav.popBackStack() }) }
                            composable(
                                "person/{id}",
                                arguments = listOf(navArgument("id") { type = NavType.StringType }),
                            ) { PersonDetailScreen(onBack = { nav.popBackStack() }) }
                            composable("tools") { SettingsScreen(onBack = { nav.popBackStack() }) }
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

    private companion object {
        const val MIC_SETUP_MESSAGE = "Make Alfred your digital assistant in Tools to use the mic."
    }

    private fun tabFrom(intent: Intent?): String? = intent?.getStringExtra(ReminderNotifier.EXTRA_OPEN_TAB)
}
