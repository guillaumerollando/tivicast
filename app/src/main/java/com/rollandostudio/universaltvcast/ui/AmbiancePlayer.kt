package com.rollandostudio.universaltvcast.ui

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.AMBIANCE_COLOR
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.TvCast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.rollandostudio.universaltvcast.cast.Radio as CastRadio
import com.rollandostudio.universaltvcast.core.R as CoreR

// L'Ambiance en cours, sur l'écran de lecture : ce qui passe, la radio, passer, arrêter ; et le réglage de durée.

/**
 * Écran de lecture pendant l'ambiance : la photo affichée sur la télé (avec le halo qui respire), le thème et la
 * radio, « Photo suivante » et « Arrêter ».
 */
@Composable
fun AmbiancePlayer(state: CastState) {
    val now = state.ambiance ?: return
    val c = MaterialTheme.colorScheme
    val preview by Ambiance.preview.collectAsState()
    val col = ambianceColor(now.theme, now.mood)
    // L'aperçu de ce qui passe sur la télé.
    val previewBox: @Composable (Modifier) -> Unit = { m ->
        Box(m.aspectRatio(16f / 9f).clip(RoundedCornerShape(Radius.hero)).background(favBrush(col)), contentAlignment = Alignment.Center) {
            val bmp = preview
            if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentScale = ContentScale.Crop)
            else Box(Modifier.size(88.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                // En préparation : un indicateur qui tourne autour de l'icône.
                if (state.phase == Phase.SENDING) CircularProgressIndicator(Modifier.size(88.dp), color = Color.White, strokeWidth = 3.dp)
                Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(40.dp))
            }
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))))
            Column(Modifier.align(Alignment.BottomStart).padding(18.dp)) {
                Text(stringResource(CoreR.string.amb_title) + " · " + stringResource(now.theme.label),
                    style = MaterialTheme.typography.titleMedium, color = Color.White)
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    EqualizerBars(active = state.phase == Phase.PLAYING, color = col)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        // En préparation : on le dit (et pas « pas de radio » alors qu'on la cherche encore).
                        if (state.phase == Phase.SENDING) stringResource(R.string.amb_preparing)
                        else (now.station?.let { stringResource(R.string.amb_radio, it) }
                            ?: if (now.mood == Ambiance.Mood.NONE) stringResource(CoreR.string.amb_mood_none) else stringResource(R.string.amb_no_radio)) +
                            (state.renderer?.let { " · " + it.name } ?: ""),
                        style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.92f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.phase == Phase.SENDING) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
            }
    }
    // Le morceau, la radio et les commandes.
    val controls: @Composable ColumnScope.() -> Unit = {
        // Le morceau qui passe (quand la radio le dit).
        // Changement de morceau : l'ancien glisse vers le bas en s'effaçant, le nouveau monte en apparaissant.
        AnimatedContent(now.track, label = "morceau", transitionSpec = {
            (fadeIn(tween(500, 150)) +
                slideInVertically(tween(500, 150)) { -it / 2 })
                .togetherWith(fadeOut(tween(250)) +
                    slideOutVertically(tween(250)) { it / 3 })
        }) { t ->
            if (t != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.MusicNote, null, tint = col, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(t, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        now.credit?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        // « Choisir une radio » : la liste des radios du style (ou de « Mes radios »), celle qui joue cochée ; un toucher
        // y passe (sans couper l'image si elle est au même format).
        if (state.phase == Phase.PLAYING && now.station != null && Ambiance.canSwitchRadio()) {
            val busyRadio by Ambiance.radioBusy.collectAsState()
            var open by remember { mutableStateOf(false) }
            val ctx = LocalContext.current
            LaunchedEffect(Unit) {
                Ambiance.radioFailed.collect { Toast.makeText(ctx, R.string.amb_preview_failed, Toast.LENGTH_SHORT).show() }
            }
            Box {
                AssistChip(onClick = { open = true }, enabled = !busyRadio,
                    leadingIcon = {
                        if (busyRadio) InlineSpinner()
                        else Icon(Icons.Rounded.Radio, null, Modifier.size(16.dp))
                    },
                    label = { Text(stringResource(R.string.amb_pick_radio)) })
                DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 420.dp), shape = MenuShape) {
                    val choices by produceState<List<CastRadio.Station>?>(null, open) {
                        value = if (open) withContext(Dispatchers.IO) { Ambiance.radioChoices() } else null
                    }
                    val list = choices
                    if (list == null) Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        InlineSpinner()
                    } else list.forEach { st ->
                        val on = st.url == Ambiance.currentRadioUrl
                        DropdownMenuItem(
                            text = { Text(st.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (on) FontWeight.SemiBold else null,
                                modifier = Modifier.widthIn(max = 260.dp)) },
                            leadingIcon = { if (on) Icon(Icons.Rounded.Check, null, tint = c.primary) else Icon(Icons.Rounded.Radio, null) },
                            onClick = { open = false; Ambiance.switchRadio(st) })
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Gaps.stack)) {
            BigButton(stringResource(if (now.theme == Ambiance.Theme.VISUALIZER) CoreR.string.viz_next else CoreR.string.amb_next),
                modifier = Modifier.weight(1f), icon = Icons.Rounded.SkipNext, kind = ButtonKind.Tonal, onClick = { Ambiance.skip() })
            // En préparation : on annule le départ (sinon l’arrêt attendait la fin du départ, puis coupait l’ambiance qui venait de démarrer).
            BigButton(stringResource(CoreR.string.action_stop), modifier = Modifier.weight(1f), icon = Icons.Rounded.Stop, kind = ButtonKind.Outlined,
                onClick = { if (state.phase == Phase.SENDING) TvCast.cancel() else TvCast.stop() })
        }
        var settings by remember { mutableStateOf(false) }
        if (settings) AmbianceSheet(onDismiss = { settings = false })
        TextButton(onClick = { settings = true }) { Text(stringResource(R.string.amb_change)) }
    }
    PlayerLayout(previewBox, controls = controls)
}

/** Durée de chaque photo (ou de chaque visualiseur) : un curseur, la valeur à droite du titre. */
@Composable
internal fun DurationSlider(@StringRes title: Int) {
    val seconds by Ambiance.seconds.collectAsState()
    var i by remember(seconds) { mutableStateOf(DURATIONS.indexOfFirst { it >= seconds }.takeIf { it >= 0 } ?: DURATIONS.lastIndex) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(durationLabel(DURATIONS[i]), style = MaterialTheme.typography.titleMedium, color = Color(AMBIANCE_COLOR))
        }
        Slider(value = i.toFloat(), onValueChange = { i = it.toInt() },
            onValueChangeFinished = { Ambiance.setSeconds(DURATIONS[i]) },
            valueRange = 0f..DURATIONS.lastIndex.toFloat(), steps = DURATIONS.size - 2)
    }
}

/** « 30 s », « 1 min », « 1 min 30 », « 1 h ». */
internal fun durationLabel(s: Int): String = when {
    s >= 3600 -> "1 h"
    s >= 60 && s % 60 == 0 -> "${s / 60} min"
    s >= 60 -> "${s / 60} min ${s % 60}"
    else -> "$s s"
}

/** Les durées du curseur : de 10 secondes à 1 heure, pas de plus en plus larges. */
internal val DURATIONS = listOf(10, 15, 20, 30, 45, 60, 90) + (2..9).map { it * 60 } + listOf(600, 900, 1200, 1800, 2700, 3600)
