package com.rollandostudio.universaltvcast.lan

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.data.Downloads
import com.rollandostudio.universaltvcast.data.Profiles
import com.rollandostudio.universaltvcast.data.Resume
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.pc.Pc
import com.rollandostudio.universaltvcast.util.DelayedWrite
import com.rollandostudio.universaltvcast.util.JsonFileCache
import com.rollandostudio.universaltvcast.util.entryList
import com.rollandostudio.universaltvcast.util.objects
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Appareils du réseau déjà ouverts : on les retrouve d'un appui, sans retaper l'identifiant. Quelques octets par
 * appareil (adresse, nom, identifiant) ; le mot de passe est chiffré par une clé que seul ce téléphone détient
 * (Android Keystore) : restauré sur un autre téléphone, il est illisible et l'appli redemande simplement le mot de passe.
 */
object LanStore {
    data class Saved(val kind: LanDevice.Kind, val name: String, val host: String, val port: Int,
        val user: String? = null, val domain: String? = null, val location: String? = null, val usedAt: Long = 0L,
        val share: String? = null) {
        val key: String get() = "${kind.name}:$host:$port"
    }

    /** Assez pour un foyer : au-delà, les plus anciens sont oubliés. */
    private const val MAX = 20
    private const val PREFS = "lan"
    private const val KEY_ALIAS = "tvcast-lan"

    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        app = ctx.applicationContext
        // Autre profil : ses « vu » à lui.
        if (!switchHooked) { switchHooked = true; Profiles.onSwitch { watchWrite.flush(); watchLoaded = false; watched } }
    }
    @Volatile private var switchHooked = false

    /** Tri des dossiers (« name », « recent », « year ») et « masquer les vus », retenus d'une fois sur l'autre. */
    var sort: String
        get() = prefs.getString("sort", "name") ?: "name"
        set(v) { prefs.edit().putString("sort", v).apply() }
    /** Sens du tri : faux = croissant (A→Z, plus ancien d'abord), vrai = décroissant. */
    var sortDesc: Boolean
        get() = prefs.getBoolean("sort_desc", false)
        set(v) { prefs.edit().putBoolean("sort_desc", v).apply() }
    var hideWatched: Boolean
        get() = prefs.getBoolean("hide_watched", false)
        set(v) { prefs.edit().putBoolean("hide_watched", v).apply() }
    /** Titre, année et note sous chaque affiche ; par défaut non : l'affiche seule, comme les applis de streaming. */
    var showDetails: Boolean
        get() = prefs.getBoolean("show_details", false)
        set(v) { prefs.edit().putBoolean("show_details", v).apply() }

    fun all(): List<Saved> = runCatching {
        val a = JSONArray(prefs.getString("devices", "[]"))
        a.objects().map { o ->
            Saved(LanDevice.Kind.valueOf(o.getString("kind")), o.getString("name"), o.getString("host"), o.optInt("port", -1),
                o.optString("user").ifEmpty { null }, o.optString("domain").ifEmpty { null },
                o.optString("location").ifEmpty { null }, o.optLong("usedAt"), o.optString("share").ifEmpty { null })
        }.sortedByDescending { it.usedAt }
    }.getOrDefault(emptyList())

    fun find(kind: LanDevice.Kind, host: String, port: Int): Saved? =
        all().firstOrNull { it.kind == kind && it.host.equals(host, true) && (it.port == port || (it.port <= 0 && port <= 0)) }

    @Synchronized
    fun save(s: Saved, password: String? = null) {
        val before = all()
        val list = (listOf(s.copy(usedAt = System.currentTimeMillis())) + before.filter { it.key != s.key }).take(MAX)
        val dropped = before.map { it.key }.toSet() - list.map { it.key }.toSet()
        prefs.edit().apply {
            putString("devices", devicesJson(list))
            dropped.forEach { remove("pw:$it") }
            if (password != null) putString("pw:${s.key}", encrypt(password)) else if (s.user == null) remove("pw:${s.key}")
        }.apply()
    }

    @Synchronized
    fun forget(key: String) {
        prefs.edit().putString("devices", devicesJson(all().filter { it.key != key })).remove("pw:$key").apply()
    }

    private fun devicesJson(list: List<Saved>): String = JSONArray().apply {
        list.forEach { d ->
            put(JSONObject().put("kind", d.kind.name).put("name", d.name).put("host", d.host).put("port", d.port)
                .put("user", d.user.orEmpty()).put("domain", d.domain.orEmpty()).put("location", d.location.orEmpty())
                .put("usedAt", d.usedAt).put("share", d.share.orEmpty()))
        }
    }.toString()

    // ------------------------------------------------------------------ vu, commencé, et vidéos lancées

    /** Où l'on en est d'une vidéo du réseau (pour la mosaïque : barre d'avancement, « vu »). */
    /** [at] : quand (ms), pour fusionner avec l'autre appareil (téléphone ↔ télé) ; 0 : avant qu'on le note. */
    /**
     * [removed] : retirée de « Reprendre » à la date [at] (ici ou sur un PC relié) ; elle repart alors du début, « vu »
     * gardé. Passe à l'autre appareil comme un relevé : le plus récent gagne, et une lecture plus récente la remet.
     */
    data class Watch(val pos: Double, val dur: Double, val done: Boolean, val at: Long = 0L, val removed: Boolean = false) {
        val finished: Boolean get() = Resume.finished(pos, dur, done)
        val progress: Float? get() = if (dur > 0 && pos >= Resume.MIN && !finished) (pos / dur).toFloat() else null
        /** Où reprendre (la règle commune, [Resume]). */
        val resumeAt: Double get() = Resume.at(pos, dur, finished)
    }

    /** Où reprendre cette vidéo (sa copie téléchargée compte pour l'original), ou 0. */
    fun resumeAt(url: String): Double = watched.value[Downloads.sourceOf(url) ?: url]?.resumeAt ?: 0.0

    private const val MAX_WATCH = 800
    private val _watched = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Watch>>(emptyMap())
    @Volatile private var watchLoaded = false
    val watched: kotlinx.coroutines.flow.StateFlow<Map<String, Watch>> get() {
        // Lu sous verrou, et marqué lu seulement après : un autre fil ne voit jamais un relevé vide (qu'il écrirait).
        if (!watchLoaded) synchronized(this) {
            if (!watchLoaded) {
                _watched.value = parseWatched(prefs.getString(Profiles.key("watched"), "{}")!!)
                watchLoaded = true
            }
        }
        return _watched
    }

    /**
     * Vidéos lancées depuis le réseau : de quoi les rouvrir (« Reprendre », épisode suivant) sans le dossier. Dans un
     * fichier à part ; la clé « media » des préférences (d'avant, ou d'une sauvegarde, ou recopiée du téléphone) y est
     * reprise puis effacée.
     */
    private const val MAX_MEDIA = 300
    private val known = JsonFileCache({ if (::app.isInitialized) File(app.filesDir, "lan-media.json") else null }, MAX_MEDIA,
        legacy = { legacyMedia() }, dropLegacy = { prefs.edit().remove("media").apply() })

    private fun legacyMedia() = JSONObject(prefs.getString("media", "{}")!!).entryList().sortedBy { it.second.optLong("t") }

    /** Les vidéos retenues, au format de la clé « media » (sauvegarde, recopie vers la télé). */
    fun mediaJson(): String = JSONObject().apply { known.entries().forEach { (k, v) -> put(k, v) } }.toString()

    /** Une clé « media » vient d'être écrite dans les préférences (recopie du téléphone) : reprise tout de suite. */
    fun absorbMedia() {
        val old = runCatching { legacyMedia() }.getOrDefault(emptyList())
        old.forEach { (k, v) -> if (!known.contains(k)) known[k] = v }
        prefs.edit().remove("media").apply()
    }

    /** Retient une vidéo du réseau (et la suivante du dossier, pour « Épisode suivant »). */
    @Synchronized
    fun remember(m0: Media, device: LanDevice? = null) {
        val m = Downloads.original(m0)
        val prev = known[m.url]
        known[m.url] = JSONObject().put("title", m.title)
            .put("device", device?.name ?: prev?.optString("device").orEmpty())
            .put("host", device?.host ?: prev?.optString("host").orEmpty())
            .put("port", device?.port ?: prev?.optInt("port", -1) ?: -1)
            .put("smb", device?.kind == LanDevice.Kind.SHARE).put("mime", m.mime ?: "").put("file", m.fileName ?: "")
            .put("poster", m.posterUrl ?: "").put("backdrop", m.backdropUrl ?: "").put("logo", m.logoUrl ?: "")
            .put("season", m.season ?: -1).put("episode", m.episode ?: -1).put("next", m.nextUrl ?: "")
            .put("t", System.currentTimeMillis())
    }

    fun isLan(url: String): Boolean = known.contains(url)

    fun mediaFor(url: String): Media? {
        val o = known[url] ?: return null
        fun s(k: String) = o.optString(k).ifEmpty { null }
        // Téléchargée : la copie du téléphone (marche aussi loin du NAS).
        return Media(
            url = Downloads.local(url)?.url ?: url, title = o.optString("title"), mime = s("mime"), fileName = s("file"),
            posterUrl = s("poster"), backdropUrl = s("backdrop"), logoUrl = s("logo"),
            season = o.optInt("season", -1).takeIf { it >= 0 }, episode = o.optInt("episode", -1).takeIf { it >= 0 },
            nextUrl = s("next"),
            // Reprendre là où l'on s'était arrêté (quelques secondes avant).
            startSec = resumeAt(url),
        )
    }

    /** Nom de l'appareil d'où vient la vidéo, vide si on ne le connaît pas. */
    fun sharedBy(url: String): String = known[url]?.optString("device").orEmpty()

    /** Le même, ou à défaut son adresse (pour « … ne répond pas »). */
    fun deviceName(url: String): String = known[url]?.optString("device")?.ifEmpty { null } ?: android.net.Uri.parse(url).host.orEmpty()

    /**
     * La vidéo est-elle encore là (appareil allumé, fichier présent) ? Une vraie demande à l'appareil, pas seulement
     * « le port répond » (certains réseaux répondent à sa place). 6 s au plus ; à appeler hors du fil principal.
     */
    fun reachable(url: String): Boolean = runCatching {
        if (Downloads.local(url) != null) true
        else if (Pc.owns(url)) kotlinx.coroutines.runBlocking { Pc.reachable(url) }
        else if (url.startsWith("content:")) Smb.open(android.net.Uri.parse(url)).exists()
        else {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            try {
                c.requestMethod = "HEAD"; c.connectTimeout = 4000; c.readTimeout = 4000
                c.responseCode in 200..399 || c.responseCode == 405
            } finally { c.disconnect() }
        }
    }.getOrDefault(false)

    @Synchronized
    fun progress(url0: String, pos: Double, dur: Double, done: Boolean = false, force: Boolean = false, track: Boolean = false) {
        // Lu depuis sa copie sur le téléphone : noté pour l'original (même reprise, même « vu »).
        val url = Downloads.sourceOf(url0) ?: url0
        // Ce qu'on suit : les vidéos du réseau, les films et épisodes des services et des films libres, ce qu'on
        // a marqué « vu » à la main, et ([track]) les cartes de « Reprendre » à partager avec le PC (page d'une vidéo
        // d'un site, lien direct) ; pas chaque vidéo d'un site.
        val tracked = isLan(url) || url != url0 || force || track || watched.value.containsKey(url) ||
            Xtream.knows(url)
        if (!tracked) return
        val cur = watched.value
        val w = Watch(pos, dur, done || cur[url]?.done == true && pos < 1, System.currentTimeMillis())
        // Pendant la lecture, sur le disque au plus 30 s après ; « vu » (ou ce qu'on force) tout de suite.
        storeWatched((cur - url) + (url to w), later = !done && !force)
    }

    /** Avancement noté pendant la lecture, pas encore écrit (au plus 30 s). */
    private val watchWrite = DelayedWrite(30_000)

    /** Écrit tout de suite ce qui attend (avant une sauvegarde, une recopie vers la télé). */
    fun flush() = watchWrite.flush()

    private fun storeWatched(next: Map<String, Watch>, later: Boolean = false) {
        val kept = if (next.size > MAX_WATCH) next.entries.sortedBy { it.value.at }.drop(next.size - MAX_WATCH).associate { it.key to it.value } else next
        _watched.value = kept
        // Clé prise maintenant : un changement de profil d'ici l'écriture ne la change pas.
        val key = Profiles.key("watched")
        val write = { prefs.edit().putString(key, watchedJson(kept)).apply() }
        if (later) watchWrite.later(write) else watchWrite.now(write)
    }

    private fun parseWatched(json: String): Map<String, Watch> = runCatching {
        val o = JSONObject(json)
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { Watch(it.getDouble(0), it.getDouble(1), it.getBoolean(2), it.optLong(3), it.optBoolean(4)) } }
    }.getOrDefault(emptyMap())

    private fun watchedJson(m: Map<String, Watch>): String {
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, org.json.JSONArray().put(v.pos).put(v.dur).put(v.done).put(v.at).apply { if (v.removed) put(true) }) }
        return o.toString()
    }

    /** Où l'on en est de chaque vidéo, à envoyer à l'autre appareil. */
    fun watchedJson(): String = watchedJson(watched.value)

    /**
     * Deux relevés (celui de la télé, celui du téléphone) en un : par vidéo, le plus récent gagne. Sans date (relevés
     * d'avant), « vu » l'emporte, puis le plus avancé.
     */
    fun mergeWatchedJson(a: String?, b: String?): String {
        val x = parseWatched(a ?: "{}"); val y = parseWatched(b ?: "{}")
        val out = HashMap(x)
        y.forEach { (k, w) ->
            val c = x[k]
            if (c == null || w.at > c.at || (w.at == c.at && ((w.done && !c.done) || (w.done == c.done && w.pos > c.pos)))) out[k] = w
        }
        return watchedJson(out)
    }

    /** Les relevés de tous les profils (« watched », « watched:<profil> »), pour l'autre appareil. */
    fun allWatchedJson(): JSONObject = JSONObject().apply {
        flush()
        prefs.all.forEach { (k, v) -> if ((k == "watched" || k.startsWith("watched:")) && v is String) put(k, v) }
        put(Profiles.key("watched"), watchedJson())
    }

    /** Téléphone : les relevés de chaque profil venus de la télé rejoignent ceux du téléphone. */
    @Synchronized
    fun mergeAllWatched(o: JSONObject) {
        val mine = Profiles.key("watched")
        val e = prefs.edit()
        o.keys().forEach { k ->
            if (k != "watched" && !k.startsWith("watched:")) return@forEach
            if (k == mine) storeWatched(parseWatched(mergeWatchedJson(watchedJson(), o.getString(k))))
            else e.putString(k, mergeWatchedJson(prefs.getString(k, null), o.getString(k)))
        }
        e.apply()
    }

    /** Téléphone : ce que la télé a vu (et où elle en est) rejoint le relevé du téléphone. */
    @Synchronized
    fun mergeWatched(json: String) {
        storeWatched(parseWatched(mergeWatchedJson(watchedJson(), json)))
    }

    @Synchronized
    fun finished(url: String) { val w = watched.value[url]; progress(url, w?.pos ?: 0.0, w?.dur ?: 0.0, done = true, force = true) }

    /**
     * « Pas vu » (bouton « Vu » touché de nouveau) : on repart du début. Pas avec [progress], qui garde « vu » à la
     * position 0 (une lecture qui démarre ne doit pas l'effacer) ; daté de maintenant, pour l'emporter à la fusion
     * avec l'autre appareil.
     */
    @Synchronized
    fun unmark(url: String) {
        val cur = watched.value
        val w = cur[url] ?: return
        storeWatched((cur - url) + (url to Watch(0.0, w.dur, false, System.currentTimeMillis())))
    }

    /**
     * Retirées de « Reprendre » ici : le retrait est noté, daté de maintenant, pour que les PC reliés les retirent aussi
     * (un PC d'avant ce champ la voit revenue au début). Seulement ce qui y est suivi : le reste, le PC ne l'a pas.
     */
    @Synchronized
    fun removed(urls: Collection<String>, shared: Collection<String> = emptyList()) {
        val cur = watched.value
        val now = System.currentTimeMillis()
        val gone = urls.mapNotNull { u -> cur[u]?.let { u to tombstone(it, now) } } +
            // Clés communes des cartes (page d'un site, lien direct) : notées même sans relevé, le PC les a peut-être.
            shared.distinct().map { u -> u to (cur[u]?.let { tombstone(it, now) } ?: Watch(0.0, 0.0, false, now, removed = true)) }
        if (gone.isNotEmpty()) storeWatched(cur + gone)
    }

    /** Le relevé d'une vidéo retirée de « Reprendre » : au début, « vu » gardé. */
    fun tombstone(w: Watch, now: Long): Watch =
        if (w.finished) Watch(w.pos, w.dur, true, now, removed = true) else Watch(0.0, w.dur, false, now, removed = true)

    // ------------------------------------------------------------------ dossiers favoris

    /** Un dossier du réseau mis en favori (★) : il ressort sur l'accueil, ouvert d'un appui. */
    data class Folder(val kind: LanDevice.Kind, val host: String, val port: Int, val deviceName: String,
        val ref: String, val title: String, val share: String? = null, val location: String? = null,
        /** Personnalisation (appui long) : nom affiché, icône (« movie », « series »…), couleur ARGB. */
        val label: String? = null, val icon: String? = null, val color: Long? = null) {
        val key: String get() = "${kind.name}:$host:$port:$ref"
        /** Nom sur l'accueil : celui choisi, sinon celui du dossier. */
        val name: String get() = label?.takeIf { it.isNotBlank() } ?: title
        fun device() = LanDevice(kind, deviceName, host, port, location = location, share = share)
    }

    private const val MAX_FOLDERS = 30
    private val _folders = kotlinx.coroutines.flow.MutableStateFlow<List<Folder>>(emptyList())
    val folders: kotlinx.coroutines.flow.StateFlow<List<Folder>> get() {
        if (!loaded) synchronized(this) { if (!loaded) { _folders.value = readFolders(); loaded = true } }
        return _folders
    }
    @Volatile private var loaded = false

    private fun readFolders(): List<Folder> = runCatching {
        val a = JSONArray(prefs.getString("folders", "[]"))
        a.objects().map { o ->
            Folder(LanDevice.Kind.valueOf(o.getString("kind")), o.getString("host"), o.optInt("port", -1),
                o.getString("device"), o.getString("ref"), o.getString("title"),
                o.optString("share").ifEmpty { null }, o.optString("location").ifEmpty { null },
                o.optString("label").ifEmpty { null }, o.optString("icon").ifEmpty { null },
                if (o.has("color")) o.getLong("color") else null)
        }
    }.getOrDefault(emptyList())


    @Synchronized
    fun toggleFolder(d: LanDevice, ref: String, title: String) {
        val cur = folders.value
        val f = Folder(d.kind, d.host, d.port, d.name, ref, title, d.share, d.location)
        saveFolders(if (cur.any { it.key == f.key }) cur.filter { it.key != f.key } else (cur + f).takeLast(MAX_FOLDERS))
    }

    /** Ajoute [f] aux favoris (mis en favori sur le PC relié), s'il n'y est pas déjà. */
    @Synchronized
    fun addFolder(f: Folder) {
        val cur = folders.value
        if (cur.none { it.key == f.key }) saveFolders((cur + f).takeLast(MAX_FOLDERS))
    }

    /** Nom, icône et couleur d'un favori (vides : ceux d'origine). */
    @Synchronized
    fun customizeFolder(key: String, label: String?, icon: String?, color: Long?) {
        saveFolders(folders.value.map { if (it.key == key) it.copy(label = label?.trim()?.takeIf { l -> l.isNotEmpty() && l != it.title }, icon = icon, color = color) else it })
    }

    private fun saveFolders(next: List<Folder>) {
        _folders.value = next
        val a = JSONArray()
        next.forEach { x ->
            val o = JSONObject().put("kind", x.kind.name).put("host", x.host).put("port", x.port).put("device", x.deviceName)
                .put("ref", x.ref).put("title", x.title).put("share", x.share.orEmpty()).put("location", x.location.orEmpty())
            x.label?.let { o.put("label", it) }
            x.icon?.let { o.put("icon", it) }
            x.color?.let { o.put("color", it) }
            a.put(o)
        }
        prefs.edit().putString("folders", a.toString()).apply()
    }

    fun password(s: Saved): String? = prefs.getString("pw:${s.key}", null)?.let { runCatching { decrypt(it) }.getOrNull() }

    /**
     * Mots de passe des appareils, en clair, pour les recopier vers la télé reliée (le message est chiffré) : chaque
     * appareil les garde chiffrés avec sa propre clé, illisible ailleurs.
     */
    fun exportPasswords(): Map<String, String> = prefs.all.keys.filter { it.startsWith("pw:") }
        .mapNotNull { k -> prefs.getString(k, null)?.let { v -> runCatching { decrypt(v) }.getOrNull()?.let { k.removePrefix("pw:") to it } } }.toMap()

    /** Reçu du téléphone relié : chiffré ici avec la clé de cet appareil. */
    fun importPasswords(pw: Map<String, String>) {
        prefs.edit().apply { pw.forEach { (k, v) -> putString("pw:$k", encrypt(v)) } }.apply()
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }
}
