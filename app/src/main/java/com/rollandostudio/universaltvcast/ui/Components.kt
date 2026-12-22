package com.rollandostudio.universaltvcast.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.selection.selectable
import com.rollandostudio.universaltvcast.R

/*
 * Les composants communs du téléphone : un même rôle, un même composant, sur tous les écrans. Ils s'appuient sur les
 * composants Material (ListItem, Card, ModalBottomSheet, boutons) et sur les mesures de Design.kt.
 */

// ---------------------------------------------------------------------------------------------- titres et en-têtes

/** Hauteur de la ligne d'un titre de rubrique (le lien « Tout voir » y tient sans l'agrandir). */
internal val SECTION_TITLE_HEIGHT = 36.dp

/**
 * Titre de rubrique, le même partout (accueil, rangées de films, chaînes, navigateur) : même style, même hauteur de
 * ligne, donc même écart avec son contenu, aligné sur les vignettes. [inset] : marge à gauche (0 dans une grille ou un
 * bloc qui a déjà la sienne). [action] : petit lien à droite (« Tout voir »).
 */
@Composable
internal fun SectionTitle(
    text: String, modifier: Modifier = Modifier, inset: Dp = Screen.edge,
    action: String? = null, onAction: () -> Unit = {},
) {
    Row(modifier.fillMaxWidth().padding(start = inset, end = if (action != null) 4.dp else inset).height(SECTION_TITLE_HEIGHT),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = AppType.section, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() })
        if (action != null) TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)) {
            Text(action, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** En-tête d'un écran plein (Chaînes, Réseau, « Tout voir ») : retour, titre, actions à droite ; fond transparent. */
@Composable
internal fun ScreenHeader(
    title: String, onBack: () -> Unit, modifier: Modifier = Modifier,
    /** Sous le titre, en petit (chemin d'un dossier). */
    below: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth().height(Screen.headerHeight).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.cd_back)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() })
            below?.invoke()
        }
        actions()
    }
}

// ---------------------------------------------------------------------------------------------- fenêtres

/**
 * Le cadre de toute fenêtre glissante : sous la barre d'état (jamais collée en haut), la poignée standard. Pour une
 * fenêtre à la mise en page particulière (fiche d'un film) ; sinon [AppSheet].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppSheetFrame(
    onDismiss: () -> Unit,
    /** Ouverte d'emblée en entier (pas d'arrêt à mi-hauteur). */
    full: Boolean = false,
    dragHandle: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = full)
    if (dragHandle) ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, modifier = Modifier.statusBarsPadding(),
        content = content)
    else ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, modifier = Modifier.statusBarsPadding(),
        dragHandle = null, content = content)
}

/**
 * Fenêtre glissante ordinaire : une liste qui défile (sans fermer la fenêtre par erreur, voir [sheetScroll]), les
 * mêmes marges partout, le titre en tête. [edgeToEdge] : pour des rangées qui ont leur propre marge intérieure
 * (ListItem : 16 dp) ; leur texte tombe alors sur la même marge que le titre.
 */
@Composable
internal fun AppSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    full: Boolean = false,
    edgeToEdge: Boolean = false,
    gap: Dp = Sheet.gap,
    /** Toujours visible en bas de la fenêtre, sous la liste qui défile (l'action principale). */
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    AppSheetFrame(onDismiss, full) {
        val list = rememberLazyListState()
        val side = if (edgeToEdge) Sheet.edge - 16.dp else Sheet.edge
        LazyColumn((if (footer != null) Modifier.weight(1f, fill = false) else Modifier).sheetScroll(list), state = list,
            contentPadding = PaddingValues(start = side, end = side, bottom = if (footer != null) Sheet.gap else Sheet.bottom),
            verticalArrangement = Arrangement.spacedBy(gap)) {
            if (title != null) item(key = "sheet-title") {
                Text(title, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = Sheet.edge - side).semantics { heading() })
            }
            content()
        }
        footer?.invoke(this)
    }
}

// ---------------------------------------------------------------------------------------------- boutons

internal enum class ButtonKind { Primary, Tonal, Outlined }

/**
 * Grand bouton d'action, à hauteur unique : plein ([ButtonKind.Primary]), teinté, ou à contour. [hero] : le grand
 * bouton de lecture de la fiche d'un film, un peu plus haut. [loading] : une petite roue à la place de l'icône.
 */
@Composable
internal fun BigButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    icon: ImageVector? = null,
    kind: ButtonKind = ButtonKind.Primary,
    hero: Boolean = false,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    val m = modifier.heightIn(min = if (hero) Buttons.heroHeight else Buttons.height)
    val inner: @Composable RowScope.() -> Unit = {
        if (loading) { InlineSpinner(); Spacer(Modifier.width(Buttons.iconGap)) }
        else if (icon != null) { Icon(icon, null, Modifier.size(Buttons.icon)); Spacer(Modifier.width(Buttons.iconGap)) }
        Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            style = if (hero) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge)
    }
    when (kind) {
        ButtonKind.Primary -> Button(onClick, m, enabled = enabled, content = inner)
        ButtonKind.Tonal -> FilledTonalButton(onClick, m, enabled = enabled, content = inner)
        ButtonKind.Outlined -> OutlinedButton(onClick, m, enabled = enabled, content = inner)
    }
}

// ---------------------------------------------------------------------------------------------- réglages

/**
 * Rangée de réglage : icône (teinte d'accent), titre, explication, et à droite ce qu'il faut (interrupteur, valeur).
 * [onClick] null : rangée d'information seule.
 */
@Composable
internal fun SettingRow(
    title: String,
    sub: String? = null,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    /** À la place de l'icône (pastille d'un profil). */
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = sub?.let { { Text(it) } },
        leadingContent = leading ?: icon?.let { { Icon(it, null, tint = MaterialTheme.colorScheme.primary) } },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = if (onClick != null) modifier.selectable(false, role = Role.Button, onClick = onClick) else modifier,
    )
}

/** Réglage oui/non : toute la rangée bascule l'interrupteur. */
@Composable
internal fun SwitchSetting(
    title: String, sub: String?, checked: Boolean, icon: ImageVector? = null,
    modifier: Modifier = Modifier, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = sub?.let { { Text(it) } },
        leadingContent = icon?.let { { Icon(it, null, tint = MaterialTheme.colorScheme.primary) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier.selectable(checked, enabled = enabled, role = Role.Switch) { onChange(!checked) },
    )
}

// ---------------------------------------------------------------------------------------------- cartes et messages

/** Ton d'une carte ou d'un écran vide : neutre, information, conseil (à faire), problème. */
internal enum class Tone { Neutral, Info, Advice, Problem }

private data class ToneColors(val container: Color, val content: Color, val accent: Color, val body: Color = content)

@Composable
private fun colorsOf(t: Tone): ToneColors {
    val c = MaterialTheme.colorScheme
    return when (t) {
        Tone.Neutral -> ToneColors(c.surfaceContainer, c.onSurface, c.primary, c.onSurfaceVariant)
        Tone.Info -> ToneColors(c.secondaryContainer, c.onSecondaryContainer, c.onSecondaryContainer)
        Tone.Advice -> ToneColors(c.tertiaryContainer, c.onTertiaryContainer, c.onTertiaryContainer)
        Tone.Problem -> ToneColors(c.errorContainer, c.onErrorContainer, c.onErrorContainer)
    }
}

/**
 * Carte d'information ou de conseil (astuce, autorisation à donner, message du lecteur) : l'icône à gauche, à côté le
 * titre, le texte et les boutons. [onDismiss] : une croix en haut à droite.
 */
@Composable
internal fun InfoCard(
    title: String?,
    body: String? = null,
    icon: ImageVector? = null,
    tone: Tone = Tone.Neutral,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val t = colorsOf(tone)
    Card(colors = CardDefaults.cardColors(containerColor = t.container, contentColor = t.content),
        shape = RoundedCornerShape(Radius.panel), modifier = modifier.fillMaxWidth()) {
        Box {
            Row(Modifier.padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = if (onDismiss != null) 44.dp else 16.dp)) {
                if (icon != null) { Icon(icon, null, tint = t.accent, modifier = Modifier.size(IconSize.row)); Spacer(Modifier.width(12.dp)) }
                Column(Modifier.weight(1f)) {
                    if (title != null) Text(title, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 2.dp))
                    if (body != null) {
                        if (title != null) Spacer(Modifier.height(4.dp))
                        Text(body, style = MaterialTheme.typography.bodyMedium, color = t.body)
                    }
                    if (actions != null) {
                        Spacer(Modifier.height(Gaps.stack))
                        Column(Modifier.fillMaxWidth(), content = actions)
                    }
                }
            }
            if (onDismiss != null) IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd)) {
                Icon(Icons.Rounded.Close, stringResource(R.string.cd_dismiss))
            }
        }
    }
}

/**
 * Écran ou bloc vide (rien en lecture, page en erreur, aucune télé trouvée) : une grande icône teintée, un titre, une
 * explication, puis les boutons. [tone] : [Tone.Problem] teinte l'icône en rouge. [compact] : dans une fenêtre du bas
 * (icône seule, textes plus petits), pour que les boutons restent visibles sans faire défiler.
 */
@Composable
internal fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String? = null,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.Neutral,
    compact: Boolean = false,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val c = MaterialTheme.colorScheme
    val accent = if (tone == Tone.Problem) c.error else c.primary
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (compact) Icon(icon, null, Modifier.size(40.dp), tint = accent)
        else Box(Modifier.size(96.dp).clip(RoundedCornerShape(Radius.hero)).background(accent.copy(alpha = Alpha.tint)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(48.dp), tint = accent)
        }
        Spacer(Modifier.height(if (compact) 12.dp else 20.dp))
        Text(title, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (body != null) {
            Spacer(Modifier.height(Gaps.stack))
            Text(body, style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                color = c.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (actions != null) {
            Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Gaps.stack), content = actions)
        }
    }
}

/** Petite phrase à la place d'un contenu absent (« Aucune chaîne trouvée »), à la marge de l'écran. */
@Composable
internal fun EmptyText(text: String, modifier: Modifier = Modifier, error: Boolean = false, inset: Dp = Screen.edge) {
    Text(text, style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = inset, vertical = 12.dp))
}

/** Un échec de chargement, et de quoi réessayer. */
@Composable
internal fun RetryText(text: String, onRetry: () -> Unit, modifier: Modifier = Modifier, inset: Dp = Screen.edge) {
    Row(modifier.padding(start = inset, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) { Text(stringResource(R.string.web_retry)) }
    }
}

/** Petite roue de chargement, la même partout (dans un bouton, une rangée, à côté d'un texte). */
@Composable
internal fun InlineSpinner(modifier: Modifier = Modifier, color: Color = Color.Unspecified) {
    if (color == Color.Unspecified) CircularProgressIndicator(modifier.size(IconSize.small), strokeWidth = 2.dp)
    else CircularProgressIndicator(modifier.size(IconSize.small), strokeWidth = 2.dp, color = color)
}

/**
 * Chargement d'un bloc : la petite roue et ce qu'on attend (« Recherche des télés… »), ou la roue seule, centrée.
 * [inset] : marge à gauche (0 dans une fenêtre ou un bloc qui a déjà la sienne).
 */
@Composable
internal fun LoadingBlock(label: String? = null, modifier: Modifier = Modifier, inset: Dp = Screen.edge) {
    if (label == null) Box(modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    else Row(modifier.fillMaxWidth().padding(horizontal = inset, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        InlineSpinner()
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Message bref en bas de l'écran (« Chaîne masquée · Annuler », « Série suivie »), lu par TalkBack. [visible] l'affiche
 * et le retire en fondu.
 */
@Composable
internal fun AppSnackbar(
    visible: Boolean, text: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
    action: String? = null, onAction: () -> Unit = {},
) {
    AnimatedVisibility(visible, modifier = modifier, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut() + slideOutVertically { it / 2 }) {
        val c = MaterialTheme.colorScheme
        Surface(shape = RoundedCornerShape(Radius.card), color = c.secondaryContainer, contentColor = c.onSecondaryContainer,
            shadowElevation = 6.dp, modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
            Row(Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = if (action != null) 4.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) { Icon(icon, null, tint = c.primary, modifier = Modifier.size(IconSize.small)); Spacer(Modifier.width(10.dp)) }
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
                if (action != null) TextButton(onClick = onAction) { Text(action, color = c.primary) }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------- petites pièces

/** Pastille d'icône teintée (couleur d'accent légère) : carrée arrondie, ou ronde et plus petite ([small]). */
@Composable
internal fun IconBadge(icon: ImageVector, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, small: Boolean = false) {
    val size = if (small) IconSize.badgeSmall else IconSize.badge
    Box(modifier.size(size).clip(if (small) CircleShape else RoundedCornerShape(Radius.row)).background(color.copy(alpha = Alpha.tint)),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = color, modifier = Modifier.size(if (small) IconSize.small else IconSize.row))
    }
}

/** Petit texte posé sur une image (épisode, année, avancement d'un téléchargement), en haut à droite. */
@Composable
internal fun ImageBadge(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = Color.White,
        modifier = modifier.clip(RoundedCornerShape(Radius.badge)).background(Color.Black.copy(alpha = Alpha.scrim))
            .padding(horizontal = 6.dp, vertical = 2.dp))
}

/** La source d'un titre sur son affiche (« Arte », « Plex », « Libre ») : petite, sur fond sombre. */
@Composable
internal fun SourceBadge(mark: SourceMark, modifier: Modifier = Modifier) {
    val box = modifier.clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = Alpha.scrimStrong))
        .semantics { contentDescription = mark.name }
    when {
        // Logo du service (Arte, Plex…), comme les repères des chaînes sur les plateformes.
        mark.logo != null -> RemoteImage(mark.logo, box.size(24.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        mark.icon != null -> Box(box.size(24.dp), contentAlignment = Alignment.Center) {
            Icon(mark.icon, null, tint = Color.White, modifier = Modifier.size(16.dp)
                .then(if (mark.mirror) Modifier.graphicsLayer(scaleX = -1f) else Modifier))
        }
        else -> Text(mark.name, style = MaterialTheme.typography.labelSmall, color = Color.White, maxLines = 1,
            modifier = box.padding(horizontal = 6.dp, vertical = 3.dp))
    }
}

/** Repère de la source d'un titre : le logo du service, une icône (Libre, Archive, PeerTube) ou, à défaut, son nom ; [mirror] retourne l'icône (© retourné = copyleft, le signe du libre). */
internal class SourceMark(val name: String, val logo: String? = null, val icon: ImageVector? = null, val mirror: Boolean = false)

/** Note d'un film (« ★ 7,4 »), la même sur une affiche et sur la fiche. */
@Composable
internal fun RatingBadge(rating: Double, modifier: Modifier = Modifier, large: Boolean = false) {
    Row(modifier.clip(RoundedCornerShape(Radius.badge)).background(Color.Black.copy(alpha = Alpha.scrim))
        .padding(horizontal = if (large) 8.dp else 6.dp, vertical = if (large) 4.dp else 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Star, null, tint = AppColors.star, modifier = Modifier.size(if (large) 16.dp else 12.dp))
        Spacer(Modifier.width(if (large) 4.dp else 2.dp))
        Text(Labels.ratingNumber(rating), color = Color.White,
            style = if (large) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall)
    }
}

/** Avancement dans une vidéo : fine barre arrondie, la même sur toutes les images (à poser en bas, avec ses marges). */
@Composable
internal fun ProgressStrip(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.3f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0.03f, 1f)).height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
    }
}

// ---------------------------------------------------------------------------------------------- filtres et recherche

/** Fond des pilules (filtres, recherche, barre d'adresse du navigateur). */
@Composable
internal fun pillColor(): Color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = Alpha.pillBg)

/** Filtre rapide, aux couleurs des onglets : ambré quand il est choisi. Le seul style de filtre de l'appli. */
@Composable
internal fun Pill(label: String, selected: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, shape = Radius.pill,
        // La vue (avec icône) choisie : contour et texte ambrés ; un filtre choisi : fond ambré.
        color = if (selected && icon == null) c.primary else pillColor(),
        contentColor = if (selected) (if (icon == null) c.onPrimary else c.primary) else c.onSurfaceVariant,
        border = if (selected && icon != null) BorderStroke(1.5.dp, c.primary) else null,
        modifier = Modifier.height(36.dp).semantics { this.selected = selected },
    ) {
        Row(Modifier.padding(start = if (icon != null) 10.dp else 14.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, null, Modifier.size(IconSize.small)); Spacer(Modifier.width(Gaps.chip)) }
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

/** Séparateur fin entre deux groupes de pilules (la vue, puis les catégories). */
@Composable
internal fun PillDivider() {
    Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(20.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

/** Recherche en forme de pilule, comme la barre d'adresse du navigateur. */
@Composable
internal fun SearchPill(query: String, onChange: (String) -> Unit, hint: Int = R.string.iptv_search, modifier: Modifier = Modifier) {
    TextField(
        value = query, onValueChange = onChange, singleLine = true,
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Close, stringResource(R.string.cd_clear)) } },
        placeholder = { Text(stringResource(hint)) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        shape = Radius.pill,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = pillColor(), unfocusedContainerColor = pillColor(),
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.fillMaxWidth().padding(horizontal = Screen.edge, vertical = 8.dp),
    )
}

// ---------------------------------------------------------------------------------------------- vignettes

/**
 * Rangée restée à son début : elle y reste quand ses vignettes changent. Sinon la liste garde à l'écran la vignette
 * d'avant, et celles qui arrivent devant (les films d'un PC qu'on rallume) restent cachées à gauche.
 */
@Composable
internal fun rememberRowState(items: Any): androidx.compose.foundation.lazy.LazyListState {
    val state = rememberLazyListState()
    remember(items) {
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) state.requestScrollToItem(0)
        }
    }
    return state
}

/**
 * Dernière vignette d'une rangée : « Tout voir », au format de ses voisines. [captioned] : la vignette a son nom écrit
 * dessous (cartes « Reprendre ») ; « Tout voir » s'écrit alors à la même place, la flèche dans l'image.
 * [low] : tuile basse (chaînes, favoris) ; la flèche seule, sans sa pastille, laisse de l'air autour du texte.
 */
@Composable
internal fun SeeAllTile(label: String, modifier: Modifier, corner: Dp, captioned: Boolean = false, low: Boolean = false, aspect: Float = 16f / 9f, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    if (captioned) {
        Column(modifier.clip(RoundedCornerShape(corner)).clickable(role = Role.Button, onClick = onClick)) {
            Box(Modifier.fillMaxWidth().aspectRatio(aspect).clip(RoundedCornerShape(corner)).background(c.surfaceContainerHigh),
                contentAlignment = Alignment.Center) { IconBadge(Icons.AutoMirrored.Rounded.ArrowForward, small = true) }
            Spacer(Modifier.height(6.dp))
            Text(label, style = AppType.cardTitle, color = c.primary, maxLines = 1, modifier = Modifier.padding(horizontal = 2.dp))
        }
        return
    }
    Surface(onClick = onClick, shape = RoundedCornerShape(corner), color = c.surfaceContainerHigh, modifier = modifier) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (low) Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(16.dp), tint = c.primary)
            else { IconBadge(Icons.AutoMirrored.Rounded.ArrowForward, small = true); Spacer(Modifier.height(4.dp)) }
            // Un nom plus long que « Tout voir » (allemand, néerlandais…) rétrécit un peu au lieu d'être coupé.
            androidx.compose.foundation.text.BasicText(label, Modifier.padding(horizontal = 8.dp),
                style = MaterialTheme.typography.labelMedium.copy(color = c.primary), maxLines = 1, overflow = TextOverflow.Ellipsis,
                autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(9.sp, MaterialTheme.typography.labelMedium.fontSize, 0.5.sp))
        }
    }
}

// ---------------------------------------------------------------------------------------------- menus et dialogues

/** Menu d'une carte (appui long) : la même forme pour tous les menus de l'appli. */
@Composable
internal fun CardMenu(open: Boolean, onDismiss: () -> Unit, menu: List<Pair<String, () -> Unit>>) {
    DropdownMenu(expanded = open, onDismissRequest = onDismiss, shape = MenuShape) {
        menu.forEach { (label, action) ->
            DropdownMenuItem(text = { Text(label) }, onClick = { onDismiss(); action() })
        }
    }
}

/** Renommer (favori, chaîne) : le nom en cours, modifiable ; vide = celui d'origine. */
@Composable
internal fun RenameDialog(
    current: String, onDismiss: () -> Unit, title: String = stringResource(R.string.fav_rename),
    label: String = stringResource(R.string.fav_name), onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf(current) }
    val focus = LocalFocusManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(label) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
        },
        confirmButton = { TextButton(onClick = { onSave(name); onDismiss() }) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Confirmer une action ; [destructive] : le bouton de confirmation est rouge, comme celui qui a ouvert la question. */
@Composable
internal fun ConfirmDialog(
    title: String, text: String?, confirm: String, onDismiss: () -> Unit, destructive: Boolean = false, onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            TextButton(onClick = { onConfirm(); onDismiss() },
                colors = if (destructive) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors()) {
                Text(confirm)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
