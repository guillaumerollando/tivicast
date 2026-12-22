package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import com.rollandostudio.universaltvcast.cast.AMBIANCE_IDEAS
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forest
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.LocationCity
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material.icons.rounded.Texture
import androidx.compose.material.icons.rounded.Water
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.AMBIANCE_COLOR
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.cast.AmbianceIdea
import com.rollandostudio.universaltvcast.cast.Visualizer
import com.rollandostudio.universaltvcast.cast.ambianceColorOf
import com.rollandostudio.universaltvcast.core.R as CoreR

// Les pièces de la fenêtre Ambiance : rubriques en cartes, notes, tuiles d'idées et de favoris, choix des visualiseurs.

/**
 * Une rubrique de la fenêtre Ambiance : carte arrondie, pastille d'icône à la couleur de l'ambiance, titre, contenu.
 * [locked] (sans le pack soutien) : le contenu se voit, grisé, avec « Pack soutien » et un cadenas ; un toucher
 * n'importe où sur la carte présente le pack ([onLocked]) au lieu de changer un réglage.
 */
@Composable
internal fun AmbCard(icon: ImageVector, title: String, locked: Boolean = false, onLocked: () -> Unit = {},
                    content: @Composable ColumnScope.() -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.panel)).background(c.surfaceContainerHigh)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(Color(AMBIANCE_COLOR).copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = Color(AMBIANCE_COLOR), modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (locked) Row(Modifier.clip(Radius.pill).background(c.primary.copy(alpha = Alpha.tint)).padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Lock, null, tint = c.primary, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.pack_title), style = MaterialTheme.typography.labelMedium, color = c.primary)
                }
            }
            Column(Modifier.alpha(if (locked) 0.38f else 1f), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
        // Couvre la carte : les réglages ne se touchent pas, le toucher présente le pack.
        if (locked) Box(Modifier.matchParentSize().clickable(onClick = onLocked))
    }
}

/** Sous-titre dans une rubrique (« Mes radios », « Radios par style »…). */
@Composable
internal fun AmbLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Petite note grise (aide, avertissement doux). */
@Composable
internal fun AmbNote(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/**
 * La couleur de l'ambiance réglée : celle de l'idée d'où elle vient (Électro : magenta…), sinon celle du favori
 * qui lui correspond, sinon la couleur de l'Ambiance.
 */
@Composable
internal fun ambianceColor(theme: Ambiance.Theme, mood: Ambiance.Mood): Color {
    // Lus ici pour que la couleur suive les changements (visualiseurs choisis, favoris).
    Ambiance.vizSet.collectAsState().value; Ambiance.presets.collectAsState().value
    return Color(ambianceColorOf(theme, mood))
}

/** L'icône d'un thème d'images (cartes d'ambiance). */
internal fun themeIcon(t: Ambiance.Theme) = when (t) {
    Ambiance.Theme.MINE -> Icons.Rounded.PhotoLibrary
    Ambiance.Theme.LANDSCAPES -> Icons.Rounded.Landscape
    Ambiance.Theme.MOUNTAINS -> Icons.Rounded.Terrain
    Ambiance.Theme.LAKES -> Icons.Rounded.Water
    Ambiance.Theme.FORESTS -> Icons.Rounded.Forest
    Ambiance.Theme.CITIES -> Icons.Rounded.LocationCity
    Ambiance.Theme.SPACE -> Icons.Rounded.NightsStay
    Ambiance.Theme.TEXTURES -> Icons.Rounded.Texture
    Ambiance.Theme.MUSEUM -> Icons.Rounded.Palette
    Ambiance.Theme.MIX -> Icons.Rounded.Shuffle
    Ambiance.Theme.VISUALIZER -> Icons.Rounded.GraphicEq
}

/**
 * Carte d'ambiance (gardée ou idée), même allure pour les deux : dégradé à la couleur de l'ambiance (ou la sienne),
 * icône, nom, puis la musique en petit. [selected] : un liseré blanc (les réglages actuels sont ceux-là).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AmbTile(icon: ImageVector, title: String, sub: String, color: Color = Color(AMBIANCE_COLOR),
                    selected: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier.width(140.dp),
                    onLongClick: (() -> Unit)? = null,
                    /** Étoile en haut à droite (null : pas d'étoile) : mettre en favori, sur l'accueil. */
                    starred: Boolean? = null, onStar: () -> Unit = {}, onClick: () -> Unit) {
    Column(modifier.height(92.dp).semantics { this.selected = selected }.clip(RoundedCornerShape(Radius.card)).background(favBrush(color))
        .then(if (selected) Modifier.border(3.dp, Color.White, RoundedCornerShape(Radius.card)) else Modifier)
        .combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick).padding(12.dp),
        verticalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
            Spacer(Modifier.weight(1f))
            if (selected) Icon(Icons.Rounded.CheckCircle, null, tint = Color.White, modifier = Modifier.size(20.dp))
            if (starred != null) {
                if (selected) Spacer(Modifier.width(6.dp))
                Icon(if (starred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    stringResource(if (starred) R.string.amb_fav_remove else R.string.amb_fav_add), tint = Color.White,
                    modifier = Modifier.size(22.dp).clip(androidx.compose.foundation.shape.CircleShape).clickable(onClick = onStar))
            }
        }
        Column {
            Text(title, color = Color.White, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = Color.White.copy(alpha = Alpha.onColorSecondary), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun IdeaCard(idea: AmbianceIdea, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    // Toujours la musique en titre, puis ce qu'on voit (« Électro » / « Visualiseur », « Jazz » / « Villes ») :
    // c'est elle qui distingue les idées, et on sait à quoi s'attendre d'une tuile à l'autre.
    val index = AMBIANCE_IDEAS.indexOf(idea)
    val presets by Ambiance.presets.collectAsState()
    val starred = remember(presets) { Ambiance.isIdeaFavorite(index) }
    val name = stringResource(idea.mood.label) + " · " + stringResource(idea.theme.label)
    AmbTile(themeIcon(idea.theme), stringResource(idea.mood.label), stringResource(idea.theme.label), color = Color(idea.color), selected = selected,
        modifier = modifier, starred = starred, onStar = { Ambiance.toggleIdeaFavorite(idea, index, name) }, onClick = onClick)
}

/** Une ambiance gardée : toucher la choisit ; appui long propose de la retirer. */
@Composable
internal fun PresetCard(p: Ambiance.Preset, selected: Boolean, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val sub = if (p.mood == Ambiance.Mood.MY_RADIO) p.radio?.name ?: stringResource(p.mood.label) else stringResource(p.mood.label)
    Box {
        AmbTile(FolderStyle.icons.firstOrNull { it.first == p.icon }?.second ?: themeIcon(p.theme), p.name, sub,
            color = Color(p.color ?: AMBIANCE_COLOR),
            selected = selected, onLongClick = { menu = true }, onClick = onClick)
        DropdownMenu(menu, onDismissRequest = { menu = false }, shape = MenuShape) {
            DropdownMenuItem(text = { Text(stringResource(R.string.amb_radio_forget)) },
                leadingIcon = { Icon(Icons.Rounded.Close, null) }, onClick = { menu = false; Ambiance.deletePreset(p) })
        }
    }
}

/**
 * Les visualiseurs : en cocher un (il reste affiché) ou plusieurs (ils passent à tour de rôle) ; « Tous ».
 * Sous la liste : ce que fait le dernier touché, et la consommation dite franchement.
 */
@Composable
internal fun VizPicker(set: List<Visualizer.Style>, needMusic: Boolean) {
    val c = MaterialTheme.colorScheme
    var last by remember { mutableStateOf(set.first()) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AmbNoteWeighted(stringResource(R.string.amb_viz_hint))
        TextButton(onClick = {
            if (set.size == Visualizer.Style.entries.size) Ambiance.setVizSet(listOf(last)) else Ambiance.setVizSet(Visualizer.Style.entries)
        }) { Text(stringResource(if (set.size == Visualizer.Style.entries.size) R.string.amb_viz_one else R.string.amb_viz_all)) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Visualizer.Style.entries.forEach { v ->
            val on = v in set
            FilterChip(selected = on, onClick = { last = v; Ambiance.toggleViz(v) }, label = { Text(stringResource(v.label)) },
                leadingIcon = if (on) ({ Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }) else null)
        }
    }
    Text(stringResource(last.label) + " · " + stringResource(last.desc), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.row)).background(c.tertiaryContainer.copy(alpha = 0.5f)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.BatteryAlert, null, tint = c.tertiary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.amb_viz_battery), style = MaterialTheme.typography.bodySmall)
    }
    if (needMusic) Text(stringResource(CoreR.string.amb_viz_need_music), style = MaterialTheme.typography.bodySmall, color = c.error)
}

@Composable
internal fun RowScope.AmbNoteWeighted(text: String) =
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
