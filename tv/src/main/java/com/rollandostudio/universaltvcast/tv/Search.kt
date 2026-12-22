package com.rollandostudio.universaltvcast.tv

import androidx.compose.runtime.setValue
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.data.Browse
import com.rollandostudio.universaltvcast.data.BrowsePrefs
import com.rollandostudio.universaltvcast.data.HomeFeed
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Presence
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.ui.Labels
import com.rollandostudio.universaltvcast.util.Text as TextUtil

/**
 * Rechercher, sur la télé : les films et séries de toutes les sources (vidéothèque du réseau, films libres, services),
 * comme l'onglet du téléphone. Sans texte : tout parcourir, trié (par source, ajout, nom, année, note), par genre,
 * films ou séries, sans le déjà vu, ou au hasard. Avec un texte : ce qui y répond, avec les mêmes réglages.
 * OK sur une affiche ouvre sa fiche.
 */
@Composable
fun SearchScreen() {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    // Tri, sens et « masquer les vus » : retenus, mêmes réglages et mêmes règles que le téléphone (Browse).
    val prefs = remember { BrowsePrefs(ctx) }
    var settings by remember { mutableStateOf(prefs.load()) }
    fun change(s: Browse.Settings) { settings = s; prefs.save(s) }
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf<Xtream.Kind?>(null) }
    var genre by rememberSaveable { mutableStateOf<String?>(null) }

    val iptvLists by com.rollandostudio.universaltvcast.data.IptvStore.lists.collectAsState()
    val freeFilms by Xtream.freeOn.collectAsState()
    val kid = kidProfile()
    val profile by com.rollandostudio.universaltvcast.data.Profiles.current.collectAsState()
    val accounts = remember(iptvLists, freeFilms, kid) { if (kid) emptyList() else Xtream.accounts(iptvLists, freeFilms) }
    val vod by produceState(HomeFeed.VodData.EMPTY, accounts) { value = if (accounts.isEmpty()) HomeFeed.VodData.EMPTY else HomeFeed.vod(accounts) }
    val libItems by Presence.here.collectAsState()
    val libRoots by Videotheque.roots.collectAsState()
    val watched by LanStore.watched.collectAsState()
    val q = remember(query) { TextUtil.fold(query.trim()) }
    val lib = remember(libItems, libRoots, q, profile) {
        (if (q.length >= 2) Videotheque.search(query, libItems, libRoots) else Videotheque.browse(libItems, libRoots)).map { HomeFeed.Lib(it) }
    }
    val everything = remember(lib, vod, q) {
        lib + (vod.movies + vod.series).filter { q.length < 2 || TextUtil.fold(it.title).contains(q) }
    }
    val all = remember(everything, kind) { Browse.ofKind(everything, kind) }
    val gName: (String) -> String = remember(ctx) { { code: String -> Labels.genre(ctx, code) } }
    val genres = remember(all) { HomeFeed.genreList(all, gName) }
    val shown = remember(all, genre, settings, watched) { Browse.browse(all, genre, settings, watched, gName) }
    val sort = settings.sort
    val desc = settings.desc
    val badge: (HomeFeed.Item) -> String? = { i ->
        Browse.badge(i, sort)?.let { b -> b.year?.toString() ?: b.rating?.let { Labels.rating(it) } }
    }
    val open = { i: HomeFeed.Item -> TvNav.go(Screen.Detail(i, Screen.Search)) }

    // La sélection arrive sur « Trier » (pas sur la recherche : le clavier ne s'ouvre que si on la choisit).
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(150); runCatching { first.requestFocus() } }
    val keyboard = LocalSoftwareKeyboardController.current
    // Dire ce qu'on cherche : la reconnaissance vocale de la télé (Google), si elle en a une.
    val speech = remember { Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM) }
    val canSpeak = remember { speech.resolveActivity(ctx.packageManager) != null }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { query = it }
    }
    Column(Modifier.fillMaxSize().padding(top = TvDims.top)) {
        Row(Modifier.padding(start = TvDims.edge, end = TvDims.edge), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.tab_search), style = MaterialTheme.typography.displaySmall)
            // Le champ est un bouton : passer dessus n'ouvre pas le clavier, OK l'ouvre ; « Rechercher » ou Retour le referme.
            var editing by remember { mutableStateOf(false) }
            val field = remember { FocusRequester() }
            val box = remember { FocusRequester() }
            var refocus by remember { mutableStateOf(false) }  // après « Rechercher », la sélection revient sur le champ
            var had by remember { mutableStateOf(false) }  // le champ a eu le focus : le perdre le referme
            if (editing) {
                LaunchedEffect(Unit) { runCatching { field.requestFocus() }; keyboard?.show() }
                OutlinedTextField(query, { query = it }, singleLine = true,
                    modifier = Modifier.width(460.dp).focusRequester(field).onFocusChanged { if (it.isFocused) had = true else if (had) { had = false; editing = false } },
                    placeholder = { Text(stringResource(R.string.search_hint)) }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    shape = RoundedCornerShape(28.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); had = false; refocus = true; editing = false }))
            } else {
                LaunchedEffect(Unit) { if (refocus) { refocus = false; runCatching { box.requestFocus() } } }
                Row(Modifier.width(460.dp).height(56.dp).focusRequester(box).tvSelectable(corner = 28.dp, scale = TvDims.scaleWide) { editing = true }
                    .clip(RoundedCornerShape(28.dp)).border(1.dp, c.outline, RoundedCornerShape(28.dp)).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Search, null, tint = c.onSurfaceVariant)
                    Text(query.ifEmpty { stringResource(R.string.search_hint) }, color = if (query.isEmpty()) c.onSurfaceVariant else c.onSurface,
                        style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                }
            }
            if (canSpeak) Pill(Icons.Rounded.Mic, stringResource(R.string.tv_voice)) { runCatching { listen.launch(speech) } }
        }
        // Les réglages, en une rangée (flèches comme dans un dossier du téléphone : ↓ croissant, ↑ décroissant) : trier, masquer les vus, au hasard, films ou séries, puis les genres.
        LazyRow(contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 20.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            item {
                Box {
                    var menu by remember { mutableStateOf(false) }
                    val names = mapOf("source" to R.string.search_sort_source, "recent" to R.string.lan_sort_recent, "name" to R.string.lan_sort_name,
                        "year" to R.string.lan_sort_year, "rating" to R.string.lan_sort_rating)
                    val labels = Browse.SORTS.associateWith { names.getValue(it) }
                    Pill(Icons.AutoMirrored.Rounded.Sort, stringResource(R.string.lan_sort) + " : " + stringResource(labels.getValue(sort)) +
                        (if (sort == "source") "" else if (desc) " ↑" else " ↓"), Modifier.focusRequester(first), on = sort != "source") { menu = true }
                    DropdownMenu(menu, onDismissRequest = { menu = false }, shape = RoundedCornerShape(16.dp)) {
                        labels.forEach { (key, label) ->
                            DropdownMenuItem(
                                text = { Text(stringResource(label) + if (sort == key && key != "source") (if (desc) "  ↑" else "  ↓") else "") },
                                leadingIcon = { if (sort == key) Icon(Icons.Rounded.Check, null, tint = c.primary) else Spacer(Modifier.size(24.dp)) },
                                onClick = {
                                    // Retoucher le tri choisi en inverse le sens ; un nouveau tri part dans son sens naturel.
                                    change(settings.pick(key))
                                    menu = false
                                })
                        }
                    }
                }
            }
            item {
                Pill(if (settings.hideWatched) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, stringResource(R.string.lan_hide_watched),
                    on = settings.hideWatched) { change(settings.toggleHideWatched()) }
            }
            if (shown.size >= 2) item {
                Pill(Icons.Rounded.Casino, stringResource(R.string.lan_random)) {
                    Browse.random(shown, watched)?.let(open)
                }
            }
            item { Divider() }
            item { Pill(null, stringResource(R.string.xtream_all), on = kind == null) { kind = null } }
            item { Pill(Icons.Rounded.Movie, stringResource(R.string.fav_icon_movie), on = kind == Xtream.Kind.MOVIES) { kind = if (kind == Xtream.Kind.MOVIES) null else Xtream.Kind.MOVIES } }
            if (everything.any { it.isSeries }) item {
                Pill(Icons.Rounded.VideoLibrary, stringResource(R.string.fav_icon_series), on = kind == Xtream.Kind.SERIES) { kind = if (kind == Xtream.Kind.SERIES) null else Xtream.Kind.SERIES }
            }
            if (genres.size >= 2) {
                item { Divider() }
                items(genres) { g -> Pill(null, g, on = genre == g) { genre = if (genre == g) null else g } }
            }
        }
        if (shown.isEmpty()) {
            Text(stringResource(if (everything.isEmpty() && q.length < 2) R.string.tv_empty_body else R.string.search_none),
                style = MaterialTheme.typography.titleMedium, color = c.onSurfaceVariant, modifier = Modifier.padding(start = TvDims.edge, top = 24.dp, end = TvDims.textEnd))
            return@Column
        }
        LazyVerticalGrid(
            columns = GridCells.FixedSize(TvDims.posterW),
            contentPadding = PaddingValues(start = TvDims.edge, end = TvDims.edge, top = 16.dp, bottom = TvDims.bottom),
            horizontalArrangement = Arrangement.spacedBy(TvDims.gap), verticalArrangement = Arrangement.spacedBy(TvDims.gridRowGap),
        ) {
            fun cards(list: List<HomeFeed.Item>) = items(list.size, key = { list[it].key }) { k ->
                val it0 = list[k]
                Box(contentAlignment = Alignment.Center) { PosterCard(it0.poster, it0.title, badge = badge(it0), onFocus = {}) { open(it0) } }
            }
            if (sort == "source") {
                // Par source : « Mes vidéos », « Films libres », « Mes services », chacun sous son titre.
                Browse.groupBySource(shown).forEach { (g, list) ->
                    val t = when (g) { Browse.Source.VIDEOS -> R.string.sources_videos; Browse.Source.FREE -> R.string.free_title; Browse.Source.SERVICES -> R.string.search_src_services; Browse.Source.OPEN -> R.string.search_src_open }
                    item(key = "h$g", span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(t), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 6.dp))
                    }
                    cards(list)
                }
            } else cards(shown)
        }
    }
}

@Composable
private fun Divider() = Box(Modifier.width(1.dp).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))

