package com.rollandostudio.universaltvcast.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.rollandostudio.universaltvcast.link.TvLink
import androidx.compose.ui.Modifier
import com.rollandostudio.universaltvcast.ui.TvCastTheme

class TvActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { TvCastTheme { TvApp() } }
        resumeFromHome(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        resumeFromHome(intent)
    }

    /** Une vidéo choisie dans « Continuer à regarder » de l'accueil de la télé (WatchNext) : on la reprend. */
    private fun resumeFromHome(i: android.content.Intent?) {
        val key = i?.getStringExtra(WatchNext.EXTRA) ?: return
        i.removeExtra(WatchNext.EXTRA)
        // Appli lancée par ce choix : l'historique se charge encore, on l'attend un peu.
        lifecycleScope.launch {
            val rec = kotlinx.coroutines.withTimeoutOrNull(3000) {
                com.rollandostudio.universaltvcast.data.Library.recents.first { l -> l.any { it.key == key } }
            }?.firstOrNull { it.key == key } ?: return@launch
            if (rec.pageUrl?.startsWith("http") == true) SiteResume.start(this@TvActivity, rec, rec.resumeAt) else play(rec.toMedia())
        }
    }

    override fun onStart() {
        super.onStart()
        // Ordinateurs reliés (programme Tivicast) : leurs vidéos restent à jour tant que l'appli est à l'écran.
        com.rollandostudio.universaltvcast.pc.Pc.live(true)
        com.rollandostudio.universaltvcast.lan.Presence.live(true)
        // Débogage : `--es addpc 10.0.2.2:47632`, un ordinateur donné par son adresse.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) intent?.getStringExtra("addpc")?.let { a ->
            lifecycleScope.launch { com.rollandostudio.universaltvcast.pc.Pc.probe(a.substringBefore(':'), a.substringAfter(':').toInt()) }
        }
    }

    override fun onStop() {
        super.onStop()
        com.rollandostudio.universaltvcast.pc.Pc.live(false)
        com.rollandostudio.universaltvcast.lan.Presence.live(false)
    }

    override fun onResume() {
        super.onResume()
        // Vidéothèque du réseau (films et séries du NAS) : la télé fait son propre inventaire, comme le téléphone (au
        // plus toutes les 6 heures). La recopie apporte les dossiers et la date du dernier inventaire du téléphone, pas
        // l'inventaire lui-même : un dossier encore jamais lu ici est donc lu tout de suite.
        val v = com.rollandostudio.universaltvcast.lan.Videotheque
        val items = v.items.value
        v.refresh(force = v.roots.value.any { r -> r.on && items.none { it.root == r.key } })
    }

    // Une flèche de la télécommande : le déplacement de la sélection qui suit fera son petit son (voir UiSounds).
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode in android.view.KeyEvent.KEYCODE_DPAD_UP..android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            UiSounds.lastArrow = android.os.SystemClock.uptimeMillis()
        return super.dispatchKeyEvent(event)
    }
}

/** Ce que le téléphone relié envoie : une vidéo à lire, ou ses réglages (appliqués en redémarrant l'appli). */
@Composable
private fun LinkEvents() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var restartAfterPlayer by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        TvLink.events.collect { e ->
            when (e) {
                is TvLink.Event.Play -> play(e.media)
                is TvLink.Event.Paired -> if (TvNav.current == Screen.Link) TvNav.back()
                TvLink.Event.Stopped -> if (TvNav.current == Screen.Player) TvNav.back()
                TvLink.Event.Synced -> if (TvNav.current == Screen.Player) restartAfterPlayer = true else restart(ctx)
            }
        }
    }
    if (restartAfterPlayer && TvNav.current != Screen.Player) LaunchedEffect(Unit) { restart(ctx) }
}

/** Relance l'appli pour qu'elle lise les réglages reçus (un éclair : on revient au même accueil). */
private fun restart(ctx: android.content.Context) {
    val i = ctx.packageManager.getLeanbackLaunchIntentForPackage(ctx.packageName) ?: return
    ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
    Runtime.getRuntime().exit(0)
}

@Composable
fun TvApp() {
    val screen = TvNav.current
    BackHandler(enabled = TvNav.stack.size > 1) {
        UiSounds.back()
        if (screen == Screen.Player) { SiteResume.cancel(); com.rollandostudio.universaltvcast.cast.TvCast.stop() }
        TvNav.back()
    }
    LinkEvents()
    // Texte clair sur fond sombre partout (couleur par défaut du texte et des icônes).
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Changement d'écran : fondu enchaîné, le nouvel écran arrive avec un léger zoom.
        AnimatedContent(screen, transitionSpec = {
            val home = initialState == Screen.Home || targetState == Screen.Home
            if (home && (initialState is Screen.Detail || targetState is Screen.Detail)) {
                // Accueil ↔ fiche : le bandeau s'agrandit en fiche pendant que les rangées descendent (voir HomeScreen) ;
                // l'accueil ne s'efface qu'une fois ses rangées parties.
                if (targetState is Screen.Detail) fadeIn(tween(380, delayMillis = 140)) togetherWith fadeOut(tween(260, delayMillis = 300))
                else fadeIn(tween(220)) togetherWith fadeOut(tween(260))
            } else (fadeIn(tween(320)) + scaleIn(tween(320), initialScale = 0.97f)) togetherWith fadeOut(tween(200))
        }, label = "screen") { s ->
            androidx.compose.runtime.CompositionLocalProvider(LocalScreenAnim provides this) { when (s) {
                Screen.Home -> WithMenu(s) { HomeScreen() }
                Screen.Channels -> WithMenu(s) { ChannelsScreen() }
                Screen.Search -> WithMenu(s) { SearchScreen() }
                Screen.Ambiance -> WithMenu(s) { AmbianceScreen() }
                is Screen.Detail -> WithMenu(s.from) { DetailScreen(s) }
                Screen.Settings -> WithMenu(s) { SettingsScreen() }
                Screen.Link -> PairScreen()
                is Screen.LinkPc -> PcPairScreen(s.pc)
                is Screen.Folder -> WithMenu(Screen.Home) { FolderScreen(s) }
                Screen.Player -> PlayerScreen()
                Screen.AmbiancePlay -> AmbiancePlayScreen()
            } }
        }
    }
    }
}

/** L'animation d'entrée et de sortie de l'écran en cours, pour qu'une partie de l'écran bouge à part (rangées de l'accueil). */
val LocalScreenAnim = androidx.compose.runtime.compositionLocalOf<androidx.compose.animation.AnimatedVisibilityScope?> { null }
