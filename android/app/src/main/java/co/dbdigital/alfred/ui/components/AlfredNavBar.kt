package co.dbdigital.alfred.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.People
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import co.dbdigital.alfred.ui.theme.AlfredTheme

data class NavTab(val route: String, val label: String, val icon: ImageVector)

/** Tabs are laid out as: first two, the raised mic, last two. */
@Composable
fun AlfredNavBar(
    tabs: List<NavTab>,
    selectedRoute: String?,
    onSelect: (String) -> Unit,
    onMic: () -> Unit,
) {
    val colors = AlfredTheme.colors
    val left = tabs.take(2)
    val right = tabs.drop(2).take(2)
    // The mic's ring rises 20dp above the bar. That space is reserved (transparent) at the top of this
    // Box so the whole mic lies inside its parent's bounds and is fully tappable.
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = MicRise)
                .background(colors.navBackground)
                .drawBehind {
                    drawLine(colors.hairline, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1.dp.toPx())
                },
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(84.dp)
                    .padding(start = 6.dp, end = 6.dp, top = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceAround,
            ) {
                left.forEach { NavItem(it, it.route == selectedRoute, onSelect) }
                Spacer(Modifier.size(MicOuter)) // slot for the mic, which is drawn in the overlay below
                right.forEach { NavItem(it, it.route == selectedRoute, onSelect) }
            }
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
        MicButton(onMic, Modifier.align(Alignment.TopCenter))
    }
}

private val MicOuter = 70.dp
private val MicRise = 20.dp

@Composable
private fun NavItem(tab: NavTab, selected: Boolean, onSelect: (String) -> Unit) {
    val colors = AlfredTheme.colors
    val tint = if (selected) colors.accent else colors.navInactive
    Column(
        Modifier
            .width(64.dp)
            .defaultMinSize(minHeight = 44.dp)
            .clickable(role = Role.Tab) { onSelect(tab.route) }
            .semantics { this.selected = selected },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(tab.icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(
            tab.label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                letterSpacing = TextUnit.Unspecified,
            ),
            color = tint,
            maxLines = 1,
        )
    }
}

@Composable
private fun MicButton(onMic: () -> Unit, modifier: Modifier = Modifier) {
    val colors = AlfredTheme.colors
    // 58dp circle plus a 6dp background-colour ring (70dp outer), raised so the circle sits 24dp above the bar's content.
    Box(
        modifier
            .size(MicOuter)
            .shadow(24.dp, CircleShape, ambientColor = colors.accentLine, spotColor = colors.accentLine)
            .background(colors.background, CircleShape)
            .padding(6.dp)
            .background(colors.accent, CircleShape)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onMic)
            .semantics { contentDescription = "Talk to Alfred" },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.Mic, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(24.dp))
    }
}

@Preview(backgroundColor = 0xFF0A0B0A, showBackground = true)
@Composable
private fun AlfredNavBarPreview() {
    AlfredTheme {
        Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.BottomCenter) {
            AlfredNavBar(
                tabs = listOf(
                    NavTab("home", "Home", Icons.Outlined.Home),
                    NavTab("lists", "Lists", Icons.Outlined.CheckCircle),
                    NavTab("people", "People", Icons.Outlined.People),
                    NavTab("memory", "Memory", Icons.Outlined.Psychology),
                ),
                selectedRoute = "home",
                onSelect = {},
                onMic = {},
            )
        }
    }
}
