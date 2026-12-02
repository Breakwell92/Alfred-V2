package co.dbdigital.alfred

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import co.dbdigital.alfred.ui.home.HomeScreen
import co.dbdigital.alfred.ui.lists.ListDetailScreen
import co.dbdigital.alfred.ui.settings.SettingsScreen
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AlfredTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val nav = rememberNavController()
                    NavHost(nav, startDestination = "home") {
                        composable("home") {
                            HomeScreen(
                                onOpenSettings = { nav.navigate("settings") },
                                onOpenList = { id -> nav.navigate("list/${Uri.encode(id)}") },
                            )
                        }
                        composable(
                            "list/{id}",
                            arguments = listOf(navArgument("id") { type = NavType.StringType }),
                        ) { ListDetailScreen(onBack = { nav.popBackStack() }) }
                        composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }) }
                    }
                }
            }
        }
    }
}

@Composable
fun AlfredTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}
