package com.rollandostudio.universaltvcast.ui

import com.rollandostudio.universaltvcast.data.Profiles
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import com.rollandostudio.universaltvcast.data.Resolver
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.browser.BrowserController
import com.rollandostudio.universaltvcast.browser.BrowserScreen
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Intake
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.PhoneEngine
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.data.OpenSources
import com.rollandostudio.universaltvcast.data.Power
import com.rollandostudio.universaltvcast.data.ReviewPrompt
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.link.PhoneLink
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.rollandostudio.universaltvcast.core.R as CoreR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TvCastApp() {
    val context = LocalContext.current
    // Seulement ce dont le cadre a besoin : la position de lecture change chaque seconde, et lire tout l'état ici
    // redessinerait toute l'appli à chaque fois. L'écran de lecture et la vignette lisent l'état complet eux-mêmes.
    val top by remember { TvCast.state.map(::AppTop).distinctUntilChanged() }.collectAsState(AppTop(TvCast.state.value))
    val tab by Nav.tab.collectAsState()
    val iptvNow by Nav.iptv.collectAsState()
    val powerSaving by Power.saving.collectAsState()
    var showTvs by rememberSaveable { mutableStateOf(false) }
    val tvsRequest by Nav.tvs.collectAsState()
    LaunchedEffect(tvsRequest) { if (tvsRequest) { showTvs = true; Nav.tvs.value = false } }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showLink by rememberSaveable { mutableStateOf(false) }
    val linkRequest by Nav.pasteLink.collectAsState()
    LaunchedEffect(linkRequest) { if (linkRequest) { showLink = true; Nav.pasteLink.value = false } }
    val browser = remember { BrowserController(context) }
    // Ce qui défile sous la barre d'onglets, flouté derrière elle.
    val haze = remember { dev.chrisbanes.haze.HazeState() }
    // Ouvrir une page dans le navigateur depuis un autre écran (épisode à reprendre…).
    // Vidéo lancée dans le navigateur (ou épisode suivant trouvé) : on passe à l'écran de lecture.
    LaunchedEffect(browser) {
        browser.onAutoCast = { Nav.nextLoading.value = false; Nav.resuming.value = null; Nav.tab.value = Tab.PLAYER }
        browser.onAutoGiveUp = { Nav.nextLoading.value = false; Nav.resuming.value = null; Nav.tab.value = Tab.BROWSER }
        browser.onAutoShowPage = { Nav.nextLoading.value = false; Nav.resuming.value = null; Nav.tab.value = Tab.BROWSER }
    }
    // « Épisode suivant » depuis l'écran de lecture : chargé en arrière-plan, la vidéo part toute seule.
    val nextRequest by Nav.nextEpisode.collectAsState()
    LaunchedEffect(nextRequest) {
        nextRequest?.let { url ->
            // Film ou épisode d'un service, vidéo du réseau : rouverts directement ; une page de site : par le navigateur.
            when (val r = Resolver.mediaFor(url)) {
                is Resolver.Result.Ready -> playNow(r.media)
                // Message là où l'on a touché (accueil ou lecture), sans changer d'écran.
                is Resolver.Result.Unreachable -> android.widget.Toast.makeText(context,
                    context.getString(R.string.net_unreachable, r.device), android.widget.Toast.LENGTH_LONG).show()
                is Resolver.Result.Web -> { Nav.nextLoading.value = true; browser.playNextInBackground(url); Nav.nextEpisode.value = null; return@LaunchedEffect }
            }
            Nav.nextEpisode.value = null; Nav.resuming.value = null; Nav.nextLoading.value = false
        }
    }
    val urlRequest by Nav.openUrl.collectAsState()
    LaunchedEffect(urlRequest) {
        urlRequest?.let { browser.load(it); Nav.tab.value = Tab.BROWSER; Nav.openUrl.value = null }
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        playNow(Media(url = uri.toString(), title = Intake.nameOf(context, uri), mime = context.contentResolver.getType(uri)))
    }
    // Sélecteur de photos et vidéos d'Android : fiable sur tous les téléphones, sans autorisation à demander.
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        playNow(Media(url = uri.toString(), title = Intake.nameOf(context, uri), mime = context.contentResolver.getType(uri)))
    }
    // L'album : une vidéo seule se lit comme une vidéo (reprise, sous-titres…) ; plusieurs éléments font un diaporama.
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val one = uris.singleOrNull()
        if (one != null && context.contentResolver.getType(one)?.startsWith("video/") == true) {
            TvCast.open(Media(url = one.toString(), title = Intake.nameOf(context, one), mime = context.contentResolver.getType(one)))
        } else {
            TvCast.openPhotos(uris)
            if (uris.size > 1) TvCast.toggleSlideshow()
        }
        Nav.tab.value = Tab.PLAYER
    }

    // Proposer de noter l'appli (version Play), après de bons moments : sur l'accueil, ou sur le lecteur quand la lecture
    // vient de s'arrêter (on reste souvent sur le lecteur après une vidéo), jamais pendant une lecture.
    val reviewActivity = LocalActivity.current
    LaunchedEffect(tab, top.active) {
        if ((tab != Tab.HOME && tab != Tab.PLAYER) || top.active || !StoreReview.AVAILABLE) return@LaunchedEffect
        kotlinx.coroutines.delay(1500) // le temps d'arriver : pas de fenêtre en plein mouvement
        if (ReviewPrompt.due()) {
            ReviewPrompt.asked()
            reviewActivity?.let { StoreReview.ask(it) }
        }
    }

    val pickRequest by Nav.pick.collectAsState()
    LaunchedEffect(pickRequest) {
        when (pickRequest) {
            "photos" -> pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            "videos" -> pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
        Nav.pick.value = null
    }

    // Ambiance derrière l'en-tête : l'image floutée du film en cours, sinon un dégradé vert sombre.
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    Ambient(top.backdrop?.takeIf { tab == Tab.PLAYER && !top.slides })
    PhoneGlow(top.onPhone && tab == Tab.PLAYER && iptvNow == null && !powerSaving)
    val bars = rememberHeaderScroll(tab)
    // Onglet « Rechercher » : seulement avec un abonnement IPTV (films, séries) ou le catalogue libre.
    val iptvLists by IptvStore.lists.collectAsState()
    val freeFilms by Xtream.freeOn.collectAsState()
    val vodAccounts = remember(iptvLists, freeFilms) { Xtream.accounts(iptvLists, freeFilms) }
    // … ou une source ouverte (PeerTube, Internet Archive), ou un appareil du réseau (chercher dans son NAS).
    val openSources by OpenSources.on.collectAsState()
    val lanFolders by LanStore.folders.collectAsState()
    val hasLan = remember(tab, lanFolders) { OpenSources.hasLan() }
    // Profil enfant : ni « Navigateur » (les sites sont des services), et « Rechercher » seulement pour la vidéothèque.
    val kid by Profiles.isKid.collectAsState()
    val tabs = KidFilter.tabs(kid, services = vodAccounts.isNotEmpty() || openSources.isNotEmpty(), lan = hasLan)
    LaunchedEffect(tabs) { if (Nav.tab.value !in tabs) Nav.tab.value = Tab.HOME }
    // Part visible des barres du navigateur (adresse en haut, onglets en bas), qui suivent le doigt ensemble.
    val browserBars = browser.barShown
    Scaffold(
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            // Barre maison : le nom (« Tivi » clair, « cast » à la couleur d'accent) reste compact ;
            // c'est le nom de la télé qui se raccourcit.
            // Navigateur : pas d'en-tête d'appli, toute la place pour le site (la barre d'onglets permet d'en sortir).
            if (tab != Tab.BROWSER) AppHeader(top, bars.header, onTvs = { showTvs = true }, onSettings = { showSettings = true })
        },
        bottomBar = {
            // Sur le navigateur, la barre d'onglets part et revient avec la barre d'adresse (toute la place au site).
            Box(Modifier.graphicsLayer {
                val f = if (tab == Tab.BROWSER) browserBars else 1f - bars.tabBar
                translationY = size.height * (1f - f); alpha = f
            }) { PillTabBar(tab, top.active, haze, shown = tabs, solid = tab == Tab.BROWSER) { Nav.iptv.value = null; Nav.tab.value = it } }
        },
    ) { padding ->
        // Les écrans défilent sous la barre d'onglets (sauf le navigateur) et finissent au-dessus d'elle.
        val bottom = padding.calculateBottomPadding()
        Box(Modifier.padding(top = padding.calculateTopPadding()).fillMaxSize()
            .then(if (tab != Tab.BROWSER) Modifier.nestedScroll(bars.connection) else Modifier)
            // Pas de flou derrière la barre d'onglets sur le navigateur : la capture continue de la page web la faisait
            // clignoter. La page va jusqu'en bas, sous la barre (fond plein), qui s'escamote quand on fait défiler :
            // pas de bande noire autour de la barre, et la page n'est pas redimensionnée à chaque image quand elle revient.
            .then(if (tab != Tab.BROWSER) Modifier.hazeSource(haze) else Modifier)) {
            CompositionLocalProvider(LocalBottomInset provides if (tab == Tab.BROWSER) 0.dp else bottom) {
            // « Retour » ailleurs que sur l'accueil (lecture, recherche, navigateur sans page précédente) : on revient à
            // l'accueil plutôt que de quitter l'appli. Le navigateur garde la priorité tant qu'il a une page précédente.
            BackHandler(enabled = tab != Tab.HOME) { Nav.iptv.value = null; Nav.tab.value = Tab.HOME }
            // L'accueil reste chargé, caché, quand on est sur un autre onglet : y revenir ne refait pas tout l'écran
            // (rangées, affiches, vidéothèque triée, films libres rechargés) pendant que la barre d'onglets s'anime.
            Box(Modifier.shownIf(tab == Tab.HOME)) {
                HomeScreen(
                    onBrowse = { url -> url?.let { browser.load(it) }; Nav.tab.value = Tab.BROWSER },
                    onPickFile = { pickFile.launch(arrayOf("video/*", "audio/*")) },
                    onNetwork = { Nav.network.value = true },
                    onPickPhotos = { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    onPasteLink = { showLink = true },
                    shown = tab == Tab.HOME,
                )
            }
            when (tab) {
                Tab.HOME -> {}
                Tab.SEARCH -> SearchScreen(vodAccounts)
                Tab.BROWSER -> BrowserScreen(browser, tabBar = bottom)
                Tab.PLAYER -> WithCastState { PlayerScreen(it, onChooseTv = { showTvs = true }) }
            }
            }
        }
    }
    }

    AppOverlays(top, tab, iptvNow)
    if (showTvs) TvSheet(onDismiss = { showTvs = false })
    if (showSettings) SettingsSheet(onDismiss = { showSettings = false })
    if (showLink) LinkDialog(onDismiss = { showLink = false })
    LinkedTitle()
}

/**
 * L'en-tête de l'appli : le nom (« Tivi » clair, « cast » à la couleur d'accent) reste compact ; c'est le nom de
 * la télé qui se raccourcit. [hidden] : part cachée par le défilement (0 à 1), la barre glisse vers le haut et s'efface.
 */
@Composable
private fun AppHeader(top: AppTop, hidden: Float, onTvs: () -> Unit, onSettings: () -> Unit) {
    Surface(color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface) {
        Box(Modifier.fillMaxWidth().statusBarsPadding().height(Screen.headerHeight * (1f - hidden)).clipToBounds()
            .graphicsLayer { alpha = 1f - hidden }, contentAlignment = Alignment.BottomStart) {
            Row(
                Modifier.fillMaxWidth().requiredHeight(Screen.headerHeight).padding(start = Screen.edge, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(CoreR.drawable.ic_logo), null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                val appName = stringResource(CoreR.string.app_name)
                Text(
                    buildAnnotatedString {
                        append("Tivi")
                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary)) { append("cast") }
                    },
                    Modifier.clearAndSetSemantics { heading(); contentDescription = appName }, maxLines = 1, softWrap = false,
                    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 25.sp, lineHeight = 28.sp),
                )
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    // Télé reliée choisie (appli sur la télé) : son nom, comme une télé ordinaire.
                    val appTv by PhoneLink.selected.collectAsState()
                    val linkedTvs by PhoneLink.linked.collectAsState()
                    val linkedName = appTv?.let { id -> linkedTvs.firstOrNull { it.id == id }?.name }
                    TvChip(linkedName ?: top.rendererName, top.searching && linkedName == null, casting = top.active && !top.onPhone, onClick = onTvs)
                }
                IconButton(onClick = { Nav.help.value = true }) {
                    Icon(Icons.AutoMirrored.Rounded.HelpOutline, stringResource(R.string.cd_help))
                }
                IconButton(onClick = onSettings) {
                    Icon(Icons.Rounded.Settings, stringResource(R.string.cd_settings))
                }
            }
        }
    }
}

/**
 * Ce que l'en-tête et la barre d'onglets ont de caché ([header], [tabBar] : de 0, visibles, à 1, cachés), et le
 * défilement qui les pilote ([connection]).
 */
@Stable
private class HeaderScroll(private val headerPx: Float, private val tabBarPx: Float) {
    var headerHidden by mutableFloatStateOf(0f)
    var tabBarHidden by mutableFloatStateOf(0f)
    val header get() = headerHidden / headerPx
    val tabBar get() = tabBarHidden / tabBarPx
    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val before = headerHidden
            tabBarHidden = (tabBarHidden - available.y).coerceIn(0f, tabBarPx)
            headerHidden = (headerHidden - available.y).coerceIn(0f, headerPx)
            return Offset(0f, before - headerHidden)
        }
    }
}

/**
 * En-tête qui se cache quand on fait défiler vers le bas et revient dès qu'on remonte (comme les grandes applis) :
 * il rend sa hauteur au contenu. Le défilement est d'abord « pris » par l'en-tête tant qu'il bouge. La barre
 * d'onglets, elle, s'escamote aussi mais suit le doigt sans prendre le défilement. Tout revient à chaque onglet.
 */
@Composable
private fun rememberHeaderScroll(tab: Tab): HeaderScroll {
    val d = LocalDensity.current
    val bars = remember(d) { with(d) { HeaderScroll(Screen.headerHeight.toPx(), 96.dp.toPx()) } }
    LaunchedEffect(tab) { bars.headerHidden = 0f; bars.tabBarHidden = 0f }
    return bars
}

/**
 * Vidéo sur le téléphone : sa lumière éclaire le haut de l'écran, en-tête compris, comme un éclairage d'ambiance.
 * [on] : seulement sur l'écran de lecture, hors économie d'énergie.
 */
@Composable
private fun PhoneGlow(on: Boolean) {
    val glowArgb by PhoneEngine.glow.collectAsState()
    val glowColor by animateColorAsState(
        if (on && glowArgb != null) Color(glowArgb!!) else Color.Transparent,
        // Court : la lueur suit l'image presque en direct (une couleur toutes les 0,4 s, fondue en 0,45 s).
        tween(450), label = "lueur",
    )
    val statusTop = WindowInsets.statusBars.getTop(LocalDensity.current)
    if (glowColor.alpha > 0f) Box(
        Modifier.fillMaxWidth().height(700.dp).drawBehind {
            // Centrée sur la vidéo : barre d'état + en-tête + marge, puis le milieu de la vidéo (16:9).
            val videoH = (size.width - 32.dp.toPx()) * 9f / 16f
            val cy = statusTop + (Screen.headerHeight + 8.dp).toPx() + videoH / 2
            drawRect(Brush.radialGradient(
                listOf(glowColor.copy(alpha = 0.6f * glowColor.alpha), glowColor.copy(alpha = 0.22f * glowColor.alpha), Color.Transparent),
                center = Offset(size.width / 2, cy),
                radius = size.width * 1.05f,
            ))
        },
    )
}

/**
 * Ce qui se pose par-dessus les onglets : la vidéo en plein écran (téléphone tourné), la petite fenêtre, les pages
 * Chaînes et Réseau, la vignette de lecture, et les fenêtres demandées d'ailleurs (Ambiance, Sources, aide).
 */
@Composable
private fun AppOverlays(top: AppTop, tab: Tab, iptvOpen: String?) {
    // Lecture sur le téléphone, téléphone tourné : la vidéo en plein écran.
    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    if (top.onPhone && landscape && tab == Tab.PLAYER && iptvOpen == null) WithCastState { PhoneFullscreen(it) }
    // Petite fenêtre « image dans l'image » : la vidéo seule, par-dessus tout le reste (qui garde son état : pages
    // ouvertes du navigateur, réglages…).
    val pipNow by Nav.pip.collectAsState()
    if (pipNow) PipVideo()
    // Page de détail « Chaînes » : plein écran, sans l'en-tête ni la barre d'onglets de l'appli.
    // Pas pour un profil enfant (sans chaînes) : la page se ferme si l'on passe à un profil enfant.
    val kid by Profiles.isKid.collectAsState()
    LaunchedEffect(kid) { if (kid) Nav.iptv.value = null }
    if (iptvOpen != null && !kid) IptvScreen(onClose = { Nav.iptv.value = null })
    val networkOpen by Nav.network.collectAsState()
    val networkFolder by Nav.networkFolder.collectAsState()
    if (networkOpen) NetworkScreen(onClose = { Nav.network.value = false; Nav.networkFolder.value = null }, start = networkFolder)
    // Lecture sur le téléphone, ailleurs que sur l'écran de lecture : la vidéo continue en vignette.
    val playingOnPhone = top.onPhone && (top.active || top.sending)
    if (playingOnPhone && !landscape && (tab != Tab.PLAYER || iptvOpen != null)) {
        // Sur le navigateur, quand le bouton « 1 vidéo » est affiché, la vignette se tient au-dessus de lui.
        val videoButton by Nav.browserVideoButton.collectAsState()
        val bottomBar = if (iptvOpen != null) 0.dp else if (tab == Tab.BROWSER && videoButton) 88.dp + 72.dp else 88.dp
        WithCastState { MiniPlayer(it, bottom = bottomBar + 12.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()) }
    }
    // L'ordinateur relié passe une vidéo pendant que le téléphone a la sienne : « Rejoindre la lecture » (comme YouTube),
    // au-dessus de la barre d'onglets (et de la vignette, quand elle est là) ; sur l'écran de lecture, en haut, sur l'image,
    // pour ne pas cacher les commandes.
    if (!(top.onPhone && landscape && tab == Tab.PLAYER)) {
        val offer by remember { TvCast.state.map { it.offer }.distinctUntilChanged() }.collectAsState(null)
        val above = (if (iptvOpen != null) 0.dp else 88.dp) + (if (playingOnPhone && (tab != Tab.PLAYER || iptvOpen != null)) 120.dp else 0.dp)
        val onPlayer = tab == Tab.PLAYER && iptvOpen == null
        PcJoinBanner(offer, bottom = above + 12.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            onJoin = { TvCast.joinOffer(); Nav.iptv.value = null; Nav.tab.value = Tab.PLAYER }, onDismiss = TvCast::dismissOffer,
            top = if (onPlayer) WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + Screen.headerHeight + 8.dp else null)
    }
    val ambianceOpen by Nav.ambiance.collectAsState()
    if (ambianceOpen) AmbianceSheet(onDismiss = { Nav.ambiance.value = false })
    val sourcesOpen by Nav.sources.collectAsState()
    if (sourcesOpen) SourcesSheet(onDismiss = { Nav.sources.value = false })
    val sourceAdded by Nav.sourceAdded.collectAsState()
    if (sourceAdded) SourceAddedDialog { Nav.sourceAdded.value = false }
    val pcToLink by Nav.pcToLink.collectAsState()
    pcToLink?.let { pc ->
        PcLinkDialog(pc, onDismiss = { Nav.pcToLink.value = null }) { Nav.pcToLink.value = null; Nav.tab.value = Tab.HOME }
    }
    val showHelp by Nav.help.collectAsState()
    if (showHelp) HelpSheet(onDismiss = { Nav.help.value = false })
}

/** Ce que le cadre de l'appli lit de l'état de lecture (sans la position, qui change chaque seconde). */
private data class AppTop(
    val active: Boolean, val onPhone: Boolean, val sending: Boolean, val backdrop: String?, val slides: Boolean,
    val rendererName: String?, val searching: Boolean,
) {
    constructor(s: CastState) : this(s.active, s.onPhone, s.phase == Phase.SENDING, s.media?.backdropUrl, s.slides != null,
        s.remote ?: s.renderer?.name, s.searching) // lecture lancée par le PC relié : le nom de sa télé
}

/** L'état de lecture complet, lu ici seulement : seuls les écrans qui en ont besoin se redessinent à chaque seconde. */
@Composable
private fun WithCastState(content: @Composable (CastState) -> Unit) {
    val s by TvCast.state.collectAsState()
    content(s)
}

/**
 * Fond d'ambiance en haut de l'écran, sous la barre d'état et l'en-tête (comme YouTube) : l'image du film,
 * très floutée, ou un dégradé vert sombre ; il se fond dans le fond de l'appli, sans bord net.
 */
@Composable
internal fun Ambient(backdrop: String?) {
    val c = MaterialTheme.colorScheme
    Crossfade(backdrop, animationSpec = tween(600), label = "ambiance") { url ->
        Box(Modifier.fillMaxWidth().height(AMBIENT_HEIGHT)) {
            if (url != null) {
                RemoteImage(
                    url, maxSide = 480,
                    modifier = Modifier.matchParentSize()
                        .alpha(if (android.os.Build.VERSION.SDK_INT >= 31) 0.55f else 0.3f)
                        .then(if (android.os.Build.VERSION.SDK_INT >= 31) Modifier.blur(56.dp) else Modifier),
                )
            }
            Box(Modifier.matchParentSize().drawBehind { drawAmbientGlow(c, glow = url == null) })
        }
    }
}

/** Hauteur du fond d'ambiance, en haut de l'écran. */
private val AMBIENT_HEIGHT = 460.dp

/**
 * Le dessin du fond d'ambiance : la lueur vert sombre ([glow], sans image de film), puis le fondu vers le fond de
 * l'appli. Le même pour [Ambient] et pour les bandeaux qui le redessinent à leur place (recherche des chaînes).
 */
internal fun DrawScope.drawAmbientGlow(c: ColorScheme, glow: Boolean = true) {
    val h = AMBIENT_HEIGHT.toPx()
    if (glow) drawRect(Brush.radialGradient(listOf(c.secondaryContainer.copy(alpha = 0.85f), Color.Transparent),
        center = Offset(160f, -80f), radius = 1300f), size = Size(size.width, h))
    drawRect(Brush.verticalGradient(0f to c.background.copy(alpha = 0.15f), 0.55f to c.background.copy(alpha = 0.6f),
        1f to c.background, startY = 0f, endY = h), size = Size(size.width, h))
}

/** Mesuré mais ni affiché ni touchable quand [shown] est faux (l'écran reste chargé, prêt à revenir aussitôt). */
private fun Modifier.shownIf(shown: Boolean) = layout { m, c ->
    val p = m.measure(c)
    layout(p.width, p.height) { if (shown) p.place(0, 0) }
}
