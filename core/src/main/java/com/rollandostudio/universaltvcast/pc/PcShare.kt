package com.rollandostudio.universaltvcast.pc

import android.net.Uri
import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.data.Recent
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Videotheque
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Ce que le téléphone met en commun avec ses PC, en plus des chaînes : ses abonnements et ses disques réseau
 * (« /v1/library »), et où l'on en est de chaque vidéo (« /v1/history »).
 *
 * Une vidéo a la même clé des deux côtés : « pc:<identifiant> » pour un fichier du PC, « smb:<appareil>/<chemin> » pour
 * un partage, sinon son adresse.
 */
internal object PcShare {
    const val MAX_FILES = 30_000

    /** La clé commune de cette adresse, ou null si le PC [pc] n'a rien à en faire. */
    fun key(url: String, pc: String, pcAuthority: String, smbAuthority: String): String? {
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        if (!url.startsWith("content://")) return null
        val u = Uri.parse(url)
        val seg = u.pathSegments
        return when (u.authority) {
            pcAuthority -> seg.getOrNull(1)?.takeIf { seg[0] == pc }?.let { "pc:$it" }
            smbAuthority -> if (seg.size < 3) null else "smb:" + seg.joinToString("/")
            else -> null
        }
    }

    /** L'adresse de cette clé sur ce téléphone ; null : pas (ou plus) une vidéo qu'il connaît. */
    fun url(key: String, pc: LanDevice, catalog: PcCatalog?, smbAuthority: String): String? = when {
        key.startsWith("pc:") -> catalog?.items?.get(key.substring(3))?.let { Pc.contentUri(pc, "${it.id}/${it.name}").toString() }
        key.startsWith("smb:") -> Uri.Builder().scheme("content").authority(smbAuthority)
            .apply { key.substring(4).split('/').filter { it.isNotEmpty() }.forEach { appendPath(it) } }.build().toString()
        key.startsWith("http") -> key
        else -> null
    }

    /** Les abonnements, et les vidéos des dossiers du réseau affichés sur l'accueil. Contient des mots de passe : jamais journalisé. */
    /** [pack] : le pack soutien acheté ici ; le PC ne le vend pas, il ouvre ce que le téléphone lui réserve tant qu'un téléphone relié l'a. */
    /**
     * [lists], [pcIds], [seen] : les listes de chaînes et les dossiers partagés de ce téléphone, pour que le PC les montre
     * et sache ce qui a été retiré ici (voir [PcSources]).
     */
    fun library(accounts: List<Xtream.Account>, items: List<Videotheque.Item>, roots: List<Videotheque.Root>,
                lists: List<IptvStore.Playlist> = emptyList(), pcIds: Map<String, String> = emptyMap(), seen: Long = 0,
                folders: List<LanStore.Folder> = emptyList(), home: JSONObject? = null, pack: Boolean? = null,
                open: JSONObject? = null): JSONObject {
        val by = roots.associateBy { it.key }
        val hosts = JSONArray()
        val rank = HashMap<String, Int>()
        val files = JSONArray()
        fun host(kind: LanDevice.Kind, host: String, port: Int, name: String): Int = rank.getOrPut("$kind:$host:$port") {
            val s = LanStore.find(kind, host, port)
            hosts.put(JSONObject().put("host", host).put("name", name).apply {
                if (port > 0) put("port", port)
                s?.user?.let { put("user", it) }
                s?.domain?.let { put("domain", it) }
                s?.let(LanStore::password)?.let { put("pass", it) }
            })
            hosts.length() - 1
        }
        fun host(r: Videotheque.Root): Int = host(r.kind, r.host, r.port, r.deviceName)
        val shared = PcSources.roots(roots, ::host)
        // Les dossiers favoris de l'accueil s'ouvrent aussi sur le PC : il lui faut leur appareil et son compte.
        folders.filter { it.kind == LanDevice.Kind.SHARE }.forEach { host(it.kind, it.host, it.port, it.deviceName) }
        for (i in items) {
            if (files.length() >= MAX_FILES) break
            val r = by[i.root] ?: continue
            if (r.kind == LanDevice.Kind.PC) continue
            val at = host(r)
            val share = r.kind == LanDevice.Kind.SHARE
            files.put(JSONObject().put("host", at)
                .put("key", if (share) "smb:${r.device().address}/${i.ref.trim('/')}" else i.url)
                .put("path", if (share) i.ref.trim('/') else i.name)
                .apply { if (!share) put("url", i.url); i.date?.let { put("modified", it) } })
        }
        val o = JSONObject().put("accounts", JSONArray(accounts.filter { it != Xtream.FREE }.map {
            JSONObject().put("base", it.base).put("user", it.user).put("pass", it.pass)
        })).put("hosts", hosts).put("files", files)
            .put("lists", PcSources.lists(lists, pcIds)).put("roots", shared).put("seen", seen)
            .apply { home?.let { put("home", it) }; pack?.let { put("pack", it) }; open?.let { put("open", it) } }
        val hash = MessageDigest.getInstance("SHA-256").digest(("1" + o).toByteArray())
        return o.put("hash", PcCrypto.b64(hash))
    }

    /**
     * Un relevé pour le PC. [pos], [dur] en secondes, [at] en millisecondes ; « removed » : retirée de « Reprendre ».
     * [r] : la carte de « Reprendre » d'où vient la clé ([shareKey]). Vidéo d'un site : « web » (la clé est sa page, que le
     * PC rouvre dans son navigateur), avec la série et l'épisode ; lien direct : « link » (le PC peut le lire lui-même).
     */
    fun entry(key: String, w: LanStore.Watch, title: String?, poster: String?, r: Recent? = null): JSONObject =
        JSONObject().put("key", key).put("pos", w.pos).put("dur", w.dur).put("done", w.finished).put("at", w.at)
            .apply { if (w.removed) put("removed", true) }
            .apply { title?.ifBlank { null }?.let { put("title", it.take(100)) }; poster?.takeIf { it.startsWith("http") && !it.endsWith("null") }?.let { put("poster", it) } }
            .apply {
                if (r == null || shareKey(r) != key) return@apply
                if (r.isWeb) {
                    put("web", true)
                    r.episodeNumber?.let { ep -> put("series", r.seriesTitle.take(100)); put("ep", ep); r.season?.let { put("season", it) } }
                } else put("link", true)
            }

    /**
     * La clé commune d'une carte de « Reprendre » qui n'a pas d'autre relevé à partager : la page d'une vidéo d'un site
     * (l'adresse de la vidéo elle-même ne dure pas), ou l'adresse d'un lien direct (vidéo envoyée par une autre appli,
     * lien collé) qui se lit sans en-têtes ni serveur du téléphone. Null : rien que le PC puisse rouvrir.
     */
    fun shareKey(r: Recent): String? = when {
        r.live -> null
        r.isWeb -> r.pageUrl
        r.headers.isEmpty() && reachableFromPc(r.url) -> r.url
        else -> null
    }

    /** Une adresse http que le PC peut ouvrir : pas le téléphone lui-même (serveur d'une autre appli, 127.0.0.1). */
    private fun reachableFromPc(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val host = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase()?.trim('[', ']') ?: return false
        return host != "localhost" && !host.endsWith(".localhost") && !host.startsWith("127.") && host != "::1" && host != "0.0.0.0"
    }

    /**
     * Les cartes de « Reprendre » à partager avec le PC, par clé ([shareKey]) : la plus récente de chaque clé. Comme
     * l'accueil d'ici : ni l'accueil d'un site ni une vidéo courte sans épisode ; ni vidéo de site pour un profil enfant.
     */
    fun shared(recents: List<Recent>, kid: Boolean): Map<String, Recent> {
        val out = LinkedHashMap<String, Recent>()
        for (r in recents.sortedByDescending { it.time }) {
            if (r.isWeb && (kid || r.episodeNumber == null && (r.isHomePage || r.dur in 1.0..600.0))) continue
            val k = shareKey(r) ?: continue
            out.putIfAbsent(k, r)
        }
        return out
    }

    /**
     * Les relevés que le téléphone envoie au PC : ceux de [mine] qui ont une clé commune, et chaque carte de « Reprendre »
     * sans relevé (vidéo d'un site, lien direct, vues avant que le téléphone ne les note) d'après la carte elle-même.
     * L'adresse passagère d'une vidéo de site ne part pas : c'est sa page qui compte. [key] : [PcShare.key] pour ce PC ;
     * [about] : titre et image connus d'une adresse (vidéothèque, historique).
     */
    fun outgoing(mine: Map<String, LanStore.Watch>, recents: List<Recent>, kid: Boolean, key: (String) -> String?,
                 about: (String) -> Pair<String?, String?>): JSONArray {
        val cards = shared(recents, kid)
        val streams = recents.filter { it.isWeb && it.url != it.pageUrl }.map { it.url }.toSet()
        val out = JSONArray()
        for ((url, w) in mine) {
            if (url in streams && url !in cards) continue
            val k = key(url) ?: continue
            val r = cards[url]
            val (title, poster) = about(url)
            out.put(entry(k, w, title ?: r?.title, poster ?: r?.poster, r))
        }
        for ((k, r) in cards) {
            if (k in mine) continue
            out.put(entry(k, LanStore.Watch(r.pos, r.dur, r.done, r.time), r.title, r.poster, r))
        }
        return out
    }

    /**
     * « posters » de la réponse de /v1/history : par clé, l'image que le PC connaît d'une vidéo envoyée sans image (même
     * quand il ne rend pas son relevé). Seulement des adresses http(s) utilisables ; vide avec un PC d'avant ce champ.
     */
    fun posters(reply: JSONObject): Map<String, String> {
        val o = reply.optJSONObject("posters") ?: return emptyMap()
        return o.keys().asSequence().mapNotNull { k -> o.optString(k).takeIf { it.startsWith("http") && !it.endsWith("null") }?.let { k to it } }.toMap()
    }

    /**
     * « art » de la réponse de /v1/history : par clé, l'image de la carte « Reprendre » du PC (image de fond TMDB du
     * titre reconnu, affiche de l'abonnement…), quand ce n'est pas celle que le téléphone a envoyée. La carte d'ici la
     * prend à la place de la sienne : les deux cartes ont la même image. Vide avec un PC d'avant ce champ.
     */
    fun arts(reply: JSONObject): Map<String, String> {
        val o = reply.optJSONObject("art") ?: return emptyMap()
        return o.keys().asSequence().mapNotNull { k -> o.optString(k).takeIf { it.startsWith("http") && !it.endsWith("null") }?.let { k to it } }.toMap()
    }

    /** Un relevé venu du PC. */
    fun watch(e: JSONObject): LanStore.Watch =
        LanStore.Watch(e.optDouble("pos", 0.0), e.optDouble("dur", 0.0), e.optBoolean("done"), e.optLong("at"), e.optBoolean("removed"))

    /**
     * Les cartes de « Reprendre » (clés de l'historique) qu'un retrait fait sur le PC enlève : celles dont la vidéo la plus
     * récente a été retirée là-bas ([removed] : adresse → date du retrait) après avoir été lancée ici. Un épisode lancé ici
     * depuis : la carte reste.
     */
    fun removedKeys(recents: List<Recent>, removed: Map<String, Long>): Set<String> {
        if (removed.isEmpty()) return emptySet()
        return recents.filter { !it.live }.groupBy { it.key }.values.mapNotNull { l ->
            val last = l.maxBy { it.time }
            // Vidéo d'un site : le retrait porte sur sa page (sa clé commune), pas sur l'adresse passagère de la vidéo.
            val at = removed[last.url] ?: last.pageUrl?.let { removed[it] }
            last.key.takeIf { at != null && last.time <= at }
        }.toSet()
    }
}
