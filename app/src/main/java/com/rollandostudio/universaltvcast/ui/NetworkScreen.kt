package com.rollandostudio.universaltvcast.ui

import com.rollandostudio.universaltvcast.lan.LanBrowser
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanEntry
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.MediaServers
import com.rollandostudio.universaltvcast.lan.Smb
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.pc.Pc
import com.rollandostudio.universaltvcast.pc.PcError
import com.rollandostudio.universaltvcast.util.Text.fold
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Un dossier ouvert : l'appareil, l'endroit (identifiant DLNA ou chemin du partage) et son nom affiché. */
private data class Place(val device: LanDevice, val ref: String?, val title: String)

/**
 * « Réseau » : les ordinateurs, NAS et serveurs multimédias de la maison. On les trouve tout seuls, on parcourt
 * leurs dossiers et on envoie une vidéo à la télé d'un appui. Les appareils déjà ouverts sont retenus.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NetworkScreen(onClose: () -> Unit, start: LanStore.Folder? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = MaterialTheme.colorScheme
    val devices = remember { mutableStateListOf<LanDevice>() }
    var scanning by remember { mutableStateOf(true) }
    var scanTick by remember { mutableStateOf(0) }
    val path = remember { mutableStateListOf<Place>() }
    var entries by remember { mutableStateOf<List<LanEntry>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var loginFor by remember { mutableStateOf<LanDevice?>(null) }
    var adding by remember { mutableStateOf(false) }
    var savedKeys by remember { mutableStateOf(LanStore.all().map { it.key }.toSet()) }
    val errFolder = stringResource(R.string.net_error)
    var linkFor by remember { mutableStateOf<PcToLink?>(null) }
    val pcs by Pc.found.collectAsState()
    val pcStatus by Pc.status.collectAsState()
    val pcChanges by Pc.changes.collectAsState()

    fun addDevice(d: LanDevice) {
        val i = devices.indexOfFirst { it.kind == d.kind && it.host == d.host && (it.port == d.port || d.kind == LanDevice.Kind.MEDIA_SERVER) }
        if (i >= 0) {
            // Le nom donné par l'appareil remplace l'adresse affichée en attendant.
            if (devices[i].name == devices[i].host || devices[i].controlUrl == null) devices[i] = d.copy(name = if (d.name == d.host) devices[i].name else d.name)
        } else devices += d
    }

    // Appareils retenus d'abord (affichés tout de suite), puis recherche sur le réseau.
    LaunchedEffect(scanTick) {
        LanStore.all().forEach { s ->
            if (devices.none { it.kind == s.kind && it.host == s.host }) devices += LanDevice(s.kind, s.name, s.host, s.port, location = s.location, share = s.share)
        }
        scanning = true
        withContext(Dispatchers.IO) {
            val a = launch { runCatching { MediaServers.discover(ctx) { d -> scope.launch { addDevice(d) } } } }
            val b = launch { runCatching { Smb.discover { d -> scope.launch { addDevice(d) } } } }
            // Serveurs retenus qui n'ont pas répondu à la recherche : on les interroge directement.
            LanStore.all().filter { it.kind == LanDevice.Kind.MEDIA_SERVER }.forEach { s ->
                launch {
                    MediaServers.find(s.location, s.host, s.port)?.let { d -> scope.launch { addDevice(d) } }
                }
            }
            a.join(); b.join()
        }
        scanning = false
    }

    // Ordinateurs avec le programme Tivicast : ils s'annoncent eux-mêmes.
    LaunchedEffect(pcs) { pcs.forEach { addDevice(LanDevice(LanDevice.Kind.PC, it.name, it.id)) } }

    fun askLink(d: LanDevice) {
        val f = Pc.found.value.firstOrNull { it.id == d.host }
        if (f != null) linkFor = PcToLink(d.name, found = f) else error = ctx.getString(R.string.pc_err_off)
    }

    fun open(place: Place) {
        loading = true; error = null; entries = null
        scope.launch {
            val d = place.device
            // Photos écartées sauf les affiches ; appareil ouvert avec succès : retenu pour la prochaine fois.
            val r = runCatching { LanBrowser.list(d, place.ref) }
            loading = false
            r.onFailure { android.util.Log.i("TvCastLan", "dossier illisible (${d.kind} ${d.address} ${place.ref}) : $it", it) }
            r.onSuccess {
                entries = it
                if (place.ref == null) savedKeys = LanStore.all().map { s -> s.key }.toSet()
            }.onFailure { e ->
                if (e is PcError && e.needsLink && Pc.found.value.any { it.id == d.host }) { if (path.lastOrNull() == place) path.removeAt(path.lastIndex); askLink(d) }
                else if (e is PcError) error = ctx.getString(Pc.message(e), e.code)
                else if (e is Smb.NeedLogin) { loginFor = d; if (path.lastOrNull() == place) path.removeAt(path.lastIndex) }
                else error = if (d.kind == LanDevice.Kind.SHARE) smbErrorText(ctx, d, e) else errFolder
            }
        }
    }

    fun go(place: Place) { path += place; open(place) }
    // Le contenu d'un PC vient de changer : le dossier ouvert suit, sans clignoter.
    LaunchedEffect(pcChanges) {
        val p = path.lastOrNull()?.takeIf { it.device.kind == LanDevice.Kind.PC && entries != null } ?: return@LaunchedEffect
        runCatching { LanBrowser.list(p.device, p.ref) }.onSuccess { if (path.lastOrNull() == p) entries = it }
    }
    // Ouvert depuis un dossier favori de l'accueil : directement dedans (« retour » mène à la liste des appareils).
    LaunchedEffect(start) { start?.let { go(Place(it.device(), it.ref.ifEmpty { null }, it.title)) } }
    val favs by LanStore.folders.collectAsState()
    val libRoots by Videotheque.roots.collectAsState()
    var sort by remember { mutableStateOf(LanStore.sort) }
    var sortDesc by remember { mutableStateOf(LanStore.sortDesc) }
    var hideWatched by remember { mutableStateOf(LanStore.hideWatched) }
    var showDetails by remember { mutableStateOf(LanStore.showDetails) }
    var styleKey by remember { mutableStateOf<String?>(null) }
    fun up() {
        path.removeAt(path.lastIndex)
        if (path.isEmpty()) { entries = null; error = null; loading = false } else open(path.last())
    }

    fun play(e: LanEntry, all: List<LanEntry>, infos: Map<String, Catalog.Info> = emptyMap()) {
        val d = e.device ?: return
        when (e.kind) {
            LanEntry.Kind.PHOTO -> {
                // Photos du dossier en album, à partir de celle touchée.
                val photos = all.filter { it.kind == LanEntry.Kind.PHOTO }
                val i = photos.indexOf(e).coerceAtLeast(0)
                TvCast.openPhotos((photos.drop(i) + photos.take(i)).map { Smb.contentUri(d, it.ref) })
            }
            // Toutes les vidéos du dossier sont retenues dans l'ordre : « Épisode suivant » et « Reprendre » les
            // rouvrent sans repasser par le dossier.
            LanEntry.Kind.VIDEO -> TvCast.open(LanBrowser.playlist(all, d, infos, e).first)
            else -> {
                val m = if (d.kind == LanDevice.Kind.MEDIA_SERVER) Media(url = e.ref, title = e.name, mime = e.mime, posterUrl = e.thumb)
                else Media(url = LanBrowser.playUrl(e, d), title = e.name, mime = e.mime, fileName = e.name)
                LanStore.remember(m, d)
                TvCast.open(m)
            }
        }
        Nav.tab.value = Tab.PLAYER
        onClose()
    }

    // Arrivé par un favori de l'accueil : revenir au premier niveau ramène à l'accueil, d'où l'on vient.
    fun back() { if (path.isEmpty() || (start != null && path.size <= 1)) onClose() else up() }
    BackHandler { back() }

    Surface(Modifier.fillMaxSize(), color = c.background, contentColor = c.onBackground) {
    Box(Modifier.fillMaxSize()) {
        Ambient(null)
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            ScreenHeader(path.lastOrNull()?.title ?: stringResource(R.string.home_network), onBack = { back() }, below = if (path.isEmpty()) null else ({
                Breadcrumb(path) { i ->
                    // i = -1 : la racine de l'appareil (quand on est arrivé directement dans un dossier favori).
                    if (i < 0) { val d = path.first().device; path.clear(); go(Place(d, null, d.name)) }
                    else { while (path.size > i + 1) path.removeAt(path.lastIndex); open(path.last()) }
                }
            })) {
                // ★ : le dossier ouvert ressort dans « Mes favoris » sur l'accueil.
                // Tri et « masquer les vus », quand le dossier contient des vidéos.
                if (entries.orEmpty().any { it.kind == LanEntry.Kind.VIDEO }) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, stringResource(R.string.lan_sort)) }
                        DropdownMenu(menu, onDismissRequest = { menu = false }, shape = MenuShape) {
                            // Comme l'explorateur de Windows : un tri, et sa flèche (↓ croissant, ↑ décroissant) ;
                            // retoucher le tri choisi inverse le sens. Un nouveau tri part dans son sens naturel
                            // (nom de A à Z ; ajout, année et note : les plus récents ou les mieux notés d'abord).
                            listOf("name" to R.string.lan_sort_name, "recent" to R.string.lan_sort_recent,
                                "year" to R.string.lan_sort_year, "rating" to R.string.lan_sort_rating).forEach { (k, label) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(label)) },
                                    leadingIcon = { if (sort == k) Icon(Icons.Rounded.Check, null) else Spacer(Modifier.size(24.dp)) },
                                    trailingIcon = {
                                        if (sort == k) Icon(if (sortDesc) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                                            stringResource(if (sortDesc) R.string.lan_sort_desc else R.string.lan_sort_asc), tint = c.primary)
                                    },
                                    onClick = {
                                        if (sort == k) sortDesc = !sortDesc else { sort = k; sortDesc = k != "name" }
                                        LanStore.sort = sort; LanStore.sortDesc = sortDesc
                                    },
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.lan_hide_watched)) },
                                leadingIcon = { Checkbox(hideWatched, null) },
                                onClick = { hideWatched = !hideWatched; LanStore.hideWatched = hideWatched; menu = false },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.lan_show_details)) },
                                leadingIcon = { Checkbox(showDetails, null) },
                                onClick = { showDetails = !showDetails; LanStore.showDetails = showDetails; menu = false },
                            )
                        }
                    }
                }
                styleKey?.let { k -> LanStore.folders.value.firstOrNull { it.key == k } }?.let { f ->
                    FolderStyleDialog(f, justAdded = true) { styleKey = null }
                }
                // Maison : ce dossier (ou tout l'appareil) remplit l'accueil de ses films et séries (vidéothèque).
                path.lastOrNull()?.let { p ->
                    val homeOn = libRoots.any { it.key == "${p.device.kind.name}:${p.device.host}:${p.device.port}:${p.ref.orEmpty()}" }
                    IconButton(onClick = {
                        Videotheque.toggle(p.device, p.ref, p.title)
                        android.widget.Toast.makeText(ctx, if (homeOn) R.string.lib_off_home else R.string.lib_on_home, android.widget.Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(if (homeOn) Icons.Rounded.Home else Icons.Outlined.Home,
                            stringResource(if (homeOn) R.string.lib_remove_home else R.string.lib_show_on_home),
                            tint = if (homeOn) c.primary else c.onSurface)
                    }
                }
                // L'appareil entier (racine) peut aussi être mis en favori.
                path.lastOrNull()?.let { p ->
                    val ref = p.ref.orEmpty()
                    val on = favs.any { it.kind == p.device.kind && it.host == p.device.host && it.port == p.device.port && it.ref == ref }
                    IconButton(onClick = {
                        LanStore.toggleFolder(p.device, ref, p.title)
                        // Juste ajouté : on propose de le personnaliser (nom, icône, couleur), sans obligation.
                        if (!on) styleKey = LanStore.folders.value.lastOrNull()?.key
                    }) {
                        Icon(if (on) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            stringResource(if (on) R.string.cd_bookmark_remove else R.string.cd_bookmark_add),
                            tint = if (on) c.primary else c.onSurface)
                    }
                }
                if (path.isEmpty() && !scanning) IconButton(onClick = { scanTick++ }) {
                    Icon(Icons.Rounded.Refresh, stringResource(R.string.tv_search_again))
                }
            }

            if (path.isEmpty()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Même titre de rubrique que l'accueil.
                            SectionTitle(stringResource(R.string.net_found), Modifier.weight(1f), inset = 0.dp)
                            if (scanning) {
                                InlineSpinner()
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.net_searching), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                            }
                        }
                    }
                    items(devices.sortedWith(compareBy<LanDevice> { "${it.kind.name}:${it.host}:${it.port}" !in savedKeys }.thenBy { it.name.lowercase() }),
                        key = { it.kind.name + it.host + it.port }) { d ->
                        var menu by remember { mutableStateOf(false) }
                        val saved = "${d.kind.name}:${d.host}:${d.port}" in savedKeys
                        Box {
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.card)).background(c.surfaceContainerHigh)
                                .combinedClickable(onLongClick = { if (saved) menu = true }) {
                                    if (d.kind == LanDevice.Kind.PC && !saved) askLink(d) else go(Place(d, null, d.name))
                                }
                                .padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                IconBadge(if (d.kind == LanDevice.Kind.MEDIA_SERVER) Icons.Rounded.Dns else Icons.Rounded.Computer)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(d.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(if (d.kind == LanDevice.Kind.PC) stringResource(R.string.pc_app) + " · " + stringResource(when {
                                        !saved || pcStatus[d.host] == Pc.Status.REMOVED -> R.string.pc_to_link
                                        pcStatus[d.host] == Pc.Status.ONLINE -> R.string.pc_online
                                        pcStatus[d.host] == Pc.Status.PAUSED -> R.string.pc_paused
                                        pcStatus[d.host] == Pc.Status.OFFLINE -> R.string.pc_off
                                        else -> R.string.pc_connecting
                                    }) else stringResource(if (d.kind == LanDevice.Kind.MEDIA_SERVER) R.string.net_media_server else R.string.net_shared_folders) +
                                        " · " + (d.model ?: d.address), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            DropdownMenu(menu, onDismissRequest = { menu = false }, shape = MenuShape) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.net_forget)) }, onClick = {
                                    menu = false
                                    if (d.kind == LanDevice.Kind.PC) {
                                        Pc.forget(d.host)
                                        com.rollandostudio.universaltvcast.link.PhoneLink.syncAll()
                                        if (pcs.none { it.id == d.host }) devices.remove(d)
                                    } else {
                                        LanStore.forget("${d.kind.name}:${d.host}:${d.port}")
                                        Smb.closeAll()
                                    }
                                    savedKeys = LanStore.all().map { it.key }.toSet()
                                })
                            }
                        }
                    }
                    error?.let { item { Text(it, color = c.error, modifier = Modifier.padding(vertical = 8.dp)) } }
                    if (devices.isEmpty() && !scanning) item {
                        Text(stringResource(R.string.net_none), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp))
                    }
                    item {
                        TextButton(onClick = { adding = true }) {
                            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.net_add))
                        }
                    }
                    if (devices.none { it.kind == LanDevice.Kind.PC }) item { ComputerAppCard() }
                    item { ShareHelp(startOpen = devices.isEmpty() && !scanning) }
                }
            } else {
                when {
                    loading -> LoadingBlock()
                    error != null -> Text(error!!, color = c.error, modifier = Modifier.padding(16.dp))
                    entries?.isEmpty() == true -> Text(stringResource(R.string.net_empty_folder), color = c.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                    else -> Column {
                    // Dossier bien rempli : une recherche en pilule (comme l'écran Chaînes et l'onglet Rechercher).
                    // Les images restent (ce sont les affiches des films trouvés).
                    var query by remember(path.size, path.lastOrNull()?.ref) { mutableStateOf("") }
                    val all = entries.orEmpty()
                    if (all.count { it.kind != LanEntry.Kind.PHOTO } > 12) SearchPill(query, { query = it }, R.string.xtream_search)
                    val q = fold(query.trim())
                    val shownEntries = remember(all, q) {
                        if (q.isEmpty()) all else all.filter { e -> e.kind == LanEntry.Kind.PHOTO ||
                            fold(e.name)
                                .replace(Regex("[._]+"), " ").contains(q) }
                    }
                    LanFolderView(
                        entries = shownEntries,
                        parents = path.map { it.title },
                        sort = sort, sortDesc = sortDesc, hideWatched = hideWatched, showDetails = showDetails,
                        onFolder = { f -> go(Place(f.device!!, f.ref, f.name)) },
                        onPlay = { e, all, infos -> play(e, all, infos) },
                        // Contenu d'un sous-dossier (les saisons d'une série, montrées dépliables).
                        load = { f -> LanBrowser.children(f) },
                    )
                    }
                }
            }
        }
    }
    }

    loginFor?.let { d ->
        LoginDialog(d, onDismiss = { loginFor = null }) {
            loginFor = null
            savedKeys = LanStore.all().map { it.key }.toSet()
            go(Place(d, null, d.name))
        }
    }
    linkFor?.let { pc ->
        PcLinkDialog(pc, onDismiss = { linkFor = null }) { d ->
            linkFor = null
            savedKeys = LanStore.all().map { it.key }.toSet()
            go(Place(d, null, d.name))
        }
    }
    if (adding) AddDialog(onDismiss = { adding = false }) { d ->
        adding = false
        if (d.kind == LanDevice.Kind.PC) {
            addDevice(d)
            if (LanStore.find(d.kind, d.host, d.port) == null) askLink(d) else go(Place(d, null, d.name))
            return@AddDialog
        }
        // Ajouté à la main : retenu tout de suite, même si l'identifiant reste à donner.
        val old = LanStore.find(d.kind, d.host, d.port)
        LanStore.save((old ?: LanStore.Saved(d.kind, d.name, d.host, d.port)).copy(location = d.location ?: old?.location, share = d.share ?: old?.share))
        savedKeys = LanStore.all().map { it.key }.toSet()
        devices.removeAll { it.kind == d.kind && it.host == d.host && it.port == d.port }
        devices += d.copy(share = d.share ?: old?.share)
        go(Place(devices.last(), null, d.name))
    }
}

/** Où l'on est : « NAS › Séries › Saison 1 », chaque étape touchable pour y remonter. */
@Composable
private fun Breadcrumb(path: List<Place>, onPick: (Int) -> Unit) {
    val c = MaterialTheme.colorScheme
    val steps = buildList {
        if (path.first().ref != null) add(-1 to path.first().device.name)
        path.forEachIndexed { i, p -> add(i to p.title) }
    }
    if (steps.size < 2) return
    Row(Modifier.horizontalScroll(rememberScrollState(Int.MAX_VALUE)),
        verticalAlignment = Alignment.CenterVertically) {
        steps.forEachIndexed { n, (i, title) ->
            val last = n == steps.lastIndex
            Text(title, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                color = if (last) c.onSurfaceVariant else c.primary,
                modifier = if (last) Modifier else Modifier.clip(RoundedCornerShape(6.dp)).clickable { onPick(i) }.padding(vertical = 2.dp, horizontal = 2.dp))
            if (!last) Text(" › ", style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
    }
}

@Composable
internal fun EntryRow(e: LanEntry, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.row)).clickable(onClick = onClick).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val icon: ImageVector = when {
            e.folder -> Icons.Rounded.Folder
            e.kind == LanEntry.Kind.AUDIO -> Icons.Rounded.MusicNote
            e.kind == LanEntry.Kind.PHOTO -> Icons.Rounded.Image
            else -> Icons.Rounded.Movie
        }
        Box(Modifier.size(width = 64.dp, height = 40.dp).clip(RoundedCornerShape(Radius.badge)).background(c.surfaceContainerHigh),
            contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = if (e.folder) c.primary else c.onSurfaceVariant)
            if (e.thumb != null) RemoteImage(e.thumb, Modifier.fillMaxSize(), maxSide = 256)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val info = listOfNotNull(e.duration?.let { runtimeLabel(it) }, e.size?.takeIf { it > 0 }?.let { sizeLabel(it) })
            if (info.isNotEmpty()) Text(info.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
    }
}
