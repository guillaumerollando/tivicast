package com.rollandostudio.universaltvcast.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.data.Iptv
import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.OpenSources
import com.rollandostudio.universaltvcast.data.Recent
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.util.Text.fold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** La liste de chaînes gratuites proposée pour essayer sans rien chercher. */
val FREE_TV_LIST: String get() = freeChannelsList()

/**
 * Chaînes gratuites du pays du téléphone : nos listes (dépôt public tivicast-chaines), refaites chaque nuit par GitHub à
 * partir d'iptv-org et d'annuaires nationaux, sans les chaînes payantes connues. Sans pays connu : par langue.
 * L'appli, elle, ne filtre jamais rien : une liste collée par l'utilisateur donne toutes ses chaînes.
 */
fun freeChannelsList(locale: java.util.Locale = java.util.Locale.getDefault()): String = freeList("https://guillaumerollando.github.io/tivicast-chaines", locale)

private fun freeList(base: String, locale: java.util.Locale): String {
    val cc = locale.country.lowercase().let { if (it == "gb") "uk" else it }
    if (cc.length == 2) return "$base/countries/$cc.m3u"
    val lang = runCatching { locale.isO3Language }.getOrNull()?.takeIf { it.length == 3 } ?: "eng"
    return "$base/languages/$lang.m3u"
}

/** Vrai si la liste gratuite est déjà là, ou celle d'iptv-org qu'on proposait avant (gardée telle quelle). */
internal fun hasFreeList(lists: List<IptvStore.Playlist>): Boolean {
    val known = setOf(FREE_TV_LIST, freeList("https://iptv-org.github.io/iptv", java.util.Locale.getDefault()))
    return lists.any { it.source in known }
}

/** Nom d'une chaîne réduit à ses lettres et chiffres, sans accents ni majuscules (« France 2 » = « FRANCE2 »). */
internal fun channelKey(name: String) = IptvStore.channelKey(name)

/**
 * Les chaînes regardées (« Reprendre » des directs), dans l'ordre. La position de lecture, enregistrée toutes les
 * 15 s, n'y entre pas : la liste ne change que si une chaîne arrive ou change de place.
 */
@Composable
internal fun rememberLiveRecents(): List<Recent> {
    val recents by Library.recents.collectAsState()
    val live = recents.filter { it.live }.map { it.copy(time = 0L, pos = 0.0, dur = 0.0, done = false) }
    return remember(live) { live }
}

/**
 * Toutes les chaînes, quelle que soit la liste d'où elles viennent, plus celles regardées par leur lien.
 * Null tant que les listes se lisent.
 */
@Composable
fun rememberAllChannels(tick: Int = 0): List<Iptv.Channel>? {
    val lists by IptvStore.lists.collectAsState()
    val live = rememberLiveRecents()
    // La fusion commune ([IptvStore.channelsWith]), hors du fil principal ; les favoris sont montrés à part, et les
    // chaînes cachées restent dans la liste (l'écran les écarte, et les montre dans « Chaînes cachées »).
    val all by produceState<List<Iptv.Channel>?>(null, lists, tick, live) {
        value = IptvStore.channelsWith(favs = emptyList(), recents = live, hidden = emptySet())
    }
    return all
}

/** Les chaînes : toutes ensemble, une recherche, une mosaïque. Les listes et les chaînes masquées se gèrent dans ⋮. */
@Composable
fun IptvScreen(onClose: () -> Unit, startWith: String? = null) {
    BackHandler(onBack = onClose)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lists by IptvStore.lists.collectAsState()
    val hidden by IptvStore.hidden.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var showLists by remember { mutableStateOf(false) }
    var showHidden by remember { mutableStateOf(false) }
    var guideFor by remember { mutableStateOf<IptvStore.Playlist?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val errNotList = stringResource(R.string.iptv_err_not_list)
    val errLoad = stringResource(R.string.iptv_err_load)
    val all = rememberAllChannels(refreshTick)
    val freeOn by Xtream.freeOn.collectAsState()
    // Des films ou des séries en plus des chaînes (abonnement, Films libres) : c'est l'écran des « Sources ».
    val vodHere = freeOn || lists.any { Xtream.accountOf(it.source) != null }
    val myLists = if (vodHere) R.string.iptv_my_sources else R.string.iptv_my_lists

    fun import(source: String) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            runCatching { IptvStore.import(ctx, source) }
                .onSuccess {
                    adding = false; refreshTick++
                    // Un abonnement (films, séries) : la première fois, on dit où tout retrouver.
                    if (Xtream.accountOf(source) != null &&
                        OpenSources.firstAdd()) Nav.sourceAdded.value = true
                }
                .onFailure { error = if (it is IptvStore.NotAList) errNotList else errLoad }
            busy = false
        }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { import(it.toString()) }
    }
    // Les listes en ligne se remettent à jour toutes seules une fois par jour.
    LaunchedEffect(Unit) { IptvStore.refreshStale(ctx); refreshTick++ }
    val hiddenChannels = remember(all, hidden) { all.orEmpty().filter { it.url in hidden } }

    // Page de détail plein écran, au style de l'appli : son fond sombre et sa lueur verte en haut.
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
    Box(Modifier.fillMaxSize()) {
        Ambient(null)
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            // Catalogue libre seul (pas de liste de chaînes) : « Films et séries ».
            ScreenHeader(stringResource(if (vodHere) R.string.sources_title else R.string.home_channels), onBack = onClose) {
                if (lists.isNotEmpty() || freeOn) {
                    IconButton(onClick = { adding = true }) { Icon(Icons.Rounded.Add, stringResource(R.string.iptv_add)) }
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(myLists)) }
                        DropdownMenu(menu, onDismissRequest = { menu = false }, shape = MenuShape) {
                            DropdownMenuItem(text = { Text(stringResource(myLists)) }, onClick = { menu = false; showLists = true })
                            // Les sources ouvertes (Films libres, PeerTube, Internet Archive) se règlent ici aussi.
                            DropdownMenuItem(text = { Text(stringResource(R.string.sources_free_manage)) }, onClick = { menu = false; Nav.sources.value = true })
                            if (hiddenChannels.isNotEmpty()) DropdownMenuItem(
                                text = { Text(stringResource(R.string.iptv_hidden_title) + " (${hiddenChannels.size})") },
                                onClick = { menu = false; showHidden = true },
                            )
                        }
                    }
                }
            }
            if (busy) LoadingBlock(stringResource(R.string.iptv_loading))
            error?.let { EmptyText(it, error = true) }
            if (lists.isEmpty() && !freeOn) AddListPanel(busy, onImport = ::import, onPickFile = { pickFile.launch(arrayOf("*/*")) })
            else ChannelBrowser(all, onClose)
        }
    }
    }
    if (adding) AlertDialog(
        onDismissRequest = { adding = false },
        title = { Text(stringResource(R.string.iptv_add)) },
        text = { AddListPanel(busy, onImport = ::import, onPickFile = { pickFile.launch(arrayOf("*/*")) }, compact = true) },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { adding = false }) { Text(stringResource(R.string.action_cancel)) } },
    )
    // Mes listes : d'où viennent les chaînes ; mettre à jour, supprimer.
    if (showLists) AlertDialog(
        onDismissRequest = { showLists = false },
        title = { Text(stringResource(myLists)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (freeOn) item(key = "free") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.free_title), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.free_sub), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { Xtream.setFree(false) }) { Text(stringResource(R.string.iptv_remove)) }
                    }
                }
                items(lists, key = { it.id }) { p ->
                    var m by remember { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(pluralStringResource(R.plurals.iptv_count, p.count, p.count), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Box {
                            IconButton(onClick = { m = true }) { Icon(Icons.Rounded.MoreVert, p.name) }
                            DropdownMenu(m, onDismissRequest = { m = false }) {
                                if (p.isRemote) DropdownMenuItem(text = { Text(stringResource(R.string.iptv_update)) },
                                    onClick = { m = false; import(p.source) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.iptv_guide)) },
                                    onClick = { m = false; guideFor = p })
                                DropdownMenuItem(text = { Text(stringResource(R.string.iptv_remove)) },
                                    onClick = { m = false; IptvStore.remove(p.id); refreshTick++ })
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showLists = false; adding = true }) { Text(stringResource(R.string.iptv_add)) } },
        dismissButton = { TextButton(onClick = { showLists = false }) { Text(stringResource(R.string.action_close)) } },
    )
    // Chaînes masquées : les réafficher une par une, ou toutes.
    if (showHidden) AlertDialog(
        onDismissRequest = { showHidden = false },
        title = { Text(stringResource(R.string.iptv_hidden_title)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(hiddenChannels, key = { it.url }) { ch ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChannelLogo(ch.name, ch.logo, Modifier.size(width = 64.dp, height = 40.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(ch.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { IptvStore.unhide(ch.url) }) { Text(stringResource(R.string.iptv_unhide)) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { IptvStore.unhideAll(hiddenChannels.map { it.url }); showHidden = false }) {
                Text(stringResource(R.string.iptv_unhide_all))
            }
        },
        dismissButton = { TextButton(onClick = { showHidden = false }) { Text(stringResource(R.string.action_close)) } },
    )
    LaunchedEffect(hiddenChannels.isEmpty()) { if (hiddenChannels.isEmpty()) showHidden = false }
    // Adresse du guide des programmes d'une liste (facultative), pour les fournisseurs qui la donnent à part.
    guideFor?.let { p ->
        var url by remember(p.id) { mutableStateOf(p.guide.orEmpty()) }
        AlertDialog(
            onDismissRequest = { guideFor = null },
            title = { Text(stringResource(R.string.iptv_guide)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.iptv_guide_help), style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(
                        value = url, onValueChange = { url = it }, singleLine = true,
                        label = { Text(stringResource(R.string.iptv_guide_hint)) }, placeholder = { Text("https://…") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { IptvStore.setGuide(p.id, url); guideFor = null }) { Text(stringResource(R.string.action_save)) } },
            dismissButton = { TextButton(onClick = { guideFor = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun AddListPanel(busy: Boolean, onImport: (String) -> Unit, onPickFile: () -> Unit, compact: Boolean = false) {
    var url by rememberSaveable { mutableStateOf("") }
    val valid = url.trim().startsWith("http")
    Column(
        if (compact) Modifier else Modifier.verticalScroll(rememberScrollState()).padding(16.dp).navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!compact) Text(stringResource(R.string.iptv_intro), style = MaterialTheme.typography.bodyLarge)
        OutlinedTextField(
            value = url, onValueChange = { url = it }, singleLine = true,
            label = { Text(stringResource(R.string.iptv_url_hint)) },
            placeholder = { Text("https://…") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (valid) onImport(url.trim()) }),
            modifier = Modifier.fillMaxWidth(),
        )
        FilledTonalButton(onClick = { onImport(url.trim()) }, enabled = valid && !busy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.iptv_import))
        }
        OutlinedButton(onClick = onPickFile, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.FolderOpen, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.iptv_file))
        }
        // La liste gratuite : proposée tant qu'elle n'est pas importée.
        val lists by IptvStore.lists.collectAsState()
        if (!hasFreeList(lists)) {
            Card(
                onClick = { if (!busy) onImport(FREE_TV_LIST) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Public, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(stringResource(R.string.iptv_try_free), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.iptv_try_free_sub), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (!compact) Text(stringResource(R.string.iptv_note), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
