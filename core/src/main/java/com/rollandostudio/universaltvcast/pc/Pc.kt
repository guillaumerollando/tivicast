package com.rollandostudio.universaltvcast.pc

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.cast.SubSource
import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Look
import com.rollandostudio.universaltvcast.data.OpenSources
import com.rollandostudio.universaltvcast.data.Profiles
import com.rollandostudio.universaltvcast.data.Watchlist
import com.rollandostudio.universaltvcast.data.Supporter
import com.rollandostudio.universaltvcast.data.orderedFavorites
import com.rollandostudio.universaltvcast.data.siteItems
import com.rollandostudio.universaltvcast.lan.LanBrowser
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanEntry
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Smb
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.net.Http
import com.rollandostudio.universaltvcast.net.NsdWatch
import com.rollandostudio.universaltvcast.core.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Les ordinateurs qui ont le programme Tivicast : les trouver, s'y relier (QR code ou code tapé), garder la liste de
 * leurs vidéos à jour en direct, et obtenir de quoi les lire. Rien ne passe par Internet.
 *
 * Un PC relié est un appareil du réseau comme un autre ([LanDevice.Kind.PC], [LanDevice.host] : son identifiant), retenu
 * par [LanStore] ; sa clé y est chiffrée comme un mot de passe, et recopiée avec eux vers la télé reliée.
 */
object Pc {
    private const val TAG = "TvCastPc"
    private const val SERVICE = "_tivicast-pc._tcp"

    /** Un PC vu sur le réseau. */
    data class Found(val id: String, val name: String, val host: String, val port: Int)
    enum class Status { CONNECTING, ONLINE, PAUSED, OFFLINE, REMOVED }

    private lateinit var app: Context
    private var authority = ""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _found = MutableStateFlow<List<Found>>(emptyList())
    val found: StateFlow<List<Found>> = _found
    private val _status = MutableStateFlow<Map<String, Status>>(emptyMap())
    /** Où en est chaque PC relié, tant que l'appli est à l'écran. */
    val status: StateFlow<Map<String, Status>> = _status
    private val _changes = MutableStateFlow(0)
    /** Monte à chaque changement dans la liste d'un PC : un dossier ouvert se remet à jour. */
    val changes: StateFlow<Int> = _changes

    fun init(ctx: Context) {
        app = ctx.applicationContext
        authority = app.packageName + ".pc"
        com.rollandostudio.universaltvcast.net.Images.fallback = ::pcImage
    }

    /**
     * L'image d'une vidéo de l'historique, chargée par un PC relié (/v1/poster), quand le téléphone n'arrive pas à la
     * charger lui-même (site qui refuse son navigateur) : la même que sur le PC. Rien sans PC relié à l'écoute, ou avec un
     * PC d'avant (« introuvable »).
     */
    private suspend fun pcImage(url: String): ByteArray? {
        if (!url.startsWith("http")) return null
        for ((id, st) in _status.value) {
            if (st != Status.ONLINE || !isOwn(id)) continue
            val b64 = try {
                ask(id, "POST", "/v1/poster", JSONObject().put("url", url).put("profile", Profiles.current.value), wait = 30_000).optString("image")
            } catch (e: PcError) { Log.i(TAG, "image non rendue par le PC : ${e.code}"); continue }
            runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return null
    }

    /**
     * L'image tirée d'une vidéo du PC par le PC lui-même (POST /v1/poster avec sa clé), celle de sa carte « Reprendre »
     * quand TMDB n'a pas d'image de fond : la carte d'ici a la même. Null : PC éteint, ou PC d'avant (« introuvable »).
     */
    suspend fun still(url: String): ByteArray? {
        if (!owns(url)) return null
        val seg = Uri.parse(url).pathSegments
        val id = seg.getOrNull(0) ?: return null
        val video = seg.getOrNull(1) ?: return null
        if (_status.value[id] != Status.ONLINE || !isOwn(id)) return null
        val b64 = try {
            ask(id, "POST", "/v1/poster", JSONObject().put("key", "pc:$video").put("profile", Profiles.current.value), wait = 30_000).optString("image")
        } catch (e: PcError) { Log.i(TAG, "image du fichier non rendue par le PC : ${e.code}"); return null }
        return runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** Ce qu'il faut dire à l'écran pour cette erreur (texte sans argument, sauf [R.string.pc_err_other] : le code). */
    fun message(e: PcError): Int = when (e.code) {
        PcError.UNREACHABLE -> R.string.pc_err_off
        "partage_en_pause" -> R.string.pc_err_paused
        PcError.NOT_LINKED, PcError.REMOVED -> R.string.pc_err_removed
        "disque_absent" -> R.string.pc_err_disk
        "introuvable", "fichier_introuvable" -> R.string.pc_err_gone
        "dossier_introuvable", "acces_refuse" -> R.string.pc_err_folder
        "code_incorrect" -> R.string.pc_err_code
        "appairage_ferme", "appairage_expire", "trop_d_essais" -> R.string.pc_err_expired
        "version_trop_ancienne" -> R.string.pc_err_update
        else -> R.string.pc_err_other
    }

    // ------------------------------------------------------------------ PC reliés

    fun saved(id: String): LanStore.Saved? = LanStore.find(LanDevice.Kind.PC, id, -1)
    private fun linked(): List<LanStore.Saved> = LanStore.all().filter { it.kind == LanDevice.Kind.PC }
    fun device(s: LanStore.Saved) = LanDevice(LanDevice.Kind.PC, s.name, s.host, location = s.location)

    /** Dernière adresse qui a répondu, par PC. */
    private val clients = ConcurrentHashMap<String, PcClient>()

    /** Joint le PC : la connexion déjà ouverte, sinon la première de ses adresses connues qui répond. */
    private suspend fun client(id: String): PcClient = withContext(Dispatchers.IO) {
        clients[id]?.let { return@withContext it }
        val s = saved(id) ?: throw PcError(PcError.NOT_LINKED)
        val key = LanStore.password(s)
        val at = PcAddress.decode(s.location)
        if (s.user == null || key == null || at?.print == null) throw PcError(PcError.NOT_LINKED)
        // L'annonce sur le réseau d'abord : elle suit un changement d'adresse.
        val seen = _found.value.firstOrNull { it.id == id }
        val port = seen?.port ?: at.port
        val hosts = (listOfNotNull(seen?.host) + at.hosts).distinct()
        val c = firstAnswer(hosts, port, at.print) { h -> PcClient(h, port, at.print, "${s.user}.$key") }
        if (at.hosts.firstOrNull() != c.host || at.port != port)
            LanStore.save(s.copy(location = PcAddress((listOf(c.host) + hosts).distinct().take(6), port, at.print).encode()))
        clients[id] = c
        c
    }

    /** Essaie toutes les adresses en même temps, garde la première qui répond avec le bon certificat. */
    private suspend fun firstAnswer(hosts: List<String>, port: Int, print: String, make: (String) -> PcClient): PcClient {
        val answers = Channel<PcClient?>(hosts.size)
        val jobs = hosts.map { h ->
            scope.launch {
                answers.send(runCatching { PcClient(h, port, print).call("GET", "/v1/info", readTimeout = 5000); make(h) }
                    .onFailure { Log.i(TAG, "$h:$port ne répond pas : ${it.message}") }.getOrNull())
            }
        }
        try {
            repeat(hosts.size) { answers.receive()?.let { return it } }
        } finally { jobs.forEach { it.cancel() } }
        throw PcError(PcError.UNREACHABLE)
    }

    /** Une demande au PC ; s'il a changé d'adresse ou redémarré, un second essai par une connexion neuve. */
    internal suspend fun ask(id: String, method: String, path: String, body: JSONObject? = null, wait: Int = 15_000): JSONObject = withContext(Dispatchers.IO) {
        try {
            val fresh = !clients.containsKey(id)
            val c = client(id)
            try { c.call(method, path, body, wait) } catch (e: PcError) {
                if (e.code != PcError.UNREACHABLE || fresh) throw e
                clients.remove(id, c)
                client(id).call(method, path, body, wait)
            }
        } catch (e: PcError) {
            if (e.code == PcError.UNREACHABLE) clients.remove(id)
            if (e.needsLink) set(id, Status.REMOVED)
            throw e
        }
    }

    private fun set(id: String, s: Status) = _status.update { it + (id to s) }

    // ------------------------------------------------------------------ relier

    /** Relie avec le QR code (déjà lu). Lève [PcError]. */
    suspend fun link(i: PcInvite): LanDevice = withContext(Dispatchers.IO) {
        val c = firstAnswer(i.address.hosts, i.address.port, i.address.print!!) { PcClient(it, i.address.port, i.address.print) }
        val r = c.call("POST", "/v1/pair", me().put("secret", i.secret))
        keep(PcInvite.pairedId(r, i.id), r, PcAddress((listOf(c.host) + i.address.hosts).distinct(), i.address.port, i.address.print))
    }

    /** Relie avec le code tapé : chacun prouve à l'autre qu'il le connaît, sans l'envoyer. Lève [PcError]. */
    suspend fun link(pc: Found, code: String): LanDevice = withContext(Dispatchers.IO) {
        val first = PcClient(pc.host, pc.port, null)
        first.call("GET", "/v1/info")
        val print = first.seenPrint ?: throw PcError("erreur_interne")
        val c = PcClient(pc.host, pc.port, PcCrypto.b64(print))
        val key = PcCrypto.codeKey(code, print)
        val nonce = PcCrypto.random()
        val r = c.call("POST", "/v1/pair", me().put("nonce", nonce).put("proof", PcCrypto.proof(key, "phone", nonce)))
        // Le PC doit prouver à son tour qu'il connaît le code : sinon, ce n'est pas lui, et on n'enregistre rien.
        if (!java.security.MessageDigest.isEqual(r.optString("proof").toByteArray(), PcCrypto.proof(key, "pc", nonce).toByteArray()))
            throw PcError("code_incorrect")
        keep(PcInvite.pairedId(r, pc.id), r, PcAddress(listOf(pc.host), pc.port, PcCrypto.b64(print)))
    }

    private fun me(): JSONObject {
        val prefs = app.getSharedPreferences("link_pc", Context.MODE_PRIVATE)
        val install = prefs.getString("id", null) ?: PcCrypto.random().also { prefs.edit().putString("id", it).apply() }
        val name = runCatching { android.provider.Settings.Global.getString(app.contentResolver, android.provider.Settings.Global.DEVICE_NAME) }
            .getOrNull()?.ifBlank { null } ?: Build.MODEL
        return JSONObject().put("name", name.take(60)).put("platform", "android").put("installId", install)
    }

    private fun keep(id: String, r: JSONObject, at: PcAddress): LanDevice {
        clients.remove(id); asked.remove(id); withProfiles.remove(id); _profilePcs.update { it - id }
        LanStore.save(LanStore.Saved(LanDevice.Kind.PC, r.optString("name").ifEmpty { "PC" }, id, -1, user = r.getString("device"),
            location = at.encode()), r.getString("key"))
        _status.update { it - id }
        setOwn(id, true)
        val d = device(saved(id)!!)
        // Ses films remplissent l'accueil tout de suite : c'est pour ça qu'on l'a relié (réglable dans Sources).
        if (!Videotheque.isRoot(d, null)) Videotheque.toggle(d, null, d.name) else Videotheque.refresh(force = true, only = rootKey(id))
        if (live) follow()
        return d
    }

    /**
     * Les PC reliés sur cet appareil même. Sur la télé, les autres viennent du téléphone, avec sa clé : ils partent quand
     * le téléphone les oublie, alors que ceux-ci restent à chaque recopie (voir link/Snapshot).
     */
    fun own(ctx: Context): Set<String> = ctx.getSharedPreferences("link_pc", Context.MODE_PRIVATE).getStringSet("own", null).orEmpty().toSet()
    fun isOwn(id: String) = id in own(app)
    private fun setOwn(id: String, on: Boolean) = app.getSharedPreferences("link_pc", Context.MODE_PRIVATE).edit()
        .putStringSet("own", if (on) own(app) + id else own(app) - id).apply()

    /** « Oublier » : le PC est prévenu s'il répond, et tout ce qu'on savait de lui est effacé. */
    fun forget(id: String) {
        val c = clients.remove(id)
        val s = saved(id)
        unfollow(id)
        asked.remove(id)
        if (s != null) {
            val key = LanStore.password(s)
            val at = PcAddress.decode(s.location)
            LanStore.forget(s.key)
            scope.launch {
                runCatching {
                    (c ?: at?.print?.let { p -> firstAnswer(at.hosts, at.port, p) { PcClient(it, at.port, p, "${s.user}.$key") } })?.call("DELETE", "/v1/pair")
                }
            }
        }
        Videotheque.roots.value.filter { it.kind == LanDevice.Kind.PC && it.host == id }.forEach { Videotheque.remove(it.key) }
        LanStore.folders.value.filter { it.kind == LanDevice.Kind.PC && it.host == id }.forEach { LanStore.toggleFolder(it.device(), it.ref, it.title) }
        catalogs.remove(id); file(id).delete()
        setOwn(id, false)
        sourcePrefs.edit().remove("seen:$id").remove("ids:$id").remove("home:$id").apply()
        _status.update { it - id }
    }

    // ------------------------------------------------------------------ liste des vidéos

    private val catalogs = ConcurrentHashMap<String, PcCatalog>()
    private fun file(id: String) = File(File(app.filesDir, "pc").apply { mkdirs() }, "$id.json")

    /** Ce qu'on sait déjà de ce PC, sans rien lui demander ; null si on ne l'a jamais lu. */
    fun known(id: String): PcCatalog? = catalogs[id] ?: runCatching {
        file(id).takeIf { it.exists() }?.let { PcCatalog().merge(JSONObject(it.readText())) }
    }.getOrNull()?.also { catalogs[id] = it }

    private val syncing = ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    /** Met la liste à jour (le PC n'envoie que ce qui a changé). Vrai si quelque chose a changé. */
    private suspend fun sync(id: String): Boolean {
        val m = syncing.getOrPut(id) { kotlinx.coroutines.sync.Mutex() }
        m.lock()
        try {
            val old = known(id) ?: PcCatalog()
            val o = ask(id, "GET", "/v1/catalog?epoch=${Http.enc(old.epoch)}&since=${old.seq}")
            val next = old.merge(o)
            val same = next.folders == old.folders && next.items == old.items
            catalogs[id] = next
            if (same && next.seq == old.seq && next.epoch == old.epoch) return false
            withContext(Dispatchers.IO) {
                val f = file(id); val tmp = File(f.path + ".tmp")
                runCatching { tmp.writeText(next.toJson().toString()); tmp.renameTo(f) }
            }
            if (same) return false
            _changes.update { it + 1 }
            return true
        } finally { m.unlock() }
    }

    /** Quand ce PC a été interrogé par [list] pour la dernière fois (System.nanoTime), qu'il ait répondu ou non. */
    private val asked = ConcurrentHashMap<String, Long>()
    private const val ASK_AGAIN = 30_000_000_000L

    /**
     * Le contenu d'un dossier. Ce qu'on sait déjà vient tout de suite quand le PC est suivi en direct ; sinon on lui
     * demande, et s'il ne répond pas on montre ce qu'on savait. Lève [PcError] si on ne sait rien, ou plus relié.
     * Une seule demande pour tous les dossiers parcourus à la suite : un PC éteint ne fait pas attendre à chacun.
     * [all] : même les vidéos d'un disque débranché (l'accueil les garde).
     */
    suspend fun list(d: LanDevice, ref: String, all: Boolean = false): List<LanEntry> {
        val justAsked = asked[d.host]?.let { System.nanoTime() - it < ASK_AGAIN } == true
        if (known(d.host) == null || (_status.value[d.host] != Status.ONLINE && !justAsked)) try {
            // ([all] : c'est l'inventaire de l'accueil lui-même qui demande.)
            val changed = sync(d.host)
            asked[d.host] = System.nanoTime()
            if (changed && !all) Videotheque.refresh(force = true, only = rootKey(d.host))
        } catch (e: PcError) {
            if (e.needsLink || known(d.host) == null) throw e
            asked[d.host] = System.nanoTime()
        }
        return known(d.host)!!.list(d, ref, all)
    }

    // ------------------------------------------------------------------ en direct

    @Volatile private var live = false
    private val followers = ConcurrentHashMap<String, Job>()
    private val sockets = ConcurrentHashMap<String, PcSocket>()
    /** Réveille l'attente de ce PC-là, et de lui seul. */
    private val retries = ConcurrentHashMap<String, Channel<Unit>>()
    private fun retry(id: String): Channel<Unit> = retries.getOrPut(id) { Channel(Channel.CONFLATED) }

    private val watch by lazy {
        NsdWatch(app, SERVICE) { s ->
            val pc = Found(s["id"] ?: return@NsdWatch, s["n"]?.ifEmpty { null } ?: s.name, s.host, s["p"]?.toIntOrNull() ?: s.port)
            add(pc)
        }
    }

    private fun add(pc: Found) {
        val before = _found.value.firstOrNull { it.id == pc.id }
        _found.update { f -> f.filter { it.id != pc.id } + pc }
        // Il vient de s'allumer, ou de changer d'adresse : on n'attend pas le prochain essai.
        if (before != pc) { clients.remove(pc.id); asked.remove(pc.id) }
        if (_status.value[pc.id] == Status.OFFLINE) retry(pc.id).trySend(Unit)
    }

    /** Un PC donné par son adresse (réseau qui bloque les annonces, essais) ; null si ce n'en est pas un. */
    suspend fun probe(host: String, port: Int = 47632): Found? = withContext(Dispatchers.IO) {
        runCatching {
            val o = PcClient(host, port, null).call("GET", "/v1/info", readTimeout = 4000)
            Found(o.getString("id"), o.getString("name"), host, port).also { add(it) }
        }.getOrNull()
    }

    /** L'appli est à l'écran ou non : à l'écran, les PC reliés préviennent des changements ; sinon rien ne reste ouvert. */
    fun live(on: Boolean) {
        live = on
        runCatching { watch.on(on) }
        if (on) { _status.update { m -> m.filterValues { it == Status.REMOVED } }; follow() } else unfollow()
    }

    @Synchronized
    private fun follow() {
        for (s in linked()) if (followers[s.host]?.isActive != true) {
            // Inscrit avant de partir : le suivi vérifie qu'il est toujours celui de ce PC ([current]).
            val job = scope.launch(start = CoroutineStart.LAZY) { follow(s.host, coroutineContext[Job]!!) }
            followers[s.host] = job
            job.start()
        }
    }

    /** Arrête le suivi de ce PC (null : de tous). */
    @Synchronized
    private fun unfollow(id: String? = null) {
        for (k in if (id != null) listOf(id) else followers.keys + sockets.keys) {
            followers.remove(k)?.cancel()
            sockets.remove(k)?.close()
        }
    }

    /** Ce suivi est-il toujours le bon ? Appli quittée puis rouverte, l'ancien peut finir après le début du nouveau. */
    private fun current(id: String, me: Job) = live && followers[id] === me

    /** Retient la liaison de ce suivi, pour pouvoir la couper ; faux s'il a été remplacé pendant qu'elle s'ouvrait. */
    @Synchronized
    private fun hold(id: String, me: Job, ws: PcSocket): Boolean = current(id, me).also { if (it) sockets[id] = ws }

    private val WAITS = longArrayOf(1000, 2000, 5000, 15_000)

    private suspend fun follow(id: String, me: Job) = coroutineScope {
        var tries = 0
        while (isActive && current(id, me)) {
            if (_status.value[id] != Status.OFFLINE) set(id, Status.CONNECTING)
            try {
                val c = client(id)
                // La liaison d'abord, la liste ensuite : rien de ce qui change entre les deux n'est perdu.
                val ws = PcSocket(c, "/v1/events")
                if (!hold(id, me, ws)) { ws.close(); return@coroutineScope }
                var feed: Job? = null
                var told: Job? = null
                try {
                    refresh(id)
                    feed = launch { give(id) }
                    // Ce que ce téléphone passe sur une télé : le PC le montre, et lâche la télé qu'il prend.
                    told = launch { PcAnnounce.follow(id) }
                    while (isActive) {
                        val e = JSONObject(ws.next())
                        tries = 0
                        when (e.optString("type")) {
                            "hello" -> set(id, if (e.optBoolean("paused")) Status.PAUSED else Status.ONLINE)
                            "sharing_paused" -> set(id, Status.PAUSED)
                            "sharing_resumed" -> { set(id, Status.ONLINE); refresh(id); feed?.cancel(); feed = launch { give(id) } }
                            "history_changed" -> history[id]?.trySend(Unit)
                            "profiles_changed" -> profilesTick[id]?.trySend(Unit)
                            "look_changed" -> lookTick[id]?.trySend(Unit)
                            "watchlist_changed" -> watchTick[id]?.trySend(Unit)
                            "sources_changed" -> sourcesTick[id]?.trySend(Unit)
                            "home_changed" -> homeTick[id]?.trySend(Unit)
                            "cast_changed" -> PcRemote.changed(id)
                            "device_removed" -> throw PcError(PcError.REMOVED)
                            "pc_stopping", "pc_sleeping" -> Unit // la liaison va se fermer : on verra bien s'il revient
                            "resync", "catalog_changed", "folder_added", "folder_removed", "folder_unavailable", "folder_available" -> refresh(id)
                        }
                    }
                } finally { feed?.cancel(); told?.cancel(); sockets.remove(id, ws); ws.close() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "liaison coupée : ${e.message}")
                // Coupée par nous : l'état du PC est l'affaire du suivi qui a pris la place.
                if (!current(id, me)) return@coroutineScope
                clients.remove(id)
                if ((e as? PcError)?.needsLink == true || (e as? PcSocket.Closed)?.code == 4001) { set(id, Status.REMOVED); return@coroutineScope }
                set(id, Status.OFFLINE)
            }
            // De plus en plus espacé, sauf si le PC se montre sur le réseau entre-temps.
            withTimeoutOrNull(WAITS[tries.coerceAtMost(WAITS.lastIndex)]) { retry(id).receive() }
            tries++
        }
    }

    private suspend fun refresh(id: String) {
        // En pause, le PC ne donne plus sa liste : on garde celle qu'on a.
        val changed = try { sync(id) } catch (e: PcError) { if (e.code == "partage_en_pause") { set(id, Status.PAUSED); return } else throw e }
        if (changed) Videotheque.refresh(force = true, only = rootKey(id))
    }

    /**
     * Les chaînes de ce téléphone, données au PC pour qu'il les montre aussi : à la liaison, puis à chaque changement (liste,
     * favori, chaîne cachée). Elles ne partent que si le PC ne les a pas déjà. Pas depuis un profil enfant, ni depuis une
     * télé qui tient ce PC du téléphone : c'est lui qui les donne.
     */
    private suspend fun giveChannels(id: String) {
        if (!isOwn(id)) return
        // L'heure ne change que quand on relance une chaîne ; la place dans la vidéo, elle, bouge sans cesse : ignorée.
        val seen = Library.recents.map { l -> l.filter { it.live }.map { it.copy(pos = 0.0, dur = 0.0, done = false) } }.distinctUntilChanged()
        combine(Library.favChannels, seen, IptvStore.lists, IptvStore.hidden, Profiles.isKid) { favs, recents, _, hidden, kid -> if (kid) null else Triple(favs, recents, hidden) }
            .collectLatest { now ->
                val (favs, recents, hidden) = now ?: return@collectLatest
                delay(1500) // plusieurs favoris d'affilée : un seul envoi
                try {
                    val fav = favs.mapTo(HashSet()) { it.url }
                    val list = IptvStore.channelsWith(favs, recents, hidden).take(PcChannels.MAX)
                        .map { if (it.logo == null && (it.url in fav || it.group == null)) it.copy(logo = IptvStore.logoFor(it.name, it.url)) else it }
                    // Une chaîne regardée qui est aussi dans une liste n'y figure qu'une fois : retrouvée par son adresse ou son nom.
                    val byUrl = recents.asReversed().associateBy { it.url } // la plus récente l'emporte
                    val byName = recents.asReversed().associateBy { IptvStore.channelKey(it.channelName) } - ""
                    val mine = list.mapNotNull { c -> (byUrl[c.url] ?: byName[IptvStore.channelKey(c.name)])?.let { c.url to it } }
                    val watched = mine.associate { (u, r) -> u to r.time }
                    // Le nom donné à une chaîne regardée (« Renommer »), et les chaînes masquées, pour les réafficher du PC.
                    val labels = mine.mapNotNull { (u, r) -> r.channel?.takeIf { it.isNotBlank() }?.let { u to it } }.toMap()
                    val masked = if (hidden.isEmpty()) emptyList() else IptvStore.allChannels().filter { it.url in hidden }.take(PcChannels.MAX)
                    val extra = PcChannels.Extra(watched, labels, masked, IptvStore.guideUrls())
                    val hash = PcChannels.hash(list, fav, extra)
                    if (ask(id, "GET", "/v1/channels").optString("hash") == hash) return@collectLatest
                    ask(id, "PUT", "/v1/channels", PcChannels.json(list, fav, hash, extra), wait = 60_000)
                    Log.i(TAG, "chaînes données au PC : ${list.size}")
                } catch (e: PcError) {
                    Log.i(TAG, "chaînes non données : ${e.code}") // « introuvable » : programme du PC d'avant les chaînes
                }
            }
    }

    private suspend fun give(id: String) = coroutineScope {
        launch { giveChannels(id) }
        launch { giveLibrary(id) }
        launch { shareHistory(id) }
        launch { shareProfiles(id) }
        launch { shareLook(id) }
        launch { shareWatchlist(id) }
        launch { takeSources(id) }
        launch { takeHome(id) }
        launch { PcRemote.watch(id) } // ce que le PC passe sur une télé
        Unit
    }

    /**
     * Les abonnements et les disques réseau de ce téléphone, pour que le PC montre et lise aussi leurs films. Mêmes règles
     * que les chaînes. La liaison est chiffrée, et le PC efface tout quand on l'oublie.
     */
    private suspend fun giveLibrary(id: String) {
        if (!isOwn(id)) return
        // Les favoris de l'accueil partent avec : un changement de l'un d'eux suffit à renvoyer.
        val favs = combine(LanStore.folders, Library.favChannels, Library.bookmarks, Ambiance.presets, Library.favOrder) { a, b, c, d, e -> listOf(a, b, c, d, e) }
        // Le pack soutien part avec : acheté (ou remboursé) ici, il s'ouvre (ou se referme) aussi sur le PC.
        // Les sources ouvertes et les films libres aussi : ajoutés ou retirés ici, ils le sont sur le PC.
        val applied = combine(sourcesApplied, homeApplied, favs, Supporter.unlocked,
            combine(OpenSources.on, com.rollandostudio.universaltvcast.data.Xtream.freeOn) { a, b -> a to b }) { a, b, c, d, e -> listOf(a, b, c, d, e) }
        combine(IptvStore.lists, Videotheque.items, Videotheque.roots, Profiles.isKid, applied) { lists, items, roots, kid, _ -> if (kid) null else Triple(lists, items, roots) }
            .collectLatest { now ->
                val (lists, items, roots) = now ?: return@collectLatest
                delay(2500) // l'inventaire d'un NAS arrive par morceaux
                try {
                    val o = PcShare.library(com.rollandostudio.universaltvcast.data.Xtream.accounts(lists, false), Videotheque.visible(items, roots), roots,
                        lists, pcIds(id), sourcesSeen(id), LanStore.folders.value,
                        homeReport(id).takeIf { Profiles.key("") == "" }, // seulement le profil principal, comme l'historique
                        pack = Supporter.unlocked.value,
                        open = PcSources.open(OpenSources.on.value, com.rollandostudio.universaltvcast.data.Xtream.freeOn.value))
                    if (ask(id, "GET", "/v1/library").optString("hash") == o.getString("hash")) return@collectLatest
                    ask(id, "PUT", "/v1/library", o, wait = 60_000)
                    Log.i(TAG, "sources données au PC : ${o.getJSONArray("files").length()} vidéos")
                } catch (e: PcError) {
                    Log.i(TAG, "sources non données : ${e.code}")
                }
            }
    }

    // ------------------------------------------------------------------ sources ajoutées sur le PC

    private val sourcesTick = ConcurrentHashMap<String, Channel<Unit>>()
    /** Monte après chaque passage des ordres du PC : le téléphone lui redit où il en est. */
    private val sourcesApplied = MutableStateFlow(0)
    private val sourcePrefs get() = app.getSharedPreferences("pc_sources", Context.MODE_PRIVATE)
    private fun sourcesSeen(id: String) = sourcePrefs.getLong("seen:$id", 0)

    /** Listes importées ici pour ce PC : identifiant d'ici → identifiant sur le PC. */
    private fun pcIds(id: String): Map<String, String> = runCatching {
        val o = JSONObject(sourcePrefs.getString("ids:$id", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    /**
     * Les listes, abonnements et dossiers réseau ajoutés, renommés ou retirés sur le PC, refaits ici : à la liaison, puis
     * quand il prévient d'un changement. Mêmes règles que les chaînes données au PC.
     */
    private suspend fun takeSources(id: String) = coroutineScope {
        if (!isOwn(id)) return@coroutineScope
        val tick = Channel<Unit>(Channel.CONFLATED).also { sourcesTick[id] = it }
        tick.trySend(Unit)
        for (x in tick) {
            if (Profiles.isKid.value) continue
            try { applySources(id) } catch (e: PcError) {
                Log.i(TAG, "sources du PC non reprises : ${e.code}")
                if (e.code != PcError.UNREACHABLE) return@coroutineScope // programme du PC d'avant les sources
            }
        }
    }

    private suspend fun applySources(id: String) {
        val orders = PcSources.parse(ask(id, "GET", "/v1/sources"))
        var seen = sourcesSeen(id)
        val ids = pcIds(id).toMutableMap()
        val dir = File(app.filesDir, "pc-lists")
        for ((o, steps) in PcSources.plan(orders, seen, IptvStore.lists.value, ids, Videotheque.roots.value,
                OpenSources.on.value, com.rollandostudio.universaltvcast.data.Xtream.freeOn.value)) {
            try {
                for (st in steps) when (st) {
                    is PcSources.Step.Import -> {
                        val source = if (o.file) {
                            val text = ask(id, "GET", "/v1/sources/${o.id}/file", wait = 60_000).getString("text")
                            val f = File(dir.apply { mkdirs() }, "${o.id}.m3u")
                            withContext(Dispatchers.IO) { f.writeText(text) }
                            Uri.fromFile(f).toString()
                        } else o.url ?: continue
                        val p = IptvStore.import(app, source, o.name)
                        ids[p.id] = o.id
                        o.name?.takeIf { it != p.name }?.let { IptvStore.rename(p.id, it) }
                        o.guide?.let { IptvStore.setGuide(p.id, it) }
                    }
                    is PcSources.Step.Rename -> IptvStore.rename(st.list, st.name)
                    is PcSources.Step.Guide -> IptvStore.setGuide(st.list, st.url)
                    is PcSources.Step.RemoveList -> {
                        IptvStore.remove(st.list)
                        ids.remove(st.list)?.let { File(dir, "$it.m3u").delete() }
                    }
                    is PcSources.Step.AddShare -> {
                        val host = o.host ?: continue
                        val port = PcSources.port(o.port)
                        val name = o.device ?: host
                        if (o.user != null) LanStore.save(LanStore.Saved(LanDevice.Kind.SHARE, name, host, port, o.user, o.domain), o.pass)
                        else if (LanStore.find(LanDevice.Kind.SHARE, host, port) == null) LanStore.save(LanStore.Saved(LanDevice.Kind.SHARE, name, host, port))
                        val d = LanDevice(LanDevice.Kind.SHARE, name, host, port)
                        val ref = o.ref.orEmpty().trim('/')
                        if (!Videotheque.isRoot(d, ref)) Videotheque.toggle(d, ref, o.name ?: ref.substringAfterLast('/'))
                    }
                    is PcSources.Step.RemoveShare -> Videotheque.remove(st.root)
                    is PcSources.Step.Open -> st.source?.let { OpenSources.set(it, st.on) }
                        ?: com.rollandostudio.universaltvcast.data.Xtream.setFree(st.on)
                }
            } catch (e: PcError) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Liste illisible d'ici (adresse morte, pas une liste) : passée, le PC la garde pour lui.
                Log.i(TAG, "source du PC non reprise (${o.kind}) : ${e.javaClass.simpleName}")
            }
            seen = o.at
            sourcePrefs.edit().putLong("seen:$id", seen).putString("ids:$id", JSONObject(ids as Map<*, *>).toString()).apply()
        }
        sourcesApplied.update { it + 1 }
    }

    // ------------------------------------------------------------------ favoris de l'accueil

    private val homeTick = ConcurrentHashMap<String, Channel<Unit>>()
    private val homeApplied = MutableStateFlow(0)
    private fun homeSeen(id: String) = sourcePrefs.getLong("home:$id", 0)

    /** Les favoris de l'accueil dans leur ordre, tels que le PC les reçoit. */
    private fun homeReport(id: String): JSONObject {
        val folders = LanStore.folders.value
        val channels = Library.favChannels.value
        val sites = siteItems(Library.bookmarks.value)
        val presets = Ambiance.presets.value
        val keys = orderedFavorites(folders, channels, sites, presets, Library.favOrder.value).map { it.first }
        return PcHome.report(folders, channels, sites.map { PcHome.Site(it.id, it.url, it.title) },
            presets.map { PcHome.Preset(it.id, it.name, it.icon, it.color) }, keys, homeSeen(id))
    }

    /** Les favoris changés sur le PC (ordre, nom, icône, couleur, sites ajoutés, retraits), refaits ici. */
    private suspend fun takeHome(id: String) = coroutineScope {
        if (!isOwn(id)) return@coroutineScope
        val tick = Channel<Unit>(Channel.CONFLATED).also { homeTick[id] = it }
        tick.trySend(Unit)
        for (x in tick) {
            if (Profiles.isKid.value || Profiles.key("") != "") continue
            try { applyHome(id) } catch (e: PcError) {
                Log.i(TAG, "favoris du PC non repris : ${e.code}")
                if (e.code != PcError.UNREACHABLE) return@coroutineScope // programme du PC d'avant les favoris
            }
        }
    }

    private suspend fun applyHome(id: String) {
        val orders = PcHome.parse(ask(id, "GET", "/v1/home"))
        val first = homeSeen(id) == 0L
        var seen = homeSeen(id)
        for (o in orders.filter { it.at > seen }) {
            try { if (o.kind == "folder") applyFolder(o) else applyHome(o, first) } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "favori du PC non repris (${o.kind}) : ${e.javaClass.simpleName}")
            }
            seen = o.at
            sourcePrefs.edit().putLong("home:$id", seen).apply()
        }
        homeApplied.update { it + 1 }
    }

    /**
     * Ordre « folder » : dossier d'un NAS mis en favori sur le PC, ajouté aux favoris d'ici (pas de doublon). Le PC ne
     * donne pas de mot de passe : le dossier s'ouvre avec l'identifiant que le téléphone a déjà pour ce NAS. Un NAS que
     * le téléphone ne connaît pas est essayé sans identifiant (et alors retenu) ; s'il en demande un, l'ordre est laissé.
     */
    private suspend fun applyFolder(o: PcHome.Order) {
        val f = o.folder ?: return
        var saved = LanStore.find(LanDevice.Kind.SHARE, f.host, f.port)
        if (saved == null) {
            val d = LanDevice(LanDevice.Kind.SHARE, f.device ?: f.host, f.host, f.port)
            try { LanBrowser.list(d, null) } catch (e: Smb.NeedLogin) {
                Log.i(TAG, "favori du PC non repris : le NAS demande un identifiant que ce téléphone n'a pas")
                return
            }
            saved = LanStore.find(LanDevice.Kind.SHARE, f.host, f.port)
        }
        PcHome.folderToAdd(o, saved, LanStore.folders.value)?.let { LanStore.addFolder(it) }
    }

    /** Un ordre du PC. [first] : premier passage, ses retraits d'avant la liaison ne concernent pas ce téléphone. */
    private fun applyHome(o: PcHome.Order, first: Boolean) {
        val key = o.key.orEmpty()
        fun site() = Library.bookmarks.value.firstOrNull { !it.isSeries && ("s:" + it.key == key || it.url == o.url) }
        when (o.kind) {
            "order" -> {
                val mine = orderedFavorites(LanStore.folders.value, Library.favChannels.value, siteItems(Library.bookmarks.value),
                    Ambiance.presets.value, Library.favOrder.value).map { it.first }
                Library.setFavOrder(PcHome.merge(o.keys, mine))
            }
            "style" -> {
                val st = o.style ?: PcHome.Style(null, null, null)
                when (key.substringBefore(':')) {
                    "f" -> LanStore.folders.value.firstOrNull { "f:" + it.key == key }?.let { LanStore.customizeFolder(it.key, st.name, st.icon, PcHome.argb(st.color)) }
                    "a" -> Ambiance.presets.value.firstOrNull { "a:" + it.id == key }?.let { Ambiance.customizePreset(it.id, st.name.orEmpty(), st.icon, PcHome.argb(st.color)) }
                    "c" -> st.name?.let { Library.renameFavChannel(key.substring(2), it) } // le nom d'origine n'est plus connu
                    "s" -> site()?.let { Library.renameBookmark(it, st.name.orEmpty()) }
                }
            }
            "remove" -> if (!first) when (key.substringBefore(':')) {
                "f" -> LanStore.folders.value.firstOrNull { PcHome.sameFolder(key, it) }?.let { LanStore.toggleFolder(it.device(), it.ref, it.title) }
                "c" -> Library.favChannels.value.firstOrNull { "c:" + it.url == key }?.let { Library.toggleFavChannel(it) }
                "s" -> site()?.let { Library.removeBookmark(it) }
                "a" -> Ambiance.presets.value.firstOrNull { "a:" + it.id == key }?.let { Ambiance.deletePreset(it) }
            }
            "site" -> {
                val url = o.url ?: return
                val b = site()
                if (b == null) Library.toggleBookmark(o.name ?: url, url)
                else if (!o.name.isNullOrBlank() && siteItems(listOf(b)).firstOrNull()?.title != o.name) Library.renameBookmark(b, o.name)
            }
            // Chaînes : ce qui a été choisi sur le PC (favori, masquée, réaffichée, retirée des récentes, renommée).
            "channel" -> {
                val url = o.url ?: key.removePrefix("c:").takeIf { it.isNotEmpty() } ?: return
                if (!Library.isFavChannel(url)) Library.toggleFavChannel(Library.FavChannel(url, o.name?.takeIf { it.isNotBlank() } ?: url,
                    o.logo, o.headers, o.page))
            }
            "hide" -> o.url?.let { IptvStore.hide(it) }
            "unhide" -> o.url?.let { IptvStore.unhide(it) }
            "forget" -> o.url?.let { u -> Library.recents.value.filter { it.live && it.url == u }.map { it.key }.distinct().forEach { Library.removeRecent(it) } }
            "rename" -> o.url?.let { u -> Library.recents.value.filter { it.live && it.url == u }.map { it.key }.distinct().forEach { Library.renameChannel(it, o.name.orEmpty()) } }
        }
    }

    // ------------------------------------------------------------------ profils

    private val profilesTick = ConcurrentHashMap<String, Channel<Unit>>()
    /** PC qui connaissent les profils (un échange de /v1/profiles a réussi depuis la liaison). */
    private val withProfiles = ConcurrentHashMap.newKeySet<String>()
    private val _profilePcs = MutableStateFlow<Set<String>>(emptySet())
    /**
     * Les PC reliés qui connaissent les profils (identifiants) : ils rangent ce que regarde ce téléphone dans le profil
     * choisi ici, et peuvent le changer (l'écran des profils le dit).
     */
    val profilePcs: StateFlow<Set<String>> = _profilePcs
    private val _profileSetBy = MutableStateFlow<Pair<String, String>?>(null)
    /** Le dernier profil choisi pour ce téléphone depuis un PC relié : (nom du PC, profil). */
    val profileSetBy: StateFlow<Pair<String, String>?> = _profileSetBy

    /**
     * Le PC a choisi un autre profil pour ce téléphone (« ce téléphone, c'est Léa », dans ses réglages) : il y passe, et le
     * dit. L'échange qui suit le changement de profil annonce au PC que c'est fait.
     */
    private fun switchedBy(id: String, profile: String) {
        Profiles.switchTo(profile)
        if (Profiles.current.value != profile) return
        val pc = saved(id)?.name ?: "PC"
        _profileSetBy.value = pc to profile
        val text = if (profile == Profiles.MAIN && Profiles.main.value.name.isBlank()) app.getString(R.string.pc_profile_set_main, pc)
            else app.getString(R.string.pc_profile_set, pc, Profiles.nameOf(profile, ""))
        android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show() }
    }

    /**
     * La liste des profils en commun avec le PC ([PcProfiles]) : à la liaison, à chaque changement de la liste ou du profil
     * choisi, et quand il prévient d'un changement. Aussi depuis un profil enfant : la liste est celle de la famille.
     */
    private suspend fun shareProfiles(id: String) = coroutineScope {
        if (!isOwn(id)) return@coroutineScope
        val tick = Channel<Unit>(Channel.CONFLATED).also { profilesTick[id] = it }
        launch { combine(Profiles.all, Profiles.current, Profiles.main) { a, b, c -> Triple(a, b, c) }.collectLatest { delay(800); tick.trySend(Unit) } }
        for (x in tick) {
            try {
                val r = ask(id, "POST", "/v1/profiles", PcProfiles.request(Profiles.listJson(), Profiles.current.value, Profiles.mainJson()))
                PcProfiles.merged(r)?.let { Profiles.mergeFrom(it) }
                PcProfiles.main(r)?.let { Profiles.mainFrom(it) }
                PcProfiles.switchTo(r, Profiles.current.value, Profiles.all.value.map { it.id }.toSet())?.let { switchedBy(id, it) }
                if (withProfiles.add(id)) {
                    _profilePcs.update { it + id }
                    history[id]?.trySend(Unit) // l'historique des autres profils peut partir
                }
            } catch (e: PcError) {
                Log.i(TAG, "profils non partagés : ${e.code}")
                if (e.code != PcError.UNREACHABLE) return@coroutineScope // programme du PC d'avant les profils
            }
        }
    }

    // ------------------------------------------------------------------ « À voir »

    private val watchTick = ConcurrentHashMap<String, Channel<Unit>>()

    /**
     * « À voir » en commun avec le PC ([PcWatchlist]) : toutes les listes (une par profil), à la liaison, à chaque
     * changement ici et quand il prévient d'un changement chez lui (ou sur un autre téléphone relié).
     */
    private suspend fun shareWatchlist(id: String) = coroutineScope {
        if (!isOwn(id)) return@coroutineScope
        val tick = Channel<Unit>(Channel.CONFLATED).also { watchTick[id] = it }
        launch { Watchlist.changes.collectLatest { delay(800); tick.trySend(Unit) } }
        for (x in tick) {
            try {
                val r = ask(id, "POST", "/v1/watchlist", PcWatchlist.request(Watchlist.allJson()), wait = 30_000)
                Watchlist.mergeAll(PcWatchlist.merged(r))
            } catch (e: PcError) {
                Log.i(TAG, "« À voir » non partagé : ${e.code}")
                if (e.code != PcError.UNREACHABLE) return@coroutineScope // programme du PC d'avant « À voir »
            }
        }
    }

    // ------------------------------------------------------------------ personnalisation

    private val lookTick = ConcurrentHashMap<String, Channel<Unit>>()

    /**
     * La couleur et le noir intégral en commun avec le PC ([PcLook]) : à la liaison, à chaque choix ici, et quand il
     * prévient d'un choix fait chez lui (ou sur un autre téléphone relié).
     */
    private suspend fun shareLook(id: String) = coroutineScope {
        if (!isOwn(id)) return@coroutineScope
        val tick = Channel<Unit>(Channel.CONFLATED).also { lookTick[id] = it }
        launch { Look.lookAt.collectLatest { delay(500); tick.trySend(Unit) } }
        for (x in tick) {
            try {
                val r = ask(id, "POST", "/v1/look", PcLook.request(Look.accent.value, Look.oled.value, Look.lookAt.value))
                PcLook.newer(r, Look.lookAt.value)?.let { Look.fromPc(it.accent, it.oled, it.at) }
            } catch (e: PcError) {
                Log.i(TAG, "personnalisation non partagée : ${e.code}")
                if (e.code != PcError.UNREACHABLE) return@coroutineScope // programme du PC d'avant la personnalisation
            }
        }
    }

    private val history = ConcurrentHashMap<String, Channel<Unit>>()

    /**
     * Où l'on en est de chaque vidéo, en commun avec le PC : à la liaison, quand il prévient d'un changement, au changement
     * de profil, et pendant une lecture ici au plus une fois par minute. Celui du profil choisi ici ; un autre que celui de
     * départ seulement avec un PC qui connaît les profils ([PcProfiles.canShareHistory]).
     */
    private suspend fun shareHistory(id: String) = coroutineScope {
        if (!isOwn(id)) return@coroutineScope
        val tick = Channel<Unit>(Channel.CONFLATED).also { history[id] = it }
        tick.trySend(Unit)
        launch { LanStore.watched.collectLatest { delay(4000); tick.trySend(Unit) } }
        launch { Profiles.current.collectLatest { tick.trySend(Unit) } }
        launch { while (isActive) { delay(60_000); if (LanStore.watched.value !== sent) tick.trySend(Unit) } }
        for (x in tick) {
            if (!PcProfiles.canShareHistory(Profiles.current.value, id in withProfiles)) continue
            try { exchange(id) } catch (e: PcError) {
                Log.i(TAG, "historique non partagé : ${e.code}")
                if (e.code != PcError.UNREACHABLE) return@coroutineScope // programme du PC d'avant l'historique
            }
            delay(3000)
        }
    }

    @Volatile private var sent: Map<String, LanStore.Watch>? = null

    /**
     * Une seule fois par PC et par profil : « Reprendre » de ce téléphone fait foi. Les retraits faits avant qu'ils ne
     * soient partagés (versions d'avant le 23/12) n'étaient connus que d'ici : ce que le PC montre encore et que ce
     * téléphone n'a plus est retiré là-bas, pour que les deux listes soient les mêmes. Ensuite, retraits et lectures
     * passent dans les deux sens à chaque échange. Une liste vide envoyée : le PC rend tout son relevé, sans rien changer.
     */
    private suspend fun alignOnce(id: String, pc: LanDevice, smb: String, profile: String) {
        val prefs = app.getSharedPreferences("link_pc", Context.MODE_PRIVATE)
        val flag = "aligned:$id:$profile"
        if (prefs.getBoolean(flag, false)) return
        val reply = ask(id, "POST", "/v1/history", JSONObject().put("entries", org.json.JSONArray()).put("profile", profile), wait = 30_000)
        if (Profiles.current.value != profile) return
        val cards = Library.recents.value.filter { !it.live }
        val here = cards.map { it.url }.toSet() + cards.mapNotNull { it.pageUrl }
        val gone = ArrayList<String>()
        val all = reply.optJSONArray("entries") ?: org.json.JSONArray()
        for (n in 0 until all.length()) {
            val e = all.getJSONObject(n)
            if (e.optBoolean("removed") || e.optBoolean("done")) continue
            if (!e.optBoolean("started") && e.optDouble("pos", 0.0) <= 0.0) continue
            val url = PcShare.url(e.getString("key"), pc, known(id), smb) ?: continue
            if (url !in here) gone += url
        }
        if (gone.isNotEmpty()) LanStore.removed(emptyList(), gone)
        prefs.edit().putBoolean(flag, true).apply()
        Log.i(TAG, "Reprendre aligné sur ce téléphone : ${gone.size} retirée(s) du PC")
    }

    private suspend fun exchange(id: String) {
        val pc = device(saved(id) ?: return)
        val smb = app.packageName + ".smb"
        // Le profil de ces relevés : ce que le PC rend n'ira que dans celui-là (changé entre-temps : rien n'est repris).
        val profile = Profiles.current.value
        alignOnce(id, pc, smb, profile)
        val mine = LanStore.watched.value
        val all = Library.recents.value
        val recents = all.associateBy { it.url }
        // Vidéos d'un site : la carte d'ici se retrouve par sa page (la clé commune), pas par l'adresse de la vidéo.
        val pages = all.filter { it.isWeb && !it.live }.sortedByDescending { it.time }.associateBy { it.pageUrl!! }
        val inventory = Videotheque.items.value.associateBy { it.url }
        // Ce qui a une clé commune, et chaque carte de « Reprendre » (site, lien direct) même sans relevé.
        val out = PcShare.outgoing(mine, all, Profiles.kid, key = { PcShare.key(it, id, authority, smb) }) { url ->
            val r = recents[url]; val i = inventory[url]
            (i?.let { it.seriesTitle ?: it.title } ?: r?.title) to (i?.poster ?: r?.poster)
        }
        val reply = ask(id, "POST", "/v1/history", JSONObject().put("entries", out).put("profile", profile), wait = 30_000)
        val back = reply.optJSONArray("entries")
        if (Profiles.current.value != profile) return
        sent = mine
        // Image venue du PC pour une carte qui n'en a pas ici (Library.setRecentPoster ne remplace qu'une image absente).
        // « posters » : celles des vidéos envoyées sans image dont le PC ne rend pas le relevé (lues en dernier ici).
        val images = HashMap<String, String>()
        PcShare.posters(reply).forEach { (key, img) ->
            val url = PcShare.url(key, pc, known(id), smb) ?: return@forEach
            (recents[url] ?: pages[url])?.let { images[it.key] = img }
        }
        // « art » : l'image de la carte du PC, qui remplace celle d'ici (même carte des deux côtés), par adresse ici.
        val arts = HashMap<String, String>()
        PcShare.arts(reply).forEach { (key, img) -> PcShare.url(key, pc, known(id), smb)?.let { arts[it] = img } }
        fun applyArts() = arts.forEach { (url, img) ->
            (Library.recents.value.firstOrNull { it.url == url } ?: Library.recents.value.firstOrNull { it.isWeb && it.pageUrl == url })
                ?.let { Library.setRecentArt(it.key, img) }
        }
        if (back == null || back.length() == 0) { images.forEach { (key, img) -> Library.setRecentPoster(key, img) }; applyArts(); return }
        val watched = JSONObject()
        val resume = org.json.JSONArray()
        val removed = HashMap<String, Long>()
        for (n in 0 until back.length()) {
            val e = back.getJSONObject(n)
            val url = PcShare.url(e.getString("key"), pc, known(id), smb) ?: continue
            val w = PcShare.watch(e)
            watched.put(url, org.json.JSONArray().put(w.pos).put(w.dur).put(w.done).put(w.at).apply { if (w.removed) put(true) })
            // Retirée de « Reprendre » sur le PC : retirée ici aussi (plus bas), sans y revenir.
            if (w.removed) { removed[url] = w.at; continue }
            // Commencé sur le PC : dans « Reprendre » ici aussi. Vidéo d'un site lancée depuis le navigateur du PC (« web ») :
            // la clé est l'adresse de sa page, qu'on rouvre pour reprendre, comme une vidéo du navigateur d'ici.
            val title = inventory[url]?.let { it.seriesTitle ?: it.title } ?: e.optString("title")
            val web = e.optBoolean("web") && url.startsWith("http")
            e.optString("poster").takeIf { it.startsWith("http") && !it.endsWith("null") }?.let { img ->
                (recents[url] ?: pages[url].takeIf { web })?.let { images[it.key] = img }
            }
            if (web && !e.optBoolean("started") && recents[url] == null && pages[url] == null) continue
            if (!web && w.resumeAt <= 0 && recents[url] == null || title.isEmpty()) continue
            val file = Uri.parse(url).lastPathSegment.orEmpty()
            val poster = inventory[url]?.poster ?: e.optString("poster")
            val info = com.rollandostudio.universaltvcast.lan.Catalog.parse(file)
            if (url.startsWith("content:") && !LanStore.isLan(url)) LanStore.remember(com.rollandostudio.universaltvcast.cast.Media(url = url, title = title, fileName = file,
                posterUrl = poster.ifEmpty { null }, season = info.season, episode = info.episode), pc.takeIf { owns(url) })
            resume.put(JSONObject().put("title", title).put("url", url).put("poster", poster).put("file", file).put("pos", w.pos).put("dur", w.dur).put("done", w.done).put("time", w.at)
                .put("season", info.season ?: -1).put("ep", info.episode ?: -1).apply {
                    if (web) {
                        put("page", url); remove("file")
                        put("season", e.optInt("season", 0).takeIf { it > 0 } ?: -1); put("ep", e.optInt("ep", 0).takeIf { it > 0 } ?: -1)
                    }
                    // Déjà dans l'historique d'ici (une vidéo d'un site : par sa page) : on ne perd rien de ce qu'on savait
                    // d'elle, et c'est sa carte qui avance.
                    (recents[url] ?: pages[url].takeIf { web })?.let { r ->
                        put("url", r.url)
                        put("title", r.title); put("mime", r.mime.orEmpty()); put("page", r.pageUrl.orEmpty()); put("next", r.nextUrl.orEmpty()); put("headers", JSONObject(r.headers))
                        r.fileName?.let { put("file", it) }; r.poster?.let { put("poster", it) }; r.season?.let { put("season", it) }; r.episode?.let { put("ep", it) }
                    }
                })
        }
        if (watched.length() == 0 || Profiles.current.value != profile) { images.forEach { (key, img) -> Library.setRecentPoster(key, img) }; applyArts(); return }
        LanStore.mergeWatched(watched.toString())
        sent = LanStore.watched.value
        if (resume.length() > 0) Library.mergeRecents(resume.toString())
        images.forEach { (key, img) -> Library.setRecentPoster(key, img) }
        applyArts()
        // Le retrait est déjà dans les relevés (venu du PC) : rien à lui renvoyer.
        PcShare.removedKeys(Library.recents.value, removed).forEach { Library.removeRecent(it, tell = false) }
        Log.i(TAG, "relevés repris du PC : ${watched.length()}")
    }

    /** Début de la clé de ses dossiers montrés sur l'accueil (tout le PC, ou un seul dossier). */
    private fun rootKey(id: String) = "${LanDevice.Kind.PC.name}:$id:"

    // ------------------------------------------------------------------ lecture

    /** Adresse stable d'une vidéo : l'historique, « vu » et la reprise la retiennent (voir [PcProvider]). */
    fun contentUri(d: LanDevice, ref: String): Uri = Uri.Builder().scheme("content").authority(authority).appendPath(d.host)
        .apply { ref.split('/').filter { it.isNotEmpty() }.forEach { appendPath(it) } }.build()

    fun owns(url: String): Boolean = authority.isNotEmpty() && url.startsWith("content://$authority/")

    /** Un lien temporaire (HTTP, 12 h), et de quoi le lire. Ne jamais l'enregistrer. */
    class Link(val url: String, val mime: String, val size: Long, val subs: List<String>, val at: Long = System.currentTimeMillis())
    private val links = ConcurrentHashMap<String, Link>()

    /**
     * Un lien pour lire cette vidéo : pour la télé, qui la prend directement sur le PC, ou pour ce téléphone. Le même
     * pendant quelques minutes ([fresh] : un neuf). Lève [PcError], avec la vraie raison.
     */
    suspend fun link(url: String, fresh: Boolean = false): Link {
        val seg = Uri.parse(url).pathSegments
        val id = seg[0]; val video = seg[1]
        if (!fresh) links[video]?.takeIf { System.currentTimeMillis() - it.at < 10 * 60_000 }?.let { return it }
        val o = ask(id, "POST", "/v1/play", JSONObject().put("id", video))
        // Par l'adresse qui marche d'ici, quoi que le PC pense de la sienne.
        val host = clients[id]?.host
        fun local(u: String) = if (host == null) u else URL(u).let { URL(it.protocol, host, it.port, it.file).toString() }
        val subs = o.optJSONArray("subtitles")
        return Link(local(o.getString("url")), o.optString("mime"), o.optLong("size"),
            (0 until (subs?.length() ?: 0)).map { local(subs!!.getJSONObject(it).getString("url")) }).also { links[video] = it }
    }

    /** Le PC répond-il, et la vidéo est-elle toujours là ? */
    suspend fun reachable(url: String): Boolean = runCatching { link(url, fresh = true) }.isSuccess

    /** Les sous-titres rangés à côté de cette vidéo sur le PC, et leur langue (null : inconnue, ou « forcés »). */
    fun subs(url: String): List<Pair<SubSource, String?>> {
        if (!owns(url)) return emptyList()
        val seg = Uri.parse(url).pathSegments
        return known(seg[0])?.items?.get(seg[1])?.subs.orEmpty().mapIndexed { i, s ->
            SubSource(Uri.Builder().scheme("content").authority(authority).appendPath(seg[0]).appendPath(seg[1]).appendPath("sub").appendPath("$i")
                .appendPath(s.path.substringAfterLast('/')).build().toString(), subName(s)) to s.lang?.takeIf { '.' !in it }
        }
    }

    /** « fr.forced » → « Français (forced) » ; sans langue : le nom du fichier. */
    private fun subName(s: PcCatalog.Sub): String {
        val parts = s.lang?.split('.').orEmpty()
        val lang = parts.firstOrNull()?.let { Locale.forLanguageTag(it) }?.takeIf { it.language.isNotEmpty() }
        val shown = lang?.getDisplayLanguage(Locale.getDefault())?.replaceFirstChar { it.titlecase(Locale.getDefault()) }
        if (shown.isNullOrEmpty()) return s.path.substringAfterLast('/')
        return if (parts.size > 1) "$shown (${parts.drop(1).joinToString(" ")})" else shown
    }
}
