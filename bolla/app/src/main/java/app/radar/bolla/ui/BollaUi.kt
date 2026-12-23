package app.radar.bolla.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

private val scheme = darkColorScheme(
    primary = Color(0xFF3DDC84),
    onPrimary = Color(0xFF08130D),
    primaryContainer = Color(0xFF14532F),
    onPrimaryContainer = Color(0xFFD6F8E3),
    secondaryContainer = Color(0xFF1F3A2B),
    onSecondaryContainer = Color(0xFFD6F8E3),
    background = Color(0xFF0E1318),
    surface = Color(0xFF0E1318),
    surfaceContainer = Color(0xFF161D24),
    surfaceContainerHighest = Color(0xFF1D262F),
)

@Composable
fun BollaUi() = MaterialTheme(colorScheme = scheme) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        "Regole" to Icons.Default.Person,
        "Promemoria" to Icons.Default.DateRange,
        "Permessi" to Icons.Default.Settings,
    )
    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(icon, null) },
                        label = { Text(label) },
                    )
                }
            }
        },
    ) { pad ->
        val m = Modifier.padding(pad)
        when (tab) {
            0 -> RulesScreen(m, openPermissions = { tab = 2 })
            1 -> RemindersScreen(m)
            else -> SetupScreen(m)
        }
    }
}
