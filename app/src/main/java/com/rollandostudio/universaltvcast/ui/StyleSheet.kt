package com.rollandostudio.universaltvcast.ui

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.AMBIANCE_COLOR
import com.rollandostudio.universaltvcast.cast.IdleScreen
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Look
import com.rollandostudio.universaltvcast.data.SupportStore
import com.rollandostudio.universaltvcast.data.Supporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.rollandostudio.universaltvcast.core.R as CoreR

/**
 * Personnalisation (pack soutien) : couleur, noir OLED, écran d'attente de la télé, icône de l'appli.
 * Sans le pack, tout se voit (aperçu compris) mais reste grisé, avec l'invitation à soutenir : rien d'utile n'en dépend.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StyleSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val unlocked by Supporter.unlocked.collectAsState()
    val price by Supporter.price.collectAsState()
    val accent by Look.accent.collectAsState()
    val oled by Look.oled.collectAsState()
    val pcLinked = com.rollandostudio.universaltvcast.pc.Pc.status.collectAsState().value.values.any { it != com.rollandostudio.universaltvcast.pc.Pc.Status.REMOVED }
    val idle by Look.idle.collectAsState()
    val message by Look.message.collectAsState()
    val icon by Look.icon.collectAsState()
    val photos by Look.photos.collectAsState()
    val idlePhoto by Look.idlePhoto.collectAsState()
    var busyPhotos by remember { mutableStateOf(false) }
    // Écran d'attente : une seule photo, puis on la cadre au format de la télé (avant : jusqu'à 12 photos, une seule
    // montrée, sans recadrage possible).
    var cropping by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busyPhotos = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { Look.setIdleOriginal(uri) }.isSuccess }
            busyPhotos = false
            if (ok) cropping = true
        }
    }
    if (cropping) CropDialog(Look.idleOriginal(), onDismiss = { cropping = false }) { l, t, r, b ->
        cropping = false
        busyPhotos = true
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { Look.cropIdle(l, t, r, b) } }
            if (Look.idle.value != Look.Idle.PHOTO) Look.setIdle(Look.Idle.PHOTO)
            busyPhotos = false
        }
    }
    val pickEmblem = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { withContext(Dispatchers.IO) { runCatching { Look.setEmblem(uri) } } }
    }
    val enabled = unlocked
    val dim = Modifier.alpha(if (enabled) 1f else 0.45f)

    AppSheet(onDismiss, title = stringResource(R.string.style_title), gap = Gaps.section) {
            // Le pack : remerciement s'il est là, sinon l'invitation (achat unique, l'appli reste gratuite).
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = Alpha.scrim)),
                    shape = RoundedCornerShape(Radius.panel)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Favorite, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(if (unlocked) R.string.pack_thanks else R.string.pack_title),
                                style = MaterialTheme.typography.titleMedium)
                        }
                        if (!unlocked) {
                            Text(stringResource(R.string.pack_body), style = MaterialTheme.typography.bodyMedium)
                            BigButton(price?.let { stringResource(R.string.pack_buy, it) } ?: stringResource(R.string.pack_buy_noprice),
                                icon = Icons.Rounded.Favorite, onClick = {
                                    val ok = activity?.let { SupportStore.buy(it) } ?: false
                                    if (!ok) Toast.makeText(context, R.string.pack_unavailable, Toast.LENGTH_LONG).show()
                                })
                            Text(stringResource(R.string.pack_once), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // Le mode Ambiance, l'autre grande fonction du pack : on y va d'ici aussi.
            item {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.card)).background(favBrush(Color(AMBIANCE_COLOR)))
                        .clickable { Nav.ambiance.value = true }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(CoreR.string.amb_title), style = MaterialTheme.typography.titleMedium, color = Color.White)
                        Text(stringResource(R.string.amb_sub), style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = Alpha.onColorSecondary))
                    }
                }
            }
            // ---------------------------------------------------------------- couleur
            item { Section(stringResource(R.string.style_color), enabled) }
            item {
                FlowRow(dim, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Look.Accent.entries.forEach { a ->
                        val c = Color(a.argb)
                        val on = a == accent
                        Box(
                            Modifier.size(44.dp).clip(CircleShape).background(c)
                                .border(BorderStroke(if (on) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface), CircleShape)
                                .clickable(enabled = enabled, role = Role.RadioButton) { Look.setAccent(a) }
                                .semantics { contentDescription = a.name.lowercase() },
                            contentAlignment = Alignment.Center,
                        ) { if (on) Icon(Icons.Rounded.Check, null, tint = AppColors.check) }
                    }
                }
            }
            item {
                // Rangée de réglage ordinaire ; sa marge intérieure tombe sur celle de la fenêtre.
                SwitchSetting(stringResource(R.string.style_oled), stringResource(R.string.style_oled_sub), oled,
                    modifier = dim.bleed(16.dp), enabled = enabled) { Look.setOled(it) }
            }
            // Un PC relié prend la même couleur et le même noir (PcLook) : on le dit.
            if (pcLinked) item {
                Text(stringResource(R.string.style_pc_shared), dim, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // ---------------------------------------------------------------- écran d'attente
            item { Section(stringResource(R.string.style_idle), enabled) }
            item {
                // Aperçu : la même image que celle envoyée à la télé (refaite à chaque réglage).
                val clockBg by Look.clockBg.collectAsState(); val theme by Look.theme.collectAsState()
                val script by Look.script.collectAsState(); val place by Look.place.collectAsState()
                val motif by Look.motif.collectAsState(); val sub by Look.subline.collectAsState(); val emblem by Look.emblem.collectAsState()
                val img by produceState<ImageBitmap?>(null, unlocked, accent, idle, message, photos, idlePhoto, clockBg, theme, script, place, motif, sub, emblem) {
                    value = withContext(Dispatchers.Default) {
                        runCatching { IdleScreen.jpeg(context).let { BitmapFactory.decodeByteArray(it, 0, it.size) }.asImageBitmap() }.getOrNull()
                    }
                }
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(Radius.card))
                    .background(Color.Black), contentAlignment = Alignment.Center) {
                    img?.let { Image(it, stringResource(R.string.style_idle), Modifier.fillMaxWidth()) }
                }
            }
            item {
                Row(dim, horizontalArrangement = Arrangement.spacedBy(Gaps.chip)) {
                    listOf(Look.Idle.CLASSIC to R.string.style_idle_classic, Look.Idle.PHOTO to R.string.style_idle_photo,
                        Look.Idle.MESSAGE to R.string.style_idle_message).forEach { (i, label) ->
                        FilterChip(selected = idle == i, enabled = enabled, onClick = {
                            Look.setIdle(i)
                            if (i == Look.Idle.PHOTO && idlePhoto == null)
                                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }, label = { Text(stringResource(label)) })
                    }
                }
            }
            // Message : tout se compose à partir de choix guidés (thème, fond, écriture, place, motif).
            if (idle == Look.Idle.MESSAGE) item {
                val theme by Look.theme.collectAsState()
                Column(dim, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.idle_theme), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyRow(Modifier.bleed(Sheet.edge), contentPadding = PaddingValues(horizontal = Sheet.edge), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(Look.Theme.entries) { t ->
                            val (ca, cb) = if (t == Look.Theme.APP) accent.argb.toInt() to t.b.toInt() else t.a.toInt() to t.b.toInt()
                            val on = t == theme
                            Column(Modifier.width(84.dp).clickable(enabled = enabled, role = Role.RadioButton) { Look.setTheme(t) },
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.size(56.dp).clip(CircleShape)
                                    .background(Brush.linearGradient(listOf(Color(ca), Color(cb))))
                                    .border(BorderStroke(if (on) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface), CircleShape),
                                    contentAlignment = Alignment.Center) { if (on) Icon(Icons.Rounded.Check, null, tint = Color.White) }
                                Spacer(Modifier.height(4.dp))
                                Text(stringResource(themeLabel(t)), style = MaterialTheme.typography.labelMedium, maxLines = 2, minLines = 2,
                                    textAlign = TextAlign.Center,
                                    color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    val clockBg by Look.clockBg.collectAsState()
                    ChoiceRow(R.string.idle_background, listOf(Look.ClockBg.GLOW to R.string.clock_bg_glow, Look.ClockBg.DUO to R.string.clock_bg_duo,
                        Look.ClockBg.GRADIENT to R.string.clock_bg_gradient, Look.ClockBg.BLACK to R.string.clock_bg_black), clockBg, enabled) { Look.setClockBg(it) }
                    val place by Look.place.collectAsState()
                    ChoiceRow(R.string.idle_place, listOf(Look.Place.CENTER to R.string.place_center, Look.Place.CORNER to R.string.place_corner), place, enabled) { Look.setPlace(it) }
                    val motif by Look.motif.collectAsState()
                    ChoiceRow(R.string.idle_motif, listOf(Look.Motif.WAVES to R.string.motif_waves, Look.Motif.DOTS to R.string.motif_dots,
                        Look.Motif.NONE to R.string.motif_none), motif, enabled) { Look.setMotif(it) }
                }
            }
            // Message et photo : l'écriture du texte et l'image ronde.
            if (idle != Look.Idle.CLASSIC) item {
                val script by Look.script.collectAsState()
                val emblem by Look.emblem.collectAsState()
                Column(dim, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceRow(R.string.idle_script, listOf(Look.Script.POSTER to R.string.script_poster, Look.Script.ELEGANT to R.string.script_elegant,
                        Look.Script.HANDWRITTEN to R.string.script_hand), script, enabled) { Look.setScript(it) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(enabled = enabled, onClick = { pickEmblem.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                            Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(Buttons.icon))
                            Spacer(Modifier.width(Buttons.iconGap))
                            Text(stringResource(if (emblem == null) R.string.emblem_add else R.string.emblem_change))
                        }
                        if (emblem != null) TextButton(enabled = enabled,
                            onClick = { scope.launch { withContext(Dispatchers.IO) { Look.setEmblem(null) } } }) { Text(stringResource(R.string.emblem_remove)) }
                    }
                }
            }
            if (idle == Look.Idle.PHOTO) item {
                Row(dim, verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = enabled && !busyPhotos,
                        onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(Buttons.icon))
                        Spacer(Modifier.width(Buttons.iconGap))
                        Text(stringResource(R.string.style_photo_one))
                    }
                    Spacer(Modifier.width(12.dp))
                    if (idlePhoto != null && Look.idleOriginal().exists()) TextButton(enabled = enabled && !busyPhotos, onClick = { cropping = true }) {
                        Text(stringResource(R.string.style_photo_recrop))
                    }
                }
            }
            item {
                // Le texte s'enregistre à la frappe ; l'aperçu suit.
                var text by remember { mutableStateOf(message) }
                LaunchedEffect(text) { kotlinx.coroutines.delay(400); if (text != Look.message.value) Look.setMessage(text) }
                OutlinedTextField(text, { text = it.take(60) }, dim.fillMaxWidth(), enabled = enabled, singleLine = true,
                    label = { Text(stringResource(R.string.style_message)) },
                    placeholder = { Text(stringResource(CoreR.string.style_message_hint)) })
            }
            if (idle != Look.Idle.CLASSIC) item {
                val sub by Look.subline.collectAsState()
                var text by remember { mutableStateOf(sub) }
                LaunchedEffect(text) { kotlinx.coroutines.delay(400); if (text != Look.subline.value) Look.setSubline(text) }
                OutlinedTextField(text, { text = it.take(40) }, dim.fillMaxWidth(), enabled = enabled, singleLine = true,
                    label = { Text(stringResource(R.string.style_subline)) },
                    placeholder = { Text(stringResource(R.string.style_subline_hint)) })
            }
            item {
                val tv by TvCast.state.collectAsState()
                OutlinedButton(enabled = tv.renderer != null && !tv.active, onClick = { TvCast.previewIdle() }) {
                    Icon(Icons.Rounded.Tv, null, Modifier.size(Buttons.icon))
                    Spacer(Modifier.width(Buttons.iconGap))
                    Text(stringResource(R.string.style_show_tv))
                }
            }

            // ---------------------------------------------------------------- icône
            item { Section(stringResource(R.string.style_icon), enabled) }
            item {
                Row(dim, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Look.Icon.entries.forEach { i ->
                        val bg = when (i) {
                            Look.Icon.NIGHT -> Color(0xFF14161F); Look.Icon.OCEAN -> Color(0xFF0B2A3A)
                            Look.Icon.PLUM -> Color(0xFF2A1035); Look.Icon.FOREST -> Color(0xFF0F2A1E); Look.Icon.BLACK -> Color.Black
                        }
                        val on = i == icon
                        Box(
                            Modifier.size(52.dp).clip(RoundedCornerShape(Radius.card)).background(bg)
                                .border(BorderStroke(if (on) 3.dp else 1.dp,
                                    if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(Radius.card))
                                .clickable(enabled = enabled, role = Role.RadioButton) { if (!on) Look.setIcon(i) }
                                .semantics { contentDescription = i.name.lowercase() },
                            contentAlignment = Alignment.Center,
                        ) { Icon(painterResource(CoreR.drawable.ic_logo), null, Modifier.size(30.dp), tint = AppColors.amber) }
                    }
                }
            }
            item {
                Text(stringResource(R.string.style_icon_note), dim, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
    }
}

@Composable
private fun Section(title: String, enabled: Boolean) {
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        if (!enabled) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.Lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Une rangée de choix : un petit titre, puis des puces (une seule cochée). */
@Composable
private fun <T> ChoiceRow(title: Int, options: List<Pair<T, Int>>, selected: T, enabled: Boolean, onPick: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Gaps.chip)) {
            options.forEach { (v, label) ->
                FilterChip(selected = selected == v, enabled = enabled, onClick = { onPick(v) }, label = { Text(stringResource(label)) })
            }
        }
    }
}

private fun themeLabel(t: Look.Theme) = when (t) {
    Look.Theme.APP -> R.string.theme_app
    Look.Theme.SUNSET -> R.string.theme_sunset
    Look.Theme.OCEAN -> R.string.theme_ocean
    Look.Theme.FOREST -> R.string.theme_forest
    Look.Theme.NIGHT -> R.string.theme_night
    Look.Theme.EMBER -> R.string.theme_ember
    Look.Theme.SILVER -> R.string.theme_silver
}
