package com.rollandostudio.universaltvcast.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.ui.Favicons
import java.io.ByteArrayInputStream

/** Le navigateur intégré, gardé en vie quand on change d'onglet. */
@SuppressLint("SetJavaScriptEnabled")
/** Ce qui empêche la page de s'afficher, dit clairement à la place d'un écran noir. */
data class WebProblem(val kind: Kind, val url: String, val code: Int = 0) {
    enum class Kind { OFFLINE, NOT_FOUND, TIMEOUT, SSL, OTHER, BLANK }
    val host: String get() = Uri.parse(url).host?.removePrefix("www.") ?: url
}

class BrowserController(context: Context) {
    /** Sites où l'utilisateur ne veut plus voir « Vidéo pas encore repérée » (bouton « Ne plus afficher pour ce site »). */
    private val prefs = context.getSharedPreferences("browser", Context.MODE_PRIVATE)
    /** Nombre de fois où « Vidéo pas encore repérée » s'est affiché, par page. */
    private val missShown = HashMap<String, Int>()

    private fun missSite(): String = AdBlock.site(Uri.parse(url).host) ?: Uri.parse(url).host.orEmpty()
    private fun missesMuted(): Boolean = missSite() in prefs.getStringSet("miss_muted", emptySet()).orEmpty()

    /** « Ne plus afficher pour ce site ». */
    fun muteMisses() {
        notFound = false
        val site = missSite().ifEmpty { return }
        prefs.edit().putStringSet("miss_muted", prefs.getStringSet("miss_muted", emptySet()).orEmpty() + site).apply()
    }

    val sniffer = VideoSniffer()

    /**
     * Met en pause les vidéos et sons de la page : quand la lecture part sur le téléphone ou la télé, le lecteur du
     * site ne doit pas continuer derrière (deux sons, ou notre lecteur qui perd le son du téléphone).
     */
    fun pauseMedia() = mainHandler.post {
        runCatching {
            webView.evaluateJavascript(
                "(function(){function p(d){try{d.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}});" +
                    "d.querySelectorAll('iframe').forEach(function(f){try{p(f.contentDocument)}catch(e){}})}catch(e){}}p(document)})()", null)
        }
    }

    init {
        TvCast.pausePageMedia = ::pauseMedia
        AdBlock.load(context)
        sniffer.onUserPlay = { mainHandler.post { onUserPlay() } }
        sniffer.onVideoPress = { mainHandler.post { longPress = LongPress(null, video = true) } }
        // Requêtes faites par le « service worker » d'un site (il charge parfois la vidéo à la place de la page) :
        // inspectées et filtrées comme les autres, sinon ces vidéos et ces pubs passeraient inaperçues.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
        ) runCatching {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(object : ServiceWorkerClientCompat() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                    if (blocking() && AdBlock.isAd(request.url, pageSite)) {
                        noteBlocked(request.url)
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                    sniffer.inspect(request)
                    return null
                }
            })
        }
    }

    /** Envoie une vidéo trouvée sur la page au lecteur de l'appli (télé, ou téléphone). */
    fun castFound(f: Found) {
        // On retient la page (l'épisode) : l'accueil proposera d'y revenir.
        Library.advanceBookmark(f.pageUrl, image = sniffer.pageImage)
        TvCast.open(f.toMedia(sniffer))
    }

    /**
     * Passage automatique au lecteur de l'appli. Revenu sur une page dont la vidéo est encore dans le lecteur,
     * l'utilisateur peut l'y regarder sans être renvoyé au lecteur (pas de boucle).
     */
    private val autoOpened = HashSet<String>()
    /** Attente en cours : jusqu'à quand, en arrière-plan (épisode suivant) ou non, et la page d'avant. */
    private var autoUntil = 0L
    private var autoBackground = false
    private var autoFrom: String? = null
    private var autoSeenAt = 0L
    /** Appelé quand la vidéo part toute seule : l'écran de lecture s'affiche (sauf en arrière-plan, où il l'est déjà). */
    var onAutoCast: (() -> Unit)? = null
    /** Épisode suivant introuvable en arrière-plan : on montre la page pour que l'utilisateur lance la vidéo. */
    var onAutoGiveUp: (() -> Unit)? = null
    /**
     * Reprise d'un épisode qui ne démarre pas toute seule après quelques secondes (lecteur qui attend qu'on le touche) :
     * la page s'affiche pour que l'utilisateur touche la vidéo. L'attente continue : la vidéo partira dès qu'elle sera là.
     */
    var onAutoShowPage: (() -> Unit)? = null
    /** Page montrée pendant une reprise : l'écran invite à toucher la vidéo. */
    var tapToPlay by mutableStateOf(false)
    private var armedAt = 0L
    private var pageShown = false

    private fun pageKey(u: String) = u.substringBefore('#')

    /** Une vidéo de la page vient d'être lancée par l'utilisateur (lecteur du site) : direction le lecteur de l'appli. */
    private fun onUserPlay() {
        if (System.currentTimeMillis() < autoUntil) return
        // YouTube : rien ne sera repéré ; on le dit une fois par vidéo, sans attendre 15 s pour rien.
        if (isYouTube) { if (youTubeWarned.add(pageKey(url))) notFound = true; return }
        // Déjà envoyée et toujours dans le lecteur : on laisse regarder dans la page (pas de boucle). Si autre chose
        // a été lancé depuis (une chaîne…), la relancer depuis la page la renvoie au lecteur comme la première fois.
        val playing = TvCast.state.value.media?.pageUrl?.let(::pageKey)
        if (pageKey(url) in autoOpened && playing == pageKey(url)) return
        arm(background = false, waitMs = 15_000)
    }

    /** Épisode suivant, chargé sans quitter l'écran de lecture : sa vidéo partira dès qu'elle sera repérée. */
    fun playNextInBackground(next: String) {
        // Même page que celle affichée (reprise de l'épisode ouvert) : elle est rechargée, sa vidéo compte.
        autoFrom = url.takeIf { pageKey(it) != pageKey(next) }
        load(next)
        arm(background = true, waitMs = 25_000)
        // Beaucoup de lecteurs ne chargent la vidéo qu'à la lecture : on la lance dans la page (son coupé).
        for (d in listOf(2000L, 3500L, 5000L, 7000L, 10_000L, 15_000L, 20_000L)) mainHandler.postDelayed({ nudgePlayback() }, d)
    }

    private fun arm(background: Boolean, waitMs: Long) {
        autoSeenAt = 0L
        armedAt = System.currentTimeMillis()
        pageShown = false
        autoBackground = background
        autoUntil = System.currentTimeMillis() + waitMs
        mainHandler.removeCallbacks(autoCheck)
        mainHandler.post(autoCheck)
    }

    private val autoCheck: Runnable = object : Runnable {
        override fun run() {
            if (autoUntil == 0L) return
            val page = pageKey(url)
            val ready = !autoBackground || (url.isNotEmpty() && page != autoFrom?.let(::pageKey))
            val best = if (ready) sniffer.found.value.firstOrNull { !it.short && !it.silent } else null
            // Une seconde de patience après la première vidéo vue : la liste complète (toutes les qualités) arrive
            // souvent juste après un fichier en petite qualité.
            if (best != null && autoSeenAt == 0L) autoSeenAt = System.currentTimeMillis()
            val settled = best != null && System.currentTimeMillis() - autoSeenAt > 1000
            when {
                best != null && settled -> {
                    manualSearch = false
                    autoSeenAt = 0L
                    autoUntil = 0L
                    autoOpened += page
                    android.util.Log.i("TvCastWeb", "vidéo lancée : passage automatique au lecteur (${if (autoBackground) "épisode suivant" else "lecture dans la page"})")
                    restoreGesture()
                    tapToPlay = false
                    castFound(best)
                    onAutoCast?.invoke()
                }
                // Reprise : rien après 6 s, la page s'affiche (« Touche la vidéo pour la lancer ») sans arrêter l'attente.
                autoBackground && !pageShown && best == null && System.currentTimeMillis() - armedAt > 6000 -> {
                    pageShown = true
                    android.util.Log.i("TvCastWeb", "reprise : la vidéo ne part pas seule, on montre la page")
                    tapToPlay = true
                    mainHandler.postDelayed({ tapToPlay = false }, 8000)
                    onAutoShowPage?.invoke()
                    mainHandler.postDelayed(this, 400)
                }
                System.currentTimeMillis() > autoUntil -> {
                    autoUntil = 0L
                    tapToPlay = false
                    restoreGesture()
                    // Vidéo lancée (ou cherchée) par l'utilisateur et rien de repéré : on le lui dit, avec une issue.
                    // Une seule fois par page quand la vidéo est lancée (on peut vouloir la regarder sur le téléphone) ;
                    // toujours après « Chercher encore » ; jamais sur un site où l'utilisateur ne veut plus le voir.
                    if (manualSearch || !autoBackground) {
                        android.util.Log.i("TvCastWeb", "vidéo lancée mais pas repérée${if (sniffer.drm) " (DRM)" else ""}")
                        val n = missShown[pageKey(url)] ?: 0
                        if (!missesMuted() && (manualSearch || n == 0)) {
                            missShown[pageKey(url)] = n + 1
                            notFound = true
                        }
                        manualSearch = false
                    }
                    if (autoBackground && !pageShown) { android.util.Log.i("TvCastWeb", "épisode suivant : pas de vidéo repérée, on montre la page"); onAutoGiveUp?.invoke() }
                }
                else -> mainHandler.postDelayed(this, 400)
            }
        }
    }

    /** Lance la lecture dans la page (son coupé), pour que le site charge la vidéo et que l'appli la repère. */
    private fun nudgePlayback() {
        if (autoUntil == 0L || !autoBackground || sniffer.found.value.any { !it.short }) return
        runCatching {
            webView.settings.mediaPlaybackRequiresUserGesture = false
            webView.evaluateJavascript(VideoSniffer.NUDGE, null)
        }
    }

    /**
     * Appui long dans la page : de quoi envoyer la vidéo même quand l'appli ne l'a pas repérée seule. [link] : le
     * lien touché (épisode, miniature), s'il y en a un.
     */
    data class LongPress(val link: String?, val video: Boolean = false)
    var longPress by mutableStateOf<LongPress?>(null)
    /** Vidéo lancée ou cherchée, rien de repéré : l'écran le dit (avec « Chercher encore », « Signaler ce site »). */
    var notFound by mutableStateOf(false)
    private var manualSearch = false

    /** La vidéo de la page est protégée (DRM) : rien à chercher. */
    val drm: Boolean get() = sniffer.drm

    /** « Lancer cette vidéo » (appui long sur la vidéo) : celle déjà repérée part tout de suite, sinon on la cherche. */
    fun playVideoNow() {
        val best = sniffer.found.value.firstOrNull { !it.short && !it.silent }
        if (best != null) { castFound(best); onAutoCast?.invoke() } else findVideoNow()
    }

    /** « Trouver la vidéo de cette page » : la vidéo déjà repérée part ; sinon on démarre le lecteur du site (son coupé). */
    fun findVideoNow() {
        if (isYouTube) { notFound = true; return }
        notFound = false
        manualSearch = true
        runCatching { webView.settings.mediaPlaybackRequiresUserGesture = false; webView.evaluateJavascript(VideoSniffer.NUDGE, null) }
        arm(background = false, waitMs = 12_000)
        for (d in listOf(2500L, 5000L)) mainHandler.postDelayed({ if (autoUntil != 0L) runCatching { webView.evaluateJavascript(VideoSniffer.NUDGE, null) } }, d)
    }

    private fun restoreGesture() { runCatching { webView.settings.mediaPlaybackRequiresUserGesture = true } }
    /** Problème de la page en cours (erreur de chargement, page restée vide), ou null. */
    var problem by mutableStateOf<WebProblem?>(null)
    /** Signale un problème ; la barre montre l'adresse demandée (sinon elle resterait vide). */
    private fun report(p: WebProblem) {
        problem = p
        if (url.isEmpty() || url.startsWith("about:")) url = p.url
    }
    /** Site pour lequel l'utilisateur a demandé de réessayer sans bloqueur de pubs. */
    private var adsAllowedHost: String? = null
    /**
     * Pubs bloquées sur cette page ? Pas chez un service gratuit payé par la pub que l'utilisateur a ajouté à ses
     * sources (Plex refuse de lire un film tant qu'elle est bloquée). Les fenêtres surgissantes, elles, le restent.
     */
    private fun blocking(): Boolean = Library.adBlock.value && adsAllowedHost == null &&
        com.rollandostudio.universaltvcast.data.FreeServices.needsAds(pageSite).not()

    /**
     * La page a besoin du bas de l'écran : elle ne défile pas (panneau « Continuer dans le navigateur » de Plex), ou un
     * bouton y est fixé (bandeau de cookies). La barre d'onglets, qui passe sur la page, le cachait : l'écran laisse
     * alors sa hauteur libre. [tabBarCss] : hauteur de cette barre, en pixels de page.
     */
    var needsBottom by mutableStateOf(false)
        private set
    var tabBarCss = 0f
    private val bottomCheck = Runnable {
        if (!started || problem != null) { needsBottom = false; return@Runnable }
        // Mesuré comme si la page avait toute la hauteur, sinon la place laissée changerait la réponse.
        val taken = if (needsBottom) tabBarCss else 0f
        webView.evaluateJavascript(BOTTOM_CHECK.replace("TAKEN", taken.toString()).replace("BAR", tabBarCss.toString())) {
            needsBottom = it == "true"
        }
    }
    /** Refait la mesure un peu plus tard (les panneaux s'ouvrent en glissant). */
    private fun checkBottom() {
        mainHandler.removeCallbacks(bottomCheck)
        for (d in listOf(700L, 2000L, 5000L)) mainHandler.postDelayed(bottomCheck, d)
    }
    private var mainStatus = 0
    /**
     * File du fil principal de l'appli. Pas « handler » : dans le bloc de la vue web, ce nom désignerait
     * View.getHandler(), vide quand la page n'est pas à l'écran (épisode suivant chargé depuis la lecture → plantage).
     */
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var blankCheck: Runnable? = null
    var url by mutableStateOf("")
    var title by mutableStateOf("")
    var progress by mutableIntStateOf(100)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var started by mutableStateOf(false)
    /**
     * Part visible de la barre d'adresse (1 = entière, 0 = cachée) : elle suit le doigt comme l'en-tête des autres
     * écrans, se cache en descendant dans la page et revient en remontant. La barre d'onglets suit la même valeur.
     */
    var barShown by mutableFloatStateOf(1f)
    /** Hauteur de la barre d'adresse en pixels (mesurée par l'écran). */
    var barPx = 150f
    var barVisible: Boolean
        get() = barShown > 0f
        set(v) { barShown = if (v) 1f else 0f }
    /** Nombre de pubs bloquées depuis le lancement (pour le journal). */
    @Volatile var blockedCount = 0
    /** Pubs bloquées sur la page affichée, par site (pour « Signaler ce site »). */
    private val pageBlocked = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Fenêtres ou sauts vers un autre site bloqués sur la page affichée. */
    @Volatile private var jumpsBlocked = 0

    private fun noteBlocked(u: Uri) {
        blockedCount++
        pageBlocked.merge(u.host?.removePrefix("www.") ?: "?", 1, Int::plus)
    }

    /**
     * Ce que l'appli a vu sur la page, joint à « Signaler ce site » : sans ces lignes, on ne sait pas si le bloqueur de
     * pubs a arrêté le lecteur ou si la vidéo est protégée (retour du 22/12).
     */
    fun reportDetails(): String = buildString {
        val on = blocking()
        append("Bloqueur de pubs : ").append(
            when {
                !Library.adBlock.value -> "coupé"
                on -> "actif"
                else -> "suspendu sur ce site"
            }
        ).append("\n")
        val total = pageBlocked.values.sum()
        append("Pubs bloquées sur la page : ").append(total)
        if (total > 0) append(" (").append(
            pageBlocked.entries.sortedByDescending { it.value }.take(10).joinToString(", ") { "${it.key} ×${it.value}" }
        ).append(if (pageBlocked.size > 10) ", …)" else ")")
        append("\n")
        if (jumpsBlocked > 0) append("Sauts vers un autre site bloqués : ").append(jumpsBlocked).append("\n")
        append("Vidéo protégée (DRM) : ").append(if (sniffer.drm) "oui" else "non").append("\n")
        val f = sniffer.found.value
        append("Vidéos repérées : ").append(f.size)
        if (f.isNotEmpty()) append(" (").append(f.count { it.short }).append(" courtes, ").append(f.count { it.silent }).append(" sans son)")
        append("\n")
    }

    /** Page YouTube : son lecteur ne se laisse pas envoyer ailleurs (morceaux sans liste), on le dit tout de suite. */
    val isYouTube: Boolean get() = isYouTubeUrl(url)
    private val youTubeWarned = HashSet<String>()
    /** Site de la page affichée : ce qui en vient n'est jamais pris pour une pub. */
    @Volatile private var pageSite: String? = null
    /**
     * Fenêtre ou redirection vers un autre site, bloquée parce qu'elle ne venait pas d'un lien touché (pub « pop-under »
     * qui s'ouvre en touchant la vidéo) : un bandeau propose quand même de l'ouvrir.
     */
    var blockedJump by mutableStateOf<String?>(null)
    /** Dernier toucher dans la page : quand, et le lien touché s'il y en avait un. */
    private var tapAt = 0L
    private var tapLink: String? = null

    /**
     * Saut vers [target] (nouvelle fenêtre, ou la page qui part ailleurs) : accepté s'il reste sur le site visité, ou
     * s'il va là où mène le lien que l'on vient de toucher. Sinon, c'est presque toujours une pub qui détourne le
     * toucher (touche la vidéo → la page de pub s'ouvre) : bloqué, avec le bandeau « Ouvrir quand même ».
     */
    private fun jumpAllowed(target: Uri): Boolean {
        if (!Library.adBlock.value || adsAllowedHost != null) return true
        val to = AdBlock.site(target.host) ?: return true
        if (to == pageSite) return true
        if (System.currentTimeMillis() - tapAt > 4000) return false
        // Le lien sous le doigt, relu maintenant (au moment du toucher, la vue web ne l'a pas toujours encore à jour).
        val link = linkUnderFinger() ?: tapLink
        return link != null && AdBlock.site(Uri.parse(link).host) == to && !AdBlock.blocked(target)
    }

    /** Adresse du lien touché en dernier dans la page (lien texte ou image), ou null. */
    private fun linkUnderFinger(): String? = runCatching {
        val hit = webView.hitTestResult
        when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> hit.extra
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                val msg = mainHandler.obtainMessage()
                webView.requestFocusNodeHref(msg)
                msg.data.getString("url") ?: hit.extra
            }
            else -> null
        }
    }.getOrNull()

    private fun blockJump(target: String) {
        blockedCount++
        jumpsBlocked++
        android.util.Log.i("TvCastWeb", "saut vers un autre site bloqué (pas un lien touché) : ${Uri.parse(target).host}")
        blockedJump = target
        mainHandler.removeCallbacks(clearJump)
        mainHandler.postDelayed(clearJump, 6000)
    }
    private val clearJump = Runnable { blockedJump = null }

    /** « Ouvrir quand même » : le saut bloqué est chargé ici. */
    fun openBlockedJump() {
        val u = blockedJump ?: return
        blockedJump = null
        tapLink = u; tapAt = System.currentTimeMillis()
        webView.loadUrl(u)
    }
    private var lastPage: String? = null

    private companion object {
        /** Vrai si la page est bloquée sans défilement, ou si un élément à toucher est fixé sous la barre d'onglets. */
        const val BOTTOM_CHECK = "(function(){try{var h=innerHeight+TAKEN,e=document.scrollingElement||document.documentElement;" +
            "if(e.scrollHeight<=h+4)return true;" +
            "var f=function(x){var o=getComputedStyle(x).overflowY;return o=='hidden'||o=='clip'};" +
            "if(f(document.documentElement)||f(document.body)&&getComputedStyle(document.documentElement).overflowY=='visible'||" +
            "getComputedStyle(document.body).position=='fixed')return true;" +
            "var y0=innerHeight-(TAKEN?0:BAR);for(var i=0;i<4;i++)for(var j=1;j<6;j++){" +
            "var n=document.elementFromPoint(innerWidth*j/6,TAKEN?innerHeight-6-i*BAR/4:y0+6+i*BAR/4),b=false;" +
            "while(n&&n!=document.body){if(/^(BUTTON|A|INPUT|IFRAME)$/.test(n.tagName)||n.getAttribute('role')=='button')b=true;" +
            "if(b&&getComputedStyle(n).position=='fixed')return true;n=n.parentElement||(n.getRootNode()&&n.getRootNode().host)}}" +
            "return false}catch(e){return false}})()"
    }

    val webView: WebView = WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        with(settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        sniffer.userAgent = settings.userAgentString
        // Appui long sur un lien (épisode, miniature), quand la page n'a encore aucune vidéo repérée :
        // « Lancer la vidéo de ce lien ». Partout ailleurs, l'appui long reste celui du téléphone (sélection, copier).
        setOnLongClickListener { v ->
            val hit = (v as WebView).hitTestResult
            val onLink = hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE || hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            if (!onLink || sniffer.found.value.any { !it.short }) return@setOnLongClickListener false
            // Lien sous une image : l'adresse du lien est demandée à la page (l'extra est celle de l'image).
            val link = if (hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                val msg = mainHandler.obtainMessage()
                v.requestFocusNodeHref(msg)
                msg.data.getString("url")?.takeIf { it.startsWith("http") } ?: hit.extra?.takeIf { it.startsWith("http") }
            } else hit.extra?.takeIf { it.startsWith("http") }
            if (link == null) return@setOnLongClickListener false
            longPress = LongPress(link)
            true
        }
        // Chaque toucher : le lien touché (s'il y en a un) sert à reconnaître une vraie ouverture de lien d'une pub.
        setOnTouchListener { _, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_UP) { tapAt = System.currentTimeMillis(); tapLink = linkUnderFinger(); checkBottom() }
            false
        }
        setOnScrollChangeListener { v, _, y, _, oldY ->
            val dy = y - oldY
            barShown = when {
                y < 60 -> 1f
                // En bas de la page, la vue qui grandit (barres cachées) fait reculer le défilement : on l'ignore,
                // sinon les barres reviendraient d'elles-mêmes.
                dy < 0 && !v.canScrollVertically(1) -> barShown
                else -> (barShown - dy / barPx).coerceIn(0f, 1f)
            }
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        addJavascriptInterface(sniffer.Bridge(), "TvCastBridge")
        // Le script de repérage tourne aussi dans les cadres (lecteurs intégrés venant d'un autre site).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching { WebViewCompat.addDocumentStartJavaScript(this, VideoSniffer.SCRIPT, setOf("*")) }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (blocking() && AdBlock.isAd(request.url, pageSite)) {
                    noteBlocked(request.url)
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                sniffer.inspect(request)
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme
                if (scheme != "http" && scheme != "https") return true // intent://, market://… : on reste ici.
                if (blocking() && AdBlock.blocked(request.url)) { noteBlocked(request.url); return true }
                // La page part vers un autre site sans qu'on ait touché de lien (pas une redirection du serveur) :
                // la pub qui remplace l'épisode quand on touche la vidéo.
                if (request.isForMainFrame && !request.isRedirect && !jumpAllowed(request.url)) {
                    blockJump(request.url.toString()); return true
                }
                return false
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                if (!request.isForMainFrame) return
                val kind = when (error.errorCode) {
                    ERROR_HOST_LOOKUP -> if (isOffline(view.context)) WebProblem.Kind.OFFLINE else WebProblem.Kind.NOT_FOUND
                    ERROR_CONNECT -> if (isOffline(view.context)) WebProblem.Kind.OFFLINE else WebProblem.Kind.NOT_FOUND
                    ERROR_TIMEOUT -> WebProblem.Kind.TIMEOUT
                    ERROR_FAILED_SSL_HANDSHAKE -> WebProblem.Kind.SSL
                    else -> if (isOffline(view.context)) WebProblem.Kind.OFFLINE else WebProblem.Kind.OTHER
                }
                android.util.Log.i("TvCastWeb", "erreur de page ${request.url.host} : ${error.errorCode} ${error.description}")
                report(WebProblem(kind, request.url.toString()))
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) mainStatus = response.statusCode
            }

            @android.annotation.SuppressLint("WebViewClientOnReceivedSslError")
            override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                handler.cancel() // jamais de passe-droit sur un certificat invalide
                if (error.url == view.url || problem == null && Uri.parse(error.url).host == Uri.parse(view.url ?: "").host)
                    report(WebProblem(WebProblem.Kind.SSL, error.url))
            }

            override fun onPageStarted(view: WebView, u: String, favicon: Bitmap?) {
                barVisible = true
                if (!u.startsWith("about:")) pageSite = AdBlock.site(Uri.parse(u).host)
                if (!u.startsWith("about:")) {
                    if (problem?.url != u) problem = null
                    mainStatus = 0
                    if (adsAllowedHost != null && Uri.parse(u).host != adsAllowedHost) adsAllowedHost = null
                }
                blankCheck?.let { mainHandler.removeCallbacks(it) }
                newPage(u)
                if (!u.startsWith("about:")) this@BrowserController.url = u
                sniffer.pageUrl = u
                refreshNav(view)
            }

            override fun onPageFinished(view: WebView, u: String) {
                android.util.Log.i("TvCastWeb", "page chargée : ${Uri.parse(u).host} · vidéos repérées ${sniffer.found.value.size} · pubs bloquées $blockedCount")
                view.evaluateJavascript(VideoSniffer.SCRIPT, null)
                refreshNav(view)
                if (!u.startsWith("about:") && problem == null) scheduleBlankCheck(view, u)
                checkBottom()
            }

            override fun doUpdateVisitedHistory(view: WebView, u: String, isReload: Boolean) {
                if (!u.startsWith("about:")) pageSite = AdBlock.site(Uri.parse(u).host)
                // Sites « une seule page » : l'adresse change sans rechargement ; la liste doit suivre.
                newPage(u)
                if (!u.startsWith("about:")) this@BrowserController.url = u
                sniffer.pageUrl = u
                refreshNav(view)
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) { this@BrowserController.progress = newProgress }
            override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
                val host = Uri.parse(view.url ?: "").host?.removePrefix("www.") ?: return
                icon?.let { Favicons.save(view.context, host, it) }
            }
            override fun onReceivedTitle(view: WebView, t: String?) {
                this@BrowserController.title = t.orEmpty()
                // Titre nettoyé (sans le nom du site ni « Regarder maintenant : ») pour la télé et la liste.
                val host = Uri.parse(view.url ?: "").host ?: ""
                if (sniffer.pageTitle.isBlank() || sniffer.found.value.isEmpty() || !PageTitle.generic(t.orEmpty(), host))
                    sniffer.pageTitle = PageTitle.clean(t.orEmpty(), host)
            }
            /**
             * Lien « nouvel onglet » (target=_blank) touché par l'utilisateur : la page s'ouvre ici, dans le même onglet
             * (sans ça, le lien ne faisait rien : résultats de Sepia Search, catalogues…). Les fenêtres qui s'ouvrent
             * toutes seules (pubs) restent refusées. On récupère l'adresse par une vue jetable, puis on la charge ici.
             */
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
                if (!isUserGesture || isDialog || resultMsg == null) return false
                var done = false
                val temp = WebView(view.context)
                fun take(v: WebView, url: String?) {
                    if (done || url.isNullOrBlank() || url == "about:blank") return
                    done = true
                    v.stopLoading()
                    view.post { v.destroy() }
                    val u = Uri.parse(url)
                    if (u.scheme != "http" && u.scheme != "https") return
                    if (blocking() && AdBlock.blocked(u)) { noteBlocked(u); return }
                    // Fenêtre ouverte en touchant autre chose qu'un lien vers ce site (la vidéo…) : pub « pop-under ».
                    if (!jumpAllowed(u)) { blockJump(url); return }
                    android.util.Log.i("TvCastWeb", "lien « nouvel onglet » ouvert ici : ${u.host}")
                    view.loadUrl(url)
                }
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean { take(v, request.url.toString()); return true }
                    override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) = take(v, url)
                }
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: run { temp.destroy(); return false }
                transport.webView = temp
                resultMsg.sendToTarget()
                return true
            }
        }
    }

    private fun isOffline(ctx: Context): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Page chargée mais rien à l'écran (ni texte, ni image, ni lecteur) au bout de quelques secondes : le plus
     * souvent un script bloqué ou un site qui refuse les navigateurs intégrés. On le dit, avec des solutions.
     */
    private fun scheduleBlankCheck(view: WebView, u: String, delay: Long = 4000) {
        blankCheck?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (view.url != u || problem != null || !started) return@Runnable
            view.evaluateJavascript(
                // Texte et médias de la page… et ce que contiennent ses composants web (contenu « isolé », que ni
                // innerText ni querySelectorAll ne voient : Internet Archive est fait ainsi).
                "(function(){var b=document.body;if(!b)return 0;" +
                    "var n=(b.innerText||'').trim().length+document.querySelectorAll('img,video,iframe,canvas,svg,embed,object').length;" +
                    "if(n)return n;var a=document.querySelectorAll('*');for(var i=0;i<a.length;i++){if(a[i].shadowRoot)return 1;}" +
                    "return 0;})()"
            ) { v ->
                if (v?.trim('"')?.toIntOrNull() == 0 && view.url == u && problem == null) {
                    android.util.Log.i("TvCastWeb", "page vide : ${Uri.parse(u).host} (statut $mainStatus)")
                    report(WebProblem(WebProblem.Kind.BLANK, u, mainStatus))
                }
            }
        }
        blankCheck = r
        mainHandler.postDelayed(r, delay)
    }

    /** Revérifie tout de suite que la page affichée n'est pas vide (retour sur l'onglet). */
    fun checkBlankNow() {
        val u = webView.url ?: return
        if (!started || problem != null || u.startsWith("about:") || progress < 100) return
        scheduleBlankCheck(webView, u, delay = 600)
    }

    fun retry(withoutAds: Boolean = false) {
        val p = problem ?: return
        if (withoutAds) adsAllowedHost = Uri.parse(p.url).host
        problem = null
        if (webView.url == p.url) webView.reload() else webView.loadUrl(p.url)
    }

    /** Nouvelle page (adresse différente, hors #ancre) : on oublie les vidéos de la précédente. */
    private fun newPage(u: String) {
        // On ignore l'ancre et les paramètres de position (?t=…) que certains lecteurs ajoutent en cours de lecture.
        val page = u.substringBefore('#').replace(Regex("([?&])(t|time|start|pos|position)=[^&]*&?"), "$1").trimEnd('?', '&')
        if (page != lastPage) {
            sniffer.reset()
            pageBlocked.clear()
            jumpsBlocked = 0
            // Série suivie : ouvrir un épisode plus loin fait avancer le marque-page.
            Library.advanceBookmark(u, onlyForward = true)
        }
        lastPage = page
    }

    private fun refreshNav(v: WebView) {
        canGoBack = v.canGoBack()
        canGoForward = v.canGoForward()
    }

    /** Retour à la page d'accueil du navigateur (favoris, séries en cours). */
    fun goHome() {
        needsBottom = false
        problem = null
        started = false
        url = ""
        title = ""
        sniffer.reset()
        webView.loadUrl("about:blank")
    }

    fun load(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val target = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            !t.contains(' ') && t.contains('.') -> "https://$t"
            else -> "https://duckduckgo.com/?q=" + Uri.encode(t)
        }
        started = true
        problem = null
        barVisible = true
        webView.loadUrl(target)
    }
}

/** youtube.com, m.youtube.com, music.youtube.com, youtu.be, youtube-nocookie.com. */
fun isYouTubeUrl(u: String): Boolean {
    val h = runCatching { Uri.parse(u).host }.getOrNull()?.lowercase() ?: return false
    return listOf("youtube.com", "youtu.be", "youtube-nocookie.com").any { h == it || h.endsWith(".$it") }
}
