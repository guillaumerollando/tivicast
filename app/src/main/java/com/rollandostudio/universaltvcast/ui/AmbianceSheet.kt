package com.rollandostudio.universaltvcast.ui

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.AMBIANCE_COLOR
import com.rollandostudio.universaltvcast.cast.AMBIANCE_IDEAS
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.cast.MyMusic
import com.rollandostudio.universaltvcast.cast.RadioPreview
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Look
import com.rollandostudio.universaltvcast.data.SupportStore
import com.rollandostudio.universaltvcast.data.Supporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.rollandostudio.universaltvcast.core.R as CoreR

/**
 * Mode Ambiance (pack soutien). Quatre rubriques de même allure (carte, pastille d'icône, titre) : les ambiances
 * (gardées et idées toutes faites), les images (photos ou visualiseurs), la musique, l'affichage (heure, durée) ; puis
 * « Garder cette ambiance » et « Lancer sur la télé ». Sans le pack : tout se voit, et l'invitation à soutenir
 * remplace le bouton.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AmbianceSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val unlocked by Supporter.unlocked.collectAsState()
    val price by Supporter.price.collectAsState()
    val theme by Ambiance.theme.collectAsState()
    val mood by Ambiance.mood.collectAsState()
    val clock by Ambiance.clock.collectAsState()
    val photos by Look.photos.collectAsState()
    val vizSet by Ambiance.vizSet.collectAsState()
    val tv by TvCast.state.collectAsState()
    // Une ambiance passe déjà : les réglages ne changent la télé qu'avec « Appliquer sur la télé ».
    val running = tv.ambiance != null && Ambiance.running()
    var busy by remember { mutableStateOf(false) }
    var radioPicker by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    // Une radio qui ne se laisse pas écouter : on le dit (au lieu d'un bouton qui ne fait rien).
    LaunchedEffect(Unit) {
        RadioPreview.failed.collect {
            android.widget.Toast.makeText(ctx, R.string.amb_preview_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    var saving by remember { mutableStateOf(false) }
    if (saving) SavePresetDialog(onDismiss = { saving = false })
    if (manage) ManageMusicDialog(onDismiss = { manage = false }, onAddRadio = { manage = false; radioPicker = true })
    if (radioPicker) RadioPickerDialog(onDismiss = { radioPicker = false })
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch(kotlinx.coroutines.Dispatchers.IO) { MyMusic.add(ctx, uris); Ambiance.setMood(Ambiance.Mood.MY_MUSIC) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Look.MAX_PHOTOS)) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = true
        scope.launch { withContext(Dispatchers.IO) { Look.setPhotos(uris) }; Ambiance.setTheme(Ambiance.Theme.MINE); busy = false }
    }
    val c = MaterialTheme.colorScheme
    // Sans le pack soutien : seules les idées toutes faites ; le reste se voit, grisé, et présente le pack au toucher.
    val buy: () -> Unit = {
        val ok = activity?.let { SupportStore.buy(it) } ?: false
        if (!ok) Toast.makeText(ctx, R.string.pack_unavailable, Toast.LENGTH_LONG).show()
    }
    // Sans le pack, l'ambiance réglée est toujours une des idées, avec sa durée (sinon : la première).
    LaunchedEffect(unlocked) {
        if (!unlocked) (AMBIANCE_IDEAS.firstOrNull { it.matches(Ambiance.theme.value, Ambiance.mood.value, Ambiance.vizSet.value) } ?: AMBIANCE_IDEAS.first()).apply()
    }
    AppSheet(onDismiss, full = true) {
            item {
                // En-tête à la couleur de l'ambiance.
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.panel)).background(favBrush(Color(AMBIANCE_COLOR))).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(CoreR.string.amb_title), style = MaterialTheme.typography.titleLarge, color = Color.White)
                    }
                    Text(stringResource(R.string.amb_sub), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = Alpha.onColorSecondary))
                }
            }
            // Ambiances : celles gardées (toucher : la lancer ; appui long : la retirer), puis des idées toutes faites
            // (toucher : règle photos, musique et visualiseurs ; on lance ensuite avec le bouton du bas).
            item {
                val presets by Ambiance.presets.collectAsState()
                AmbCard(Icons.Rounded.Favorite, stringResource(if (unlocked) R.string.amb_presets else R.string.amb_ideas)) {
                    if (!unlocked) AmbNote(stringResource(R.string.amb_free_hint))
                    else if (presets.isEmpty()) AmbNote(stringResource(R.string.amb_presets_hint))
                    else LazyRow(Modifier.bleed(16.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(presets.size) { i ->
                            val p = presets[i]
                            PresetCard(p, enabled = true) {
                                // Comme une vidéo : rien ne part sans qu'on appuie sur « Lancer sur la télé » (la télé
                                // retenue n'est peut-être pas la bonne). On charge seulement ses réglages.
                                Ambiance.applyPreset(p, start = false)
                            }
                        }
                    }
                    if (unlocked) AmbLabel(stringResource(R.string.amb_ideas))
                    LazyRow(Modifier.bleed(16.dp), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(AMBIANCE_IDEAS.size) { i ->
                            val idea = AMBIANCE_IDEAS[i]
                            IdeaCard(idea, selected = idea.matches(theme, mood, vizSet)) { idea.apply() }
                        }
                    }
                }
            }
            // Images : photos (les miennes ou un thème) ou visualiseurs de la musique.
            item {
                AmbCard(Icons.Rounded.PhotoLibrary, stringResource(R.string.amb_photos), locked = !unlocked, onLocked = buy) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Ambiance.Theme.entries.forEach { t ->
                            FilterChip(selected = theme == t, onClick = {
                                if (t == Ambiance.Theme.MINE && photos.isEmpty()) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                else Ambiance.setTheme(t)
                            }, label = { Text(stringResource(t.label)) })
                        }
                    }
                    if (theme == Ambiance.Theme.MINE) Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(enabled = !busy, onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                            Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.style_photos))
                        }
                        Spacer(Modifier.width(12.dp))
                        if (photos.isNotEmpty()) Text(pluralStringResource(R.plurals.style_photos_count, photos.size, photos.size),
                            style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                    }
                    if (theme == Ambiance.Theme.VISUALIZER) VizPicker(vizSet, needMusic = mood == Ambiance.Mood.NONE)
                }
            }
            // Musique : mes radios (« + » pour en ajouter), les styles gardés, « Ma musique » et « Gérer ».
            item {
                val mine by Ambiance.myRadios.collectAsState()
                val current by Ambiance.myRadio.collectAsState()
                val hidden by Ambiance.hiddenMoods.collectAsState()
                AmbCard(Icons.Rounded.MusicNote, stringResource(R.string.amb_music), locked = !unlocked, onLocked = buy) {
                    AmbLabel(stringResource(R.string.amb_my_radios))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        mine.forEach { st ->
                            FilterChip(selected = mood == Ambiance.Mood.MY_RADIO && current?.url == st.url, onClick = { Ambiance.useRadio(st) },
                                leadingIcon = { Icon(Icons.Rounded.Radio, null, Modifier.size(16.dp)) },
                                label = { Text(st.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp)) })
                        }
                        AssistChip(onClick = { radioPicker = true },
                            leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(16.dp)) },
                            label = { Text(stringResource(if (mine.isEmpty()) R.string.amb_add_radio_first else R.string.amb_add_radio)) })
                    }
                    // « Radios par style » ; ▶ fait écouter le style choisi sur le téléphone (sans lancer la télé).
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                        AmbLabel(stringResource(R.string.amb_styles), Modifier.weight(1f))
                        if (mood.tags.isNotEmpty()) StylePreviewButton(mood)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Ambiance.Mood.entries.filter { it != Ambiance.Mood.MY_RADIO && it !in hidden }.forEach { m ->
                            FilterChip(selected = mood == m, onClick = {
                                Ambiance.setMood(m)
                                if (m == Ambiance.Mood.MY_MUSIC && MyMusic.tracks.value.isEmpty()) pickMusic.launch(arrayOf("audio/*"))
                            }, label = { Text(stringResource(m.label)) })
                        }
                        AssistChip(onClick = { manage = true },
                            leadingIcon = { Icon(Icons.Rounded.Tune, null, Modifier.size(16.dp)) },
                            label = { Text(stringResource(R.string.amb_manage)) })
                    }
                    // « Ma musique » : les morceaux choisis, en ajouter, tout retirer.
                    if (mood == Ambiance.Mood.MY_MUSIC) {
                        val tracks by MyMusic.tracks.collectAsState()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.LibraryMusic, null, tint = Color(AMBIANCE_COLOR), modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(pluralStringResource(R.plurals.amb_music_count, tracks.size, tracks.size),
                                style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            TextButton(onClick = { pickMusic.launch(arrayOf("audio/*")) }) { Text(stringResource(R.string.amb_pick_music)) }
                        }
                        if (tracks.isNotEmpty()) TextButton(onClick = { MyMusic.clear() }) { Text(stringResource(R.string.amb_music_clear)) }
                        AmbNote(stringResource(R.string.amb_music_note))
                    }
                }
            }
            // Affichage : l'heure, et la durée de chaque photo (ou de chaque visualiseur quand plusieurs sont choisis).
            item {
                AmbCard(Icons.Rounded.Schedule, stringResource(R.string.amb_display), locked = !unlocked, onLocked = buy) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.amb_clock), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Switch(clock || !unlocked, { Ambiance.setClock(it) })
                    }
                    val vizMode = theme == Ambiance.Theme.VISUALIZER
                    if (!vizMode || vizSet.size > 1) DurationSlider(if (vizMode) R.string.amb_viz_switch else R.string.amb_each)
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton(stringResource(if (running) R.string.amb_apply else R.string.amb_start), icon = Icons.Rounded.Tv, enabled = !busy,
                        onClick = {
                            // Pas encore de télé choisie : on la choisit d'abord (sinon l'écran de lecture serait vide).
                            if (TvCast.state.value.renderer == null) { onDismiss(); Nav.tvs.value = true }
                            else { if (running) Ambiance.apply() else Ambiance.start(); Nav.tab.value = Tab.PLAYER; onDismiss() }
                        })
                    // La télé qui va recevoir l'ambiance, sous le bouton : on voit où ça part avant d'appuyer.
                    TvCast.state.collectAsState().value.renderer?.let { tv ->
                        Text(stringResource(R.string.player_on_tv, tv.name), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    if (unlocked) BigButton(stringResource(R.string.amb_save_preset), icon = Icons.Rounded.StarBorder, kind = ButtonKind.Outlined,
                        onClick = { saving = true })
                }
            }
            if (tv.renderer == null) item { AmbNote(stringResource(CoreR.string.notice_pick_tv)) }
            // Sans le pack : l'invitation à soutenir, sous le bouton (l'ambiance, elle, se lance quand même).
            if (!unlocked) item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.panel)).background(c.primaryContainer.copy(alpha = Alpha.scrim)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Favorite, null, tint = c.primary)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.pack_title), style = MaterialTheme.typography.titleMedium)
                    }
                    Text(stringResource(R.string.amb_pack_body), style = MaterialTheme.typography.bodyMedium)
                    BigButton(price?.let { stringResource(R.string.pack_buy, it) } ?: stringResource(R.string.pack_buy_noprice), icon = Icons.Rounded.Favorite, onClick = buy)
                }
            }
            item { AmbNote(stringResource(R.string.amb_credits_note)) }
    }
}

/** Une idée d'ambiance toute faite : des images, un style de musique, et pour le visualiseur, ceux qui vont avec. */
