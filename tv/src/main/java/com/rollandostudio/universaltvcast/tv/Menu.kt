package com.rollandostudio.universaltvcast.tv

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

private data class Entry(val screen: Screen, val icon: ImageVector, val label: Int)
private val ENTRIES = listOf(
    Entry(Screen.Home, Icons.Rounded.Home, R.string.tab_home),
    Entry(Screen.Search, Icons.Rounded.Search, R.string.tab_search),
    Entry(Screen.Channels, Icons.Rounded.LiveTv, R.string.home_channels),
    Entry(Screen.Ambiance, Icons.Rounded.AutoAwesome, R.string.amb_title),
    Entry(Screen.Settings, Icons.Rounded.Settings, R.string.settings_title),
)
const val MENU_W = 56

/**
 * Le menu de gauche : replié en icônes ; il s'ouvre (et le contenu s'assombrit) quand la sélection y entre, en
 * allant à gauche depuis le contenu. Cinq entrées, pas plus (choix de Guillaume).
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun WithMenu(screen: Screen, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    // En entrant dans le menu, la sélection va sur l'entrée de l'écran en cours (pas sur la plus proche).
    val here = remember { androidx.compose.ui.focus.FocusRequester() }
    // Écran ouvert : la sélection passe dans son contenu.
    val content = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(screen) { kotlinx.coroutines.delay(120); runCatching { content.requestFocus() } }
    val w by animateDpAsState(if (open) 230.dp else MENU_W.dp, spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow), label = "menuW")
    val dim by animateFloatAsState(if (open) 1f else 0f, tween(260), label = "dim")
    val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        // La lueur verte du haut à gauche, sur tous les écrans à menu (la même que sur le PC).
        Box(Modifier.fillMaxSize().background(TvColors.glow))
        Box(Modifier.fillMaxSize().padding(start = MENU_W.dp).focusRequester(content).focusGroup()) { content() }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f * dim)).zIndex(1f))
        Column(
            Modifier.zIndex(2f).width(w).fillMaxHeight()
                .background(Brush.horizontalGradient(listOf(TvColors.menu, TvColors.menu.copy(alpha = if (open) 0.97f else 0.92f))))
                .onFocusChanged { open = it.hasFocus }
                .focusProperties { enter = { here } }.focusGroup()
                .padding(horizontal = 8.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.height(54.dp).fillMaxWidth().padding(start = 10.dp), contentAlignment = Alignment.CenterStart) {
                Column(Modifier.alpha(dim)) {
                    Text(androidx.compose.ui.text.buildAnnotatedString {
                        append("Tivi")
                        pushStyle(androidx.compose.ui.text.SpanStyle(color = c.primary)); append("cast"); pop()
                    }, style = MaterialTheme.typography.titleLarge, color = c.onBackground)
                }
            }
            ENTRIES.forEach { e ->
                var f by remember { mutableStateOf(false) }
                val sel = e.screen == screen
                val bg = when { f -> c.primary; sel -> c.primary.copy(alpha = 0.16f); else -> Color.Transparent }
                val fg = when { f -> c.onPrimary; sel -> c.primary; else -> c.onSurfaceVariant }
                Row(
                    Modifier.fillMaxWidth().height(40.dp).then(if (sel) Modifier.focusRequester(here) else Modifier).clip(RoundedCornerShape(12.dp)).background(bg)
                        .onFocusChanged { f = it.isFocused }
                        .tvSelectable(corner = 12.dp, scale = TvDims.scaleWide) { TvNav.menu(e.screen) }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(e.icon, null, tint = fg, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(stringResource(e.label), color = fg, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                        overflow = TextOverflow.Clip, modifier = Modifier.alpha(dim))
                }
            }
        }
    }
}
