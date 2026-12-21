package com.rollandostudio.universaltvcast.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Intake
import com.rollandostudio.universaltvcast.cast.PhoneEngine
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.proxy.Dash
import com.rollandostudio.universaltvcast.subs.SubtitleFinder
import java.util.Locale

// Les options de l'écran de lecture : langue (piste son) et sous-titres, avec leur décalage.

/** Langue (piste son) quand la vidéo en propose plusieurs (Arte : français, VO, allemand, audiodescription…). */
@Composable
internal fun AudioCard(s: CastState) {
    if (s.audioTracks.size < 2) return
    var open by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf(false) }
    val current = s.audioTracks.getOrNull(s.audioIndex)?.name.orEmpty()
    // Voix d'un fichier (MKV, MP4, TS) lu sur la télé : c'est elle qui les propose, comme les sous-titres intégrés.
    val fileVoices = s.audioTracks.none { it.uri.startsWith("http") || it.uri.startsWith(Dash.AUDIO) }
    val onTv = fileVoices && !s.onPhone
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(Radius.panel),
        modifier = Modifier.animateContentSize(),
    ) {
        Column {
            Box {
                OptionRow(Icons.Rounded.Translate, stringResource(R.string.audio_language),
                    if (onTv) s.audioTracks.joinToString { it.name } else current.replaceFirstChar { it.titlecase() },
                    active = !onTv, onClick = { if (onTv) note = !note else open = true })
                AudioMenu(s, open && !onTv) { open = false }
            }
            if (onTv && note) Text(stringResource(R.string.audio_on_tv_note), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
        }
    }
}

/** Les voix au choix. La même liste sous la vidéo et en plein écran. */
@Composable
internal fun AudioMenu(s: CastState, open: Boolean, onDismiss: () -> Unit) = DropdownMenu(open, onDismissRequest = onDismiss, shape = MenuShape) {
    s.audioTracks.forEachIndexed { i, t ->
        DropdownMenuItem(
            text = { Text(t.name.replaceFirstChar { it.titlecase() }) },
            leadingIcon = { if (i == s.audioIndex) Icon(Icons.Rounded.Check, null) },
            onClick = { onDismiss(); TvCast.selectAudio(i) },
        )
    }
}

/**
 * Ligne commune des cartes « Langue » et « Sous-titres » : icône, titre, choix en cours ; toute la largeur réagit au
 * toucher (un appui ouvre la liste). [trailing] : un bouton en bout de ligne (décalage des sous-titres).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OptionRow(
    icon: ImageVector, title: String, value: String, active: Boolean,
    onClick: () -> Unit, onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick)
            .padding(start = 16.dp, end = if (trailing != null) 8.dp else 16.dp, top = 6.dp, bottom = 6.dp)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (active) c.primary else c.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.width(8.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

/**
 * Sous-titres : une ligne « Sous-titres · Français ». Un appui ouvre directement la liste (Aucun, les pistes
 * proposées) ; un appui long, les options (ajouter un fichier). Sous-titre choisi : un petit bouton « Décalage »
 * déplie le réglage.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SubtitlesCard(s: CastState) {
    val context = LocalContext.current
    val media = s.media ?: return
    var list by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    // Réglage du décalage déplié (la vidéo attend en pause pendant le réglage).
    var expanded by rememberSaveable(media.url) { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        TvCast.addSubtitle(uri, Intake.nameOf(context, uri))
        if (!expanded) TvCast.panelClosed()
    }
    // Sur la télé, les sous-titres déjà dans la vidéo (MKV) se choisissent avec sa télécommande : on le dit simplement.
    val inVideo = s.embeddedSubs.isNotEmpty() && !s.onPhone
    val none = stringResource(if (inVideo) R.string.subs_in_video else R.string.subs_none)
    val inVideoLangs = s.embeddedSubs.distinct().joinToString { SubtitleFinder.label(it) }
    val phoneTracks by PhoneEngine.textTracks.collectAsState()
    val phoneSel by PhoneEngine.textSelected.collectAsState()
    val inside = if (s.onPhone && s.subIndex < 0) phoneTracks.getOrNull(phoneSel)?.shownName(phoneSel) else null
    val current = inside ?: media.subs.getOrNull(s.subIndex)?.name ?: none
    LaunchedEffect(s.subIndex) { if (s.subIndex < 0 && !inVideo) expanded = false }
    // Changer les sous-titres met la vidéo en pause ; refermer le réglage la relance.
    DisposableEffect(expanded) {
        val open = expanded // valeur figée : à la fermeture, `expanded` vaut déjà false
        onDispose { if (open) TvCast.panelClosed() }
    }
    val addLabel = stringResource(R.string.subs_add)
    val c = MaterialTheme.colorScheme
    Card(
        colors = CardDefaults.cardColors(containerColor = c.surfaceContainerLow),
        shape = RoundedCornerShape(Radius.panel),
        modifier = Modifier.animateContentSize(),
    ) {
        Column {
            Box {
                OptionRow(
                    Icons.Rounded.Subtitles, stringResource(R.string.subs_title), current,
                    active = s.subIndex >= 0 || inside != null,
                    onClick = { if (inVideo) expanded = !expanded else list = true },
                    onLongClick = if (inVideo) null else ({ options = true }),
                    onLongClickLabel = if (inVideo) null else addLabel,
                    trailing = if (s.subIndex >= 0 && !inVideo) ({
                        // Le décalage, à portée d'un appui une fois un sous-titre choisi.
                        TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 10.dp)) {
                            Text(
                                if (s.subDelay != 0.0) String.format(java.util.Locale.getDefault(), "%+.1f s", s.subDelay)
                                else stringResource(R.string.subs_delay),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }) else null,
                )
                // La liste, en un appui.
                SubtitleMenu(s, list, onDismiss = { list = false }, onChosen = { if (!expanded) TvCast.panelClosed() }) {
                    // Rien à choisir : l'ajout d'un fichier est proposé ici aussi (sinon, appui long).
                    if (media.subs.isEmpty()) DropdownMenuItem(
                        text = { Text(addLabel) },
                        leadingIcon = { Icon(Icons.Rounded.Add, null) },
                        onClick = { list = false; pick.launch(arrayOf("*/*")) },
                    )
                }
                // Les options, à l'appui long.
                DropdownMenu(expanded = options, onDismissRequest = { options = false }, shape = MenuShape) {
                    DropdownMenuItem(
                        text = { Text(addLabel) },
                        leadingIcon = { Icon(Icons.Rounded.Add, null) },
                        onClick = { options = false; pick.launch(arrayOf("*/*")) },
                    )
                }
            }
            if (expanded) Column(Modifier.padding(horizontal = 16.dp)) {
                if (inVideo) {
                    // Les langues en entier (la ligne repliée ne dit que « Déjà dans la vidéo »).
                    Text(inVideoLangs, style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.subs_in_video_note), style = MaterialTheme.typography.bodyMedium,
                        color = c.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                } else {
                    SubtitleDelay(s.subDelay)
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.subs_note), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

/** « Français · Forcés » ; sans langue ni nom : son rang. */
private fun PhoneEngine.TextTrack.shownName(rank: Int): String =
    listOfNotNull(lang?.let { SubtitleFinder.label(it) }, label?.takeIf { it.isNotBlank() }).distinct().joinToString(" · ").ifEmpty { "#${rank + 1}" }

/**
 * Les sous-titres au choix : aucun, ceux de la vidéo (lue sur le téléphone, où ils se changent sans rien recharger), puis
 * ceux trouvés ou ajoutés par l'appli. La même liste sous la vidéo et en plein écran.
 */
@Composable
internal fun SubtitleMenu(s: CastState, open: Boolean, onDismiss: () -> Unit, onChosen: () -> Unit, more: @Composable () -> Unit = {}) {
    val tracks by PhoneEngine.textTracks.collectAsState()
    val selected by PhoneEngine.textSelected.collectAsState()
    val subs = s.media?.subs.orEmpty()
    val inside = if (s.onPhone) tracks else emptyList()
    val now = if (inside.isNotEmpty() && s.subIndex < 0) selected else -1
    val inVideo = s.embeddedSubs.isNotEmpty() && !s.onPhone
    fun app(i: Int) { onDismiss(); TvCast.selectSubtitle(i); onChosen() }
    @Composable fun line(name: String, on: Boolean, detail: String? = null, click: () -> Unit) = DropdownMenuItem(
        text = {
            Column {
                Text(name)
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        leadingIcon = { if (on) Icon(Icons.Rounded.Check, null) },
        onClick = click,
    )
    DropdownMenu(expanded = open, onDismissRequest = onDismiss, shape = MenuShape) {
        line(stringResource(if (inVideo) R.string.subs_in_video else R.string.subs_none), s.subIndex < 0 && now < 0) {
            // Sur le téléphone, retirer un sous-titre de l'appli ou de la vidéo ne demande pas de la relancer.
            if (s.onPhone) { onDismiss(); TvCast.selectPhoneText(-1) } else app(-1)
        }
        // Deux provenances : on les distingue (« Français » peut être dans les deux).
        val origin = stringResource(R.string.subs_in_video).takeIf { subs.isNotEmpty() }
        inside.forEachIndexed { i, t -> line(t.shownName(i), i == now, origin) { onDismiss(); TvCast.selectPhoneText(i) } }
        subs.forEachIndexed { i, sub -> line(sub.name, i == s.subIndex) { app(i) } }
        more()
    }
}

/** Décalage des sous-titres : − les avance, + les retarde, par pas d'une demi-seconde. */
@Composable
internal fun SubtitleDelay(delay: Double) {
    val c = MaterialTheme.colorScheme
    val value = String.format(java.util.Locale.getDefault(), "%+.1f s", delay).replace("+0,0", "0,0").replace("+0.0", "0.0")
    val label = stringResource(R.string.subs_delay)
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        FilledTonalIconButton(onClick = { TvCast.shiftSubtitles(-0.5) }, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Rounded.Remove, stringResource(R.string.cd_subs_earlier))
        }
        Text(
            value, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            modifier = Modifier.width(76.dp).semantics { contentDescription = "$label : $value"; liveRegion = LiveRegionMode.Polite },
        )
        FilledTonalIconButton(onClick = { TvCast.shiftSubtitles(0.5) }, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Rounded.Add, stringResource(R.string.cd_subs_later))
        }
    }
    Text(stringResource(R.string.subs_delay_hint), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp))
    if (delay != 0.0) {
        TextButton(onClick = TvCast::resetSubtitleDelay, contentPadding = PaddingValues(horizontal = 0.dp)) {
            Text(stringResource(R.string.subs_delay_reset))
        }
    }
}
