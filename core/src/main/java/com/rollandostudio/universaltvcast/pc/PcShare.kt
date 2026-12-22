package com.rollandostudio.universaltvcast.pc

import android.net.Uri
import com.rollandostudio.universaltvcast.data.IptvStore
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

    /** Un relevé pour le PC. [pos], [dur] en secondes, [at] en millisecondes ; « removed » : retirée de « Reprendre ». */
    fun entry(key: String, w: LanStore.Watch, title: String?, poster: String?): JSONObject =
        JSONObject().put("key", key).put("pos", w.pos).put("dur", w.dur).put("done", w.finished).put("at", w.at)
            .apply { if (w.removed) put("removed", true) }
            .apply { title?.ifBlank { null }?.let { put("title", it.take(100)) }; poster?.takeIf { it.startsWith("http") }?.let { put("poster", it) } }

    /** Un relevé venu du PC. */
    fun watch(e: JSONObject): LanStore.Watch =
        LanStore.Watch(e.optDouble("pos", 0.0), e.optDouble("dur", 0.0), e.optBoolean("done"), e.optLong("at"), e.optBoolean("removed"))

    /**
     * Les cartes de « Reprendre » (clés de l'historique) qu'un retrait fait sur le PC enlève : celles dont la vidéo la plus
     * récente a été retirée là-bas ([removed] : adresse → date du retrait) après avoir été lancée ici. Un épisode lancé ici
     * depuis : la carte reste.
     */
    fun removedKeys(recents: List<com.rollandostudio.universaltvcast.data.Recent>, removed: Map<String, Long>): Set<String> {
        if (removed.isEmpty()) return emptySet()
        return recents.filter { !it.live }.groupBy { it.key }.values.mapNotNull { l ->
            val last = l.maxBy { it.time }
            last.key.takeIf { removed[last.url]?.let { at -> last.time <= at } == true }
        }.toSet()
    }
}
