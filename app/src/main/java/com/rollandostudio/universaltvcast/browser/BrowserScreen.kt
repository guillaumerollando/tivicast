package com.rollandostudio.universaltvcast.browser

import android.net.Uri
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stream
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.data.BookmarkEvent
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.siteItems
import com.rollandostudio.universaltvcast.ui.AppSheet
import com.rollandostudio.universaltvcast.ui.AppSnackbar
import com.rollandostudio.universaltvcast.ui.BigButton
import com.rollandostudio.universaltvcast.ui.ButtonKind
import com.rollandostudio.universaltvcast.ui.EmptyState
import com.rollandostudio.universaltvcast.ui.FavoritesRow
import com.rollandostudio.universaltvcast.ui.Gaps
import com.rollandostudio.universaltvcast.ui.IconBadge
import com.rollandostudio.universaltvcast.ui.IconSize
import com.rollandostudio.universaltvcast.ui.Nav
import com.rollandostudio.universaltvcast.ui.Radius
import com.rollandostudio.universaltvcast.ui.Report
import com.rollandostudio.universaltvcast.ui.SectionTitle
import com.rollandostudio.universaltvcast.ui.SitesGrid
import com.rollandostudio.universaltvcast.ui.StarterSites
import com.rollandostudio.universaltvcast.ui.Tab
import com.rollandostudio.universaltvcast.ui.Tone
import com.rollandostudio.universaltvcast.ui.pillColor
import com.rollandostudio.universaltvcast.ui.runtimeLabel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BrowserScreen(b: BrowserController, tabBar: androidx.compose.ui.unit.Dp = 0.dp) {
    // En arrivant sur l'onglet : la barre d'adresse est là, et une page restée vide est signalée.
    LaunchedEffect(Unit) { b.barVisible = true; b.checkBlankNow() }
    LaunchedEffect(tabBar) { b.tabBarCss = tabBar.value }
    // Les vidéos de moins d'une minute (pubs, aperçus) ne sont pas proposées : personne ne veut les caster.
    val allFound by b.sniffer.found.collectAsState()
    val found = allFound.filterNot { it.short }
    val bookmarks by Library.bookmarks.collectAsState()
    var showFound by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf(TextFieldValue("")) }
    val focus = LocalFocusManager.current
    val c = MaterialTheme.colorScheme
    // Étoile pleine aussi sur un autre épisode d'une série suivie.
    val isBookmarked = remember(bookmarks, b.url) { Library.isBookmarked(b.url) }

    BackHandler(enabled = b.canGoBack) { b.webView.goBack() }
    // Clavier fermé (touche retour) : le champ d'adresse se libère, la barre peut de nouveau se cacher.
    // Toucher la barre sélectionne toute l'adresse : on le refait juste après le toucher, qui sinon place le
    // curseur au milieu (et le texte tapé s'insérait dans l'ancienne adresse).
    LaunchedEffect(editing) {
        if (editing) {
            kotlinx.coroutines.delay(60)
            input = input.copy(selection = TextRange(0, input.text.length))
        }
    }
    val imeVisible = WindowInsets.isImeVisible
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(imeVisible) { if (!imeVisible && editing) focus.clearFocus() }

    // La marge sous la barre d'état (donnée par l'écran) reste fixe ; seule la barre d'adresse bouge. Comme l'en-tête
    // des autres écrans : elle suit le doigt, rétrécit et s'efface en descendant, revient en remontant.
    // Toujours entière en cas de problème : sans elle, plus moyen de réessayer ni de changer d'adresse.
    val forced = (editing && imeVisible) || !b.started || b.problem != null
    LaunchedEffect(forced) { if (forced) b.barShown = 1f }
    val shown = if (forced) 1f else b.barShown
    var barH by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth()
                .then(if (barH > 0) Modifier.height(with(density) { (barH * shown).toDp() }) else Modifier)
                .clipToBounds().graphicsLayer { alpha = shown },
            contentAlignment = Alignment.BottomStart,
        ) {
        Row(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Bottom, unbounded = true)
            .onSizeChanged { barH = it.height; b.barPx = it.height.toFloat().coerceAtLeast(1f) }
            .padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (b.started) IconButton(onClick = { b.goHome() }) {
                Icon(Icons.Rounded.Home, stringResource(R.string.cd_browser_home))
            } else IconButton(onClick = { b.webView.goBack() }, enabled = b.canGoBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.cd_back))
            }
            TextField(
                value = if (editing) input else TextFieldValue(Uri.parse(b.url).host?.removePrefix("www.") ?: b.url),
                onValueChange = { input = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.browser_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = {
                    if (editing && input.text.isNotEmpty()) IconButton(onClick = { input = TextFieldValue("") }) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.cd_clear))
                    }
                },
                // Même pilule que la recherche des autres écrans.
                shape = Radius.pill,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = pillColor(), unfocusedContainerColor = pillColor(), disabledContainerColor = pillColor(),
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { b.load(input.text); keyboard?.hide(); focus.clearFocus(force = true) }),
                modifier = Modifier.weight(1f).height(52.dp).onFocusChanged {
                    // Comme dans tout navigateur : toucher la barre sélectionne l'adresse, taper la remplace.
                    if (it.isFocused && !editing) input = TextFieldValue(b.url, TextRange(0, b.url.length))
                    editing = it.isFocused
                },
            )
            if (editing && b.started && b.url.isNotEmpty()) {
                // Barre touchée : copier ou partager l'adresse de la page (pour la finir ailleurs, l'envoyer…).
                val ctx = LocalContext.current
                IconButton(onClick = {
                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newRawUri(b.title, Uri.parse(b.url)))
                    if (android.os.Build.VERSION.SDK_INT < 33)
                        android.widget.Toast.makeText(ctx, R.string.link_copied, android.widget.Toast.LENGTH_SHORT).show()
                    keyboard?.hide(); focus.clearFocus(force = true)
                }) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.cd_copy_link)) }
                IconButton(onClick = {
                    keyboard?.hide(); focus.clearFocus(force = true)
                    runCatching {
                        ctx.startActivity(android.content.Intent.createChooser(
                            android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                .putExtra(android.content.Intent.EXTRA_TEXT, b.url).putExtra(android.content.Intent.EXTRA_SUBJECT, b.title),
                            null))
                    }
                }) { Icon(Icons.Rounded.Share, stringResource(R.string.cd_share_link)) }
            } else if (b.started && b.url.isNotEmpty()) {
                IconButton(onClick = {
                    val clean = PageTitle.clean(b.title, Uri.parse(b.url).host ?: "")
                    // Épisode d'une série : le favori porte le nom de la série. Site ou film : le titre tel quel.
                    val name = if (Episodes.find(b.url) != null || PageTitle.episode(clean) != null) PageTitle.series(clean) else clean
                    Library.toggleBookmark(name, b.url, b.sniffer.pageImage)
                }) {
                    Icon(
                        if (isBookmarked) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        stringResource(if (isBookmarked) R.string.cd_bookmark_remove else R.string.cd_bookmark_add),
                        tint = if (isBookmarked) c.primary else c.onSurfaceVariant,
                    )
                }
            }
            if (!editing && b.canGoForward) IconButton(onClick = { b.webView.goForward() }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, stringResource(R.string.cd_forward))
            }
            if (!editing || !b.started) IconButton(onClick = { b.webView.reload() }, enabled = b.started) {
                Icon(Icons.Rounded.Refresh, stringResource(R.string.cd_reload))
            }
        }
        }
        if (b.started && b.progress < 100) LinearProgressIndicator(progress = { b.progress / 100f }, modifier = Modifier.fillMaxWidth())

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (b.started) {
                AndroidView(
                    factory = { (b.webView.parent as? ViewGroup)?.removeView(b.webView); b.webView },
                    // Page en échec : la vue web (restée noire) est masquée, sinon elle recouvre la barre d'adresse.
                    update = { it.visibility = if (b.problem != null) android.view.View.INVISIBLE else android.view.View.VISIBLE },
                    // Page qui a besoin du bas de l'écran (panneau, bandeau de cookies) : elle s'arrête à la barre d'onglets.
                    modifier = Modifier.fillMaxSize().padding(bottom = if (b.needsBottom && b.barShown == 1f) tabBar else 0.dp).clipToBounds(),
                )
            } else {
                StartPage(onOpen = { b.load(it) })
            }
            b.problem?.takeIf { b.started }?.let { p -> ProblemPanel(p, b) }
            // Ce que l'appli fait toute seule avec les favoris, dit clairement (et pas de surprise).
            BookmarkNotice(Modifier.align(Alignment.TopCenter).padding(12.dp))
            // Reprise qui ne démarre pas seule, et pub « pop-under » bloquée : dits en haut de la page.
            Column(Modifier.align(Alignment.TopCenter).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AnimatedVisibility(b.tapToPlay, enter = fadeIn() + scaleIn(),
                    exit = fadeOut() + scaleOut()) {
                    Surface(shape = Radius.pill, color = c.primary, contentColor = c.onPrimary, shadowElevation = 6.dp,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.TouchApp, null, Modifier.size(IconSize.small))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.browser_tap_to_play), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                val jump = b.blockedJump
                AnimatedVisibility(jump != null, enter = fadeIn() + scaleIn(),
                    exit = fadeOut() + scaleOut()) {
                    Surface(shape = Radius.pill, color = c.inverseSurface, contentColor = c.inverseOnSurface, shadowElevation = 6.dp) {
                        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Block, null, Modifier.size(IconSize.small))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.browser_popup_blocked), style = MaterialTheme.typography.labelLarge)
                            TextButton(onClick = { b.openBlockedJump() }) {
                                Text(stringResource(R.string.browser_popup_open), color = c.inversePrimary)
                            }
                        }
                    }
                }
            }
            // Les boutons du bas se tiennent au-dessus de la barre d'onglets, qui passe sur la page : ils montent et
            // descendent avec elle (barre cachée : juste au-dessus de la barre de gestes du téléphone).
            val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val aboveTabBar = Modifier.offset {
                val lift = maxOf(tabBar.toPx() * b.barShown, navInset.toPx())
                androidx.compose.ui.unit.IntOffset(0, -lift.toInt())
            }
            // Série : bouton « Épisode 13 → » quand l'adresse contient un numéro d'épisode.
            val ep = remember(b.url) { Episodes.find(b.url) }
            // Nom complet (ici et plus bas) : sinon Kotlin prend la version de la colonne autour (ColumnScope), refusée ici.
            androidx.compose.animation.AnimatedVisibility(
                visible = b.started && ep != null && (ep.explicit || found.isNotEmpty()),
                enter = scaleIn(), exit = scaleOut(),
                modifier = Modifier.align(Alignment.BottomStart).then(aboveTabBar).padding(16.dp),
            ) {
                ep?.let { e ->
                    ExtendedFloatingActionButton(
                        onClick = { b.load(e.next) },
                        icon = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, null) },
                        text = { Text(stringResource(R.string.browser_next_episode, e.number + 1)) },
                        containerColor = c.secondaryContainer, contentColor = c.onSecondaryContainer,
                    )
                }
            }
            // La vignette de la vidéo en cours se range au-dessus de ce bouton seulement quand il est là.
            val hasFab = found.isNotEmpty()
            LaunchedEffect(hasFab) { Nav.browserVideoButton.value = hasFab }
            DisposableEffect(Unit) { onDispose { Nav.browserVideoButton.value = false } }
            androidx.compose.animation.AnimatedVisibility(
                visible = hasFab,
                enter = scaleIn(), exit = scaleOut(),
                modifier = Modifier.align(Alignment.BottomEnd).then(aboveTabBar).padding(16.dp),
            ) {
                ExtendedFloatingActionButton(
                    onClick = { showFound = true },
                    icon = { Icon(Icons.Rounded.Cast, null) },
                    text = { Text(pluralStringResource(R.plurals.browser_found, found.size, found.size)) },
                    containerColor = c.primary, contentColor = c.onPrimary,
                )
            }
        }
    }

    b.longPress?.let { lp ->
        AppSheet(onDismiss = { b.longPress = null }, gap = Gaps.chip) {
                if (lp.link != null) item { ListItem(
                    headlineContent = { Text(stringResource(R.string.browser_lp_link)) },
                    supportingContent = { Text(Uri.parse(lp.link).host?.removePrefix("www.").orEmpty() + Uri.parse(lp.link).path.orEmpty(),
                        maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(Icons.Rounded.Cast, null, tint = c.primary) },
                    colors = ListItemDefaults.colors(containerColor = c.surfaceContainerLow),
                    modifier = Modifier.clip(RoundedCornerShape(Radius.row)).clickable(role = Role.Button) {
                        b.longPress = null
                        // Comme l'épisode suivant : la page s'ouvre en coulisse et sa vidéo part seule.
                        Nav.tab.value = Tab.PLAYER
                        Nav.nextEpisode.value = lp.link
                    },
                ) }
                if (lp.video) item { ListItem(
                    headlineContent = { Text(stringResource(R.string.browser_lp_find)) },
                    supportingContent = { Text(stringResource(R.string.browser_lp_find_sub)) },
                    leadingContent = { Icon(Icons.Rounded.Movie, null, tint = c.primary) },
                    colors = ListItemDefaults.colors(containerColor = c.surfaceContainerLow),
                    modifier = Modifier.clip(RoundedCornerShape(Radius.row)).clickable(role = Role.Button) {
                        b.longPress = null
                        b.playVideoNow()
                    },
                ) }
        }
    }
    if (b.notFound) {
        val ctx = LocalContext.current
        val drm = b.drm
        val yt = b.isYouTube
        AlertDialog(
            onDismissRequest = { b.notFound = false },
            icon = { Icon(Icons.Rounded.Movie, null) },
            title = { Text(stringResource(when { yt -> R.string.browser_youtube_title; drm -> R.string.browser_miss_drm_title; else -> R.string.browser_miss_title })) },
            text = { Text(stringResource(when { yt -> R.string.browser_youtube_body; drm -> R.string.browser_miss_drm; else -> R.string.browser_miss_body })) },
            // Boutons les uns sous les autres, alignés à droite : côte à côte, les libellés longs se coupaient en morceaux.
            // YouTube : ouvrir dans l'appli YouTube. Protégée : seulement fermer. Sinon : chercher encore, signaler le
            // site, ou ne plus afficher ce message sur ce site.
            confirmButton = {
                Column(horizontalAlignment = Alignment.End, modifier = Modifier.fillMaxWidth()) {
                    when {
                        yt -> {
                            TextButton(onClick = { b.notFound = false; openInYouTube(ctx, b.url) }) { Text(stringResource(R.string.browser_youtube_open)) }
                            TextButton(onClick = { b.notFound = false }) { Text(stringResource(android.R.string.cancel)) }
                        }
                        drm -> {
                            TextButton(onClick = { b.notFound = false }) { Text(stringResource(android.R.string.ok)) }
                            TextButton(onClick = { b.muteMisses() }) { Text(stringResource(R.string.browser_miss_mute)) }
                        }
                        else -> {
                            TextButton(onClick = { b.notFound = false; b.findVideoNow() }) { Text(stringResource(R.string.browser_miss_retry)) }
                            TextButton(onClick = { b.notFound = false; Report.site(ctx, b.url, b.reportDetails()) }) { Text(stringResource(R.string.browser_miss_report)) }
                            TextButton(onClick = { b.muteMisses() }) { Text(stringResource(R.string.browser_miss_mute)) }
                        }
                    }
                }
            },
        )
    }

    if (showFound) {
        AppSheet(onDismiss = { showFound = false }, title = stringResource(R.string.browser_sheet_title), gap = Gaps.chip) {
                item {
                    Text(stringResource(R.string.browser_sheet_hint), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp))
                }
                itemsIndexed(found, key = { i, f -> "$i|${f.url}" }) { i, f ->
                    ListItem(
                        headlineContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(f.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                // La durée tout de suite visible : 25 min, c'est l'épisode ; 0:12, une pub.
                                durationText(f.duration)?.let { d ->
                                    Spacer(Modifier.width(8.dp))
                                    Text(d, style = MaterialTheme.typography.labelLarge, color = c.primary)
                                }
                            }
                        },
                        supportingContent = {
                            Text(
                                listOfNotNull(
                                    if (f.silent) stringResource(R.string.browser_silent) else null,
                                    if (f.qualities > 0) stringResource(R.string.browser_auto_quality, f.qualities) +
                                        (if (f.maxHeight > 0) " · ${f.maxHeight}p" else "")
                                    else if (f.hls) "HLS" else "MP4/WebM",
                                    f.host, if (i == 0) stringResource(R.string.browser_best) else null,
                                )
                                    .joinToString(" · "),
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingContent = { IconBadge(if (f.hls) Icons.Rounded.Stream else Icons.Rounded.Movie) },
                        trailingContent = { Icon(Icons.Rounded.Cast, null) },
                        colors = ListItemDefaults.colors(containerColor = c.surfaceContainerLow),
                        modifier = Modifier.clip(RoundedCornerShape(Radius.row))
                            .clickable(role = Role.Button) {
                            showFound = false
                            b.castFound(f)
                            Nav.tab.value = Tab.PLAYER
                        },
                    )
                }
        }
    }
}

@Composable
private fun StartPage(onOpen: (String) -> Unit) {
    val bookmarks by Library.bookmarks.collectAsState()
    val recents by Library.recents.collectAsState()
    val sites = siteItems(bookmarks)
    val series = bookmarks.filter { it.isSeries }
    val c = MaterialTheme.colorScheme
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Mes sites d'abord (c'est l'accueil du navigateur), puis les séries suivies.
        if (sites.isNotEmpty()) {
            item {
                SectionTitle(stringResource(R.string.home_sites))
            }
            item {
                SitesGrid(sites, Modifier.padding(horizontal = 16.dp), onOpen)
                Spacer(Modifier.height(16.dp))
            }
        }
        // Des sites gratuits et légaux à essayer (ceux pas encore dans « Mes sites »), tant qu'on en a peu.
        if (sites.size < 6) item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                StarterSites(onOpen, sites.map { it.host }.toSet())
            }
            Spacer(Modifier.height(16.dp))
        }
        if (series.isNotEmpty()) {
            item {
                SectionTitle(stringResource(R.string.home_bookmarks))
            }
            item {
                FavoritesRow(series, onOpen)
                Spacer(Modifier.height(16.dp))
            }
        }
        item {
            EmptyState(Icons.Rounded.Search, stringResource(R.string.browser_start_title), stringResource(R.string.browser_start_body),
                Modifier.padding(horizontal = 24.dp).padding(top = if (sites.isEmpty() && series.isEmpty()) 24.dp else 8.dp))
        }
    }
}

/** « 25 min », « 1 h 32 », « 0:12 » ou « Direct » ; null si inconnue. */
@Composable
private fun durationText(d: Double?): String? = when {
    d == null -> null
    d == 0.0 -> stringResource(R.string.browser_live)
    d < 60 -> "0:%02d".format(d.toInt())
    else -> runtimeLabel(d)
}

/** Petit message quand on suit une série ou que son marque-page avance tout seul (4 s, lu par TalkBack). */
@Composable
private fun BookmarkNotice(modifier: Modifier) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        Library.events.collect { e ->
            text = when (e) {
                is BookmarkEvent.Followed ->
                    ctx.getString(if (e.series) R.string.bookmark_followed_series else R.string.bookmark_added, e.title)
                is BookmarkEvent.Advanced ->
                    e.episode?.let { ctx.getString(R.string.bookmark_advanced, e.title, it) }
            }
        }
    }
    LaunchedEffect(text) { if (text != null) { kotlinx.coroutines.delay(4500); text = null } }
    AppSnackbar(text != null, text.orEmpty(), modifier, icon = Icons.Rounded.Star)
}

/** À la place d'un écran noir : ce qui se passe, en clair, et quoi faire. */
@Composable
private fun ProblemPanel(p: WebProblem, b: BrowserController) {
    val c = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val (title, body) = when (p.kind) {
        WebProblem.Kind.OFFLINE -> stringResource(R.string.web_err_offline) to stringResource(R.string.web_err_offline_body)
        WebProblem.Kind.NOT_FOUND -> stringResource(R.string.web_err_notfound) to stringResource(R.string.web_err_notfound_body, p.host)
        WebProblem.Kind.TIMEOUT -> stringResource(R.string.web_err_timeout) to p.host
        WebProblem.Kind.SSL -> stringResource(R.string.web_err_ssl) to
            stringResource(R.string.web_err_ssl_body, p.host) + " " + stringResource(R.string.web_err_ssl_hint)
        WebProblem.Kind.OTHER -> stringResource(R.string.web_err_generic) to p.host
        WebProblem.Kind.BLANK -> stringResource(R.string.web_blank) to stringResource(R.string.web_blank_body)
    }
    val adBlock by Library.adBlock.collectAsState()
    Column(
        Modifier.fillMaxSize().background(c.background).verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 40.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        EmptyState(
            when (p.kind) {
                WebProblem.Kind.OFFLINE -> Icons.Rounded.WifiOff
                WebProblem.Kind.SSL -> Icons.Rounded.GppBad
                else -> Icons.Rounded.ErrorOutline
            },
            title, body + if (p.code >= 400) "\n" + stringResource(R.string.web_err_code, p.code) else "", tone = Tone.Problem,
        ) {
            BigButton(stringResource(R.string.web_retry), icon = Icons.Rounded.Refresh, onClick = { b.retry() })
            if (p.kind == WebProblem.Kind.BLANK && adBlock) BigButton(stringResource(R.string.web_retry_noads), kind = ButtonKind.Tonal,
                onClick = { b.retry(withoutAds = true) })
            if (p.kind != WebProblem.Kind.OFFLINE) BigButton(stringResource(R.string.web_open_outside), icon = Icons.AutoMirrored.Rounded.OpenInNew,
                kind = ButtonKind.Outlined, onClick = {
                    runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(p.url))) }
                })
        }
        TextButton(onClick = { b.goHome() }) { Text(stringResource(R.string.web_back_home)) }
    }
}

/** Ouvre la page dans l'appli YouTube (sinon dans ce que le téléphone propose pour ce lien). */
private fun openInYouTube(ctx: android.content.Context, url: String) {
    val uri = Uri.parse(url)
    val yt = android.content.Intent(android.content.Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube")
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { ctx.startActivity(yt) }.onFailure {
        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
