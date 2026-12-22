package com.rollandostudio.universaltvcast

import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.rollandostudio.universaltvcast.cast.CastService
import com.rollandostudio.universaltvcast.cast.Intake
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.PhoneEngine
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Available
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Look
import com.rollandostudio.universaltvcast.data.resumeItems
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.link.PhoneLink
import com.rollandostudio.universaltvcast.net.Http
import com.rollandostudio.universaltvcast.net.Mime
import com.rollandostudio.universaltvcast.pc.Pc
import com.rollandostudio.universaltvcast.pc.PcInvite
import com.rollandostudio.universaltvcast.ui.Nav
import com.rollandostudio.universaltvcast.ui.PcToLink
import com.rollandostudio.universaltvcast.ui.Tab
import com.rollandostudio.universaltvcast.ui.TvCastApp
import com.rollandostudio.universaltvcast.ui.TvCastTheme
import com.rollandostudio.universaltvcast.ui.WidgetKit
import com.rollandostudio.universaltvcast.ui.playNow
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.rollandostudio.universaltvcast.core.R as CoreR

/** Extensions de fichiers vidéo ou son : lus directement, sans vérifier s'il s'agit d'une page web. */
private val MEDIA_EXT = setOf("mp4", "m4v", "mkv", "webm", "ts", "m2ts", "mts", "avi", "mov", "m3u8", "m3u", "mpd",
    "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "jpg", "jpeg", "png", "webp", "gif", "heic")

class MainActivity : ComponentActivity(), SensorEventListener {
    private var lastShake = 0L
    private var shakeCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Thème sombre uniquement : icônes claires dans les barres système, quel que soit le réglage du téléphone.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        TvCast.init(this)
        // Essais (version de débogage) : une télé avec l'appli donnée par son adresse (l'émulateur ne voit pas le mDNS).
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            intent?.getStringExtra("linktv")?.split(':', limit = 4)?.takeIf { it.size == 4 }?.let { (h, p, id, n) ->
                PhoneLink.addByAddress(h, p.toInt(), id, n)
            }
        // Essais (version de débogage) : une télé DLNA par son adresse, puis une ambiance visualiseur du style donné
        // (`--es addtv 10.0.2.2 --es ambiance HIPHOP`), sans passer par les écrans.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            intent?.getStringExtra("addtv")?.let { TvCast.addByIp(it) }
            // `--es addpc 10.0.2.2:47632` : un ordinateur avec le programme Tivicast.
            intent?.getStringExtra("addpc")?.let { a -> lifecycleScope.launch { Pc.probe(a.substringBefore(':'), a.substringAfter(':').toInt()) } }
            intent?.getStringExtra("ambiance")?.let { m ->
                runCatching { com.rollandostudio.universaltvcast.cast.Ambiance.Mood.valueOf(m) }.getOrNull()?.let { mood ->
                    // `--es theme LAKES` : une ambiance photos (plus légère à dessiner qu'un visualiseur sur émulateur).
                    val th = intent.getStringExtra("theme")?.let { t -> runCatching { com.rollandostudio.universaltvcast.cast.Ambiance.Theme.valueOf(t) }.getOrNull() }
                    com.rollandostudio.universaltvcast.cast.Ambiance.setTheme(th ?: com.rollandostudio.universaltvcast.cast.Ambiance.Theme.VISUALIZER)
                    com.rollandostudio.universaltvcast.cast.Ambiance.setMood(mood)
                    // Départ dès que la télé est choisie (l'ajout par adresse prend parfois plus de 6 s au démarrage).
                    intent.getStringExtra("format")?.firstOrNull()?.let { com.rollandostudio.universaltvcast.cast.Ambiance.formatOverride = it }
                    kotlinx.coroutines.MainScope().launch {
                        repeat(60) { if (TvCast.state.value.renderer != null) { kotlinx.coroutines.delay(1500); com.rollandostudio.universaltvcast.cast.Ambiance.start(); return@launch }; kotlinx.coroutines.delay(500) }
                    }
                }
            }
        }
        if (savedInstanceState == null) handle(intent)
        setContent { TvCastTheme { TvCastApp() } }
        if (TvCast.state.value.renderers.isEmpty()) TvCast.discover()
        // Pas de demande de notifications au démarrage : elle vient au moment de la lecture, expliquée (NotificationTip).
    }

    override fun onResume() {
        super.onResume()
        // Vidéothèque de l'accueil : remise à jour discrète (au plus toutes les 6 heures).
        Videotheque.refresh()
        val sm = getSystemService(SensorManager::class.java)
        sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    override fun onPause() {
        getSystemService(SensorManager::class.java)?.unregisterListener(this)
        super.onPause()
    }

    /** Secouer le téléphone (deux secousses franches en moins d'une seconde) ouvre l'aide. */
    override fun onSensorChanged(e: SensorEvent) {
        if (!Library.shakeHelp.value || Nav.help.value) return
        val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / SensorManager.GRAVITY_EARTH
        if (g < 2.7f) return
        val now = System.currentTimeMillis()
        if (now - lastShake < 250) return
        shakeCount = if (now - lastShake < 1000) shakeCount + 1 else 1
        lastShake = now
        if (shakeCount >= 2) {
            shakeCount = 0
            Nav.help.value = true
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onStart() {
        super.onStart()
        leaving = false
        // Retour dans l'appli : on revérifie quelles télés sont allumées (rien ne passe : pas de risque de couper).
        val s = TvCast.state.value
        // Même sans télé proposée : celle qu'on vient d'allumer doit apparaître.
        if (!s.active && !s.searching) TvCast.discover()
        TvCast.watchTvs(true)
        // Télés avec l'appli : celles qui sont reliées reçoivent les réglages du téléphone dès qu'on les voit.
        PhoneLink.discover(true)
        // Ordinateurs reliés : leurs vidéos restent à jour tant que l'appli est à l'écran.
        Pc.live(true)
        com.rollandostudio.universaltvcast.lan.Presence.live(true)
    }

    override fun onStop() {
        super.onStop()
        TvCast.watchTvs(false)
        PhoneLink.discover(false)
        Pc.live(false)
        com.rollandostudio.universaltvcast.lan.Presence.live(false)
        // En petite fenêtre, la vidéo continue ; fenêtre fermée (ou appli quittée sans elle) : on met en pause.
        if (!isInPictureInPictureMode) TvCast.appHidden()
        // Nouvelle icône choisie : posée seulement quand on quitte vraiment l'appli (Accueil, autre appli, fermeture),
        // pas quand elle ouvre un sélecteur d'Android (photos, fichiers) : changer d'icône ferme la tâche en cours.
        if ((leaving || isFinishing) && !isInPictureInPictureMode && !isChangingConfigurations) Look.applyIcon()
    }

    // ------------------------------------------------------------------ image dans l'image

    /** Vidéo en cours sur le téléphone : en quittant l'appli, elle continue dans une petite fenêtre. */
    private fun pipWanted(): Boolean {
        val s = TvCast.state.value
        return s.onPhone && s.media != null && s.slides == null &&
            (s.phase == Phase.PLAYING || s.phase == Phase.BUFFERING) &&
            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    private fun pipParams(): android.app.PictureInPictureParams {
        val a = PhoneEngine.aspect.coerceIn(0.42f, 2.38f) // limites d'Android
        val ratio = android.util.Rational((a * 1000).toInt(), 1000)
        fun action(icon: Int, label: Int, act: String, code: Int) = android.app.RemoteAction(
            android.graphics.drawable.Icon.createWithResource(this, icon), getString(label), getString(label),
            android.app.PendingIntent.getService(this, 100 + code,
                Intent(this, CastService::class.java).setAction(act),
                android.app.PendingIntent.FLAG_IMMUTABLE),
        )
        val paused = TvCast.state.value.phase == Phase.PAUSED
        return android.app.PictureInPictureParams.Builder().setAspectRatio(ratio).setActions(listOf(
            action(CoreR.drawable.ic_n_rewind, CoreR.string.cd_rewind, CastService.ACTION_BACK, 1),
            action(if (paused) CoreR.drawable.ic_n_play else CoreR.drawable.ic_n_pause, CoreR.string.action_play, CastService.ACTION_TOGGLE, 2),
            action(CoreR.drawable.ic_n_forward, CoreR.string.cd_forward10, CastService.ACTION_FWD, 3),
        )).apply { if (Build.VERSION.SDK_INT >= 31) setSeamlessResizeEnabled(true) }.build()
    }

    /** L'utilisateur quitte l'appli (Accueil, appli récente) — et non une activité ouverte par l'appli. */
    private var leaving = false

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        leaving = true
        if (pipWanted()) runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val inPip = isInPictureInPictureMode
        Nav.pip.value = inPip
        // Lecture / pause : l'icône de la petite fenêtre suit.
        if (inPip) pipWatch = lifecycleScope.launch {
            TvCast.state.collect { runCatching { setPictureInPictureParams(pipParams()) } }
        } else pipWatch?.cancel()
    }

    private var pipWatch: kotlinx.coroutines.Job? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        // Rouverte depuis les applis récentes : Android redonne le lien d'origine. Ce n'est pas une nouvelle demande,
        // on ne le relance pas sur la télé.
        if (intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (widget(intent)) return
        if (titleLink(intent)) return
        if (pcLink(intent)) return
        val parsed = Intake.parse(this, intent) ?: return
        val from = referrer?.takeIf { it.scheme == "android-app" }?.host?.takeIf { it != packageName }
        val media = parsed.copy(sourceApp = from)
        val url = media.url
        // Lien sans extension de vidéo (« Partager » depuis un navigateur…) : si c'est une page web, on l'ouvre dans
        // le navigateur de l'appli, qui y repérera la vidéo, au lieu d'essayer de lire la page elle-même.
        if ((url.startsWith("http://") || url.startsWith("https://")) && Mime.ext(url) !in MEDIA_EXT) {
            lifecycleScope.launch {
                val page = withContext(Dispatchers.IO) {
                    runCatching {
                        val c = Http.open(url, media.headers, range = "bytes=0-0", connectTimeout = 5000, readTimeout = 5000)
                        try { c.contentType?.lowercase()?.startsWith("text/html") == true } finally { c.disconnect() }
                    }.getOrDefault(false)
                }
                if (page) Nav.openUrl.value = url else play(media)
            }
            return
        }
        play(media)
    }

    /**
     * Lien d'ouverture d'un titre, venu de Contrechamp : « universaltvcast://title/{movie|show}/{tmdbId} ». La fiche
     * du titre s'ouvre sur l'accueil (prête à envoyer sur la télé) ; plus disponible : l'onglet Rechercher, sur son titre.
     */
    private fun titleLink(intent: Intent?): Boolean {
        val u = intent?.data ?: return false
        if (u.scheme != "universaltvcast" || u.host != "title") return false
        val type = Available.Type.of(u.pathSegments.getOrNull(0))
        val id = u.pathSegments.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }
        if (type == null || id == null) return true
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { Available.locate(type, id) }.getOrNull() }
            if (found != null) { Nav.tab.value = Tab.HOME; Nav.openTitle.value = found; return@launch }
            val title = withContext(Dispatchers.IO) { Available.titleOf(type, id) }
            Nav.searchQuery.value = title
            Nav.tab.value = Tab.SEARCH
        }
        return true
    }

    /** QR code du programme pour ordinateur, lu par l'appareil photo : « tivicast://pair?… ». Rien n'est relié sans un oui. */
    private fun pcLink(intent: Intent?): Boolean {
        val link = intent?.dataString?.takeIf { it.startsWith("tivicast:") } ?: return false
        val invite = PcInvite.parse(link)
        if (invite != null) Nav.pcToLink.value = PcToLink(invite.name, invite = invite)
        else android.widget.Toast.makeText(this, R.string.pc_err_expired, android.widget.Toast.LENGTH_LONG).show()
        return true
    }

    /** Appui sur un widget : reprendre une vidéo, relancer une chaîne, ouvrir un site. */
    private fun widget(intent: Intent?): Boolean {
        intent ?: return false
        val key = intent.getStringExtra(WidgetKit.EXTRA_KEY)
        when (intent.action) {
            WidgetKit.ACTION_RESUME -> {
                key ?: return true
                val r = resumeItems(Library.recents.value, Library.bookmarks.value).firstOrNull { it.key == key } ?: return true
                val page = r.openUrl
                if (page != null) {
                    // Page d'un site : rouverte en arrière-plan, la vidéo part seule (l'accueil montre la reprise).
                    Nav.tab.value = Tab.HOME
                    if (Nav.resuming.value == null) { Nav.resuming.value = page; Nav.nextEpisode.value = page }
                } else r.recent?.let { playNow(it.toMedia()) }
            }
            WidgetKit.ACTION_CHANNEL -> {
                key ?: return true
                val c = Library.recents.value.firstOrNull { it.key == key && it.live } ?: return true
                val page = c.pageUrl
                if (page != null && page.startsWith("http")) Nav.openUrl.value = page
                else { playNow(c.toMedia().copy(startSec = 0.0, title = c.channelName)) }
            }
            WidgetKit.ACTION_SITE -> intent.getStringExtra(WidgetKit.EXTRA_URL)?.let { Nav.openUrl.value = it }
            // Photos et vidéos : le sélecteur d'Android s'ouvre tout de suite (voir TvCastApp).
            WidgetKit.ACTION_PICK -> { Nav.tab.value = Tab.HOME; Nav.pick.value = intent.getStringExtra(WidgetKit.EXTRA_WHAT) }
            else -> return false
        }
        return true
    }

    /** Une autre appli nous envoie une vidéo (« Caster sur la télé ») : la télé est le choix explicite. */
    private fun play(media: Media) {
        playNow(media, toTv = true)
    }

    /** Les boutons de volume du téléphone règlent le son de la télé pendant la diffusion. */
    @android.annotation.SuppressLint("RestrictedApi") // faux positif connu : surcharge publique d’Activity
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val s = TvCast.state.value
        if (s.active && !s.onPhone && (s.renderer?.rcUrl != null || s.renderer?.cast == true || TvCast.remoteHasVolume()) &&
            (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) TvCast.changeVolume(if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) 2 else -2)
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
