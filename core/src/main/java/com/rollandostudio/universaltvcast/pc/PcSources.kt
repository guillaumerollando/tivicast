package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.data.OpenSources
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.Videotheque
import org.json.JSONArray
import org.json.JSONObject

/**
 * Les listes de chaînes, abonnements et dossiers réseau ajoutés, renommés ou retirés sur un PC relié, refaits ici
 * (« /v1/sources »). Le PC donne des ordres numérotés ; le téléphone applique ceux qu'il n'a pas encore vus, puis dit au
 * PC jusqu'où il en est ([seen], avec ses listes et ses dossiers dans « /v1/library »). Une source retirée ici disparaît de
 * ce qu'il donne : le PC la retire de son côté.
 *
 * Sources ouvertes (Arte, Plex, ARD, ZDF, PeerTube, Internet Archive) et films libres : ajoutées ou retirées sur le PC,
 * elles arrivent en ordres « open » ([Order.source] : ARTE… ou [FREE] pour les films libres, [Order.on]) ; le téléphone
 * donne les siennes dans « /v1/library » (champ « open », voir [open]).
 *
 * Les ordres contiennent des mots de passe (abonnement, dossier partagé) : jamais journalisés.
 */
internal object PcSources {
    data class Order(
        val id: String, val kind: String, val at: Long, val removed: Boolean,
        val name: String?, val url: String?, val file: Boolean, val ref: String?, val guide: String?,
        val host: String?, val port: Int, val device: String?, val user: String?, val pass: String?, val domain: String?,
        val source: String? = null, val on: Boolean? = null,
    )

    /** Code des films libres dans les ordres « open » du PC (internal/open : Free). */
    const val FREE = "FREE"

    /** Ce qu'il faut faire ici pour un ordre. */
    sealed class Step {
        /** Importer la liste : par son adresse, ou par son texte demandé au PC ([Order.file]). */
        data class Import(val order: Order) : Step()
        data class Rename(val list: String, val name: String) : Step()
        data class Guide(val list: String, val url: String?) : Step()
        data class RemoveList(val list: String) : Step()
        /** Retenir l'appareil (et son compte), puis mettre le dossier sur l'accueil s'il n'y est pas. */
        data class AddShare(val order: Order, val present: Boolean) : Step()
        data class RemoveShare(val root: String) : Step()
        /** Ajouter ou retirer une source ouverte ([source] : null pour les films libres). */
        data class Open(val source: OpenSources.Source?, val on: Boolean) : Step()
    }

    fun parse(o: JSONObject): List<Order> {
        val a = o.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { n ->
            val j = a.optJSONObject(n) ?: return@mapNotNull null
            val id = j.optString("id"); val kind = j.optString("kind")
            if (id.isEmpty() || kind !in setOf("list", "share", "open")) return@mapNotNull null
            fun s(k: String) = j.optString(k).ifEmpty { null }
            Order(id, kind, j.optLong("at"), j.optBoolean("removed"), s("name"), s("url"), j.optBoolean("file"), s("ref"), s("guide"),
                s("host"), j.optInt("port", 0), s("device"), s("user"), s("pass"), s("domain"),
                s("source"), if (j.opt("on") is Boolean) j.getBoolean("on") else null)
        }.sortedBy { it.at }
    }

    /** Port d'un dossier partagé comme le téléphone le retient : -1 pour le port habituel. */
    fun port(p: Int) = if (p <= 0 || p == 445) -1 else p

    fun rootKey(o: Order) = "${LanDevice.Kind.SHARE.name}:${o.host}:${port(o.port)}:${o.ref.orEmpty().trim('/')}"

    /** La liste du téléphone dont parle cet ordre : celle qu'il a importée pour le PC, la sienne, ou la même adresse. */
    fun find(o: Order, lists: List<IptvStore.Playlist>, pcIds: Map<String, String>): IptvStore.Playlist? {
        val mine = pcIds.entries.firstOrNull { it.value == o.id }?.key
        return lists.firstOrNull { it.id == mine } ?: lists.firstOrNull { it.id == o.ref }
            ?: o.url?.let { u -> lists.firstOrNull { it.source == u } }
    }

    /**
     * Ce qu'il faut faire, ordre par ordre ([seen] : le dernier déjà appliqué). Un PC jamais suivi ne fait rien retirer :
     * ses retraits d'avant la liaison ne concernent pas ce téléphone. [open], [free] : les sources ouvertes d'ici et les
     * films libres, pour ne rien refaire de ce qui y est déjà.
     */
    fun plan(orders: List<Order>, seen: Long, lists: List<IptvStore.Playlist>, pcIds: Map<String, String>, roots: List<Videotheque.Root>,
             open: Set<OpenSources.Source> = emptySet(), free: Boolean = false): List<Pair<Order, List<Step>>> =
        orders.filter { it.at > seen }.sortedBy { it.at }.map { o ->
            o to when (o.kind) {
                "open" -> {
                    val on = o.on
                    val src = o.source?.let { c -> OpenSources.Source.entries.firstOrNull { it.name == c } }
                    when {
                        on == null || (src == null && o.source != FREE) -> emptyList()
                        !on && seen == 0L -> emptyList() // un PC jamais suivi ne retire rien
                        (if (src == null) free else src in open) == on -> emptyList()
                        else -> listOf(Step.Open(src, on))
                    }
                }
                "list" -> {
                    val p = find(o, lists, pcIds)
                    when {
                        o.removed -> if (p != null && seen > 0) listOf(Step.RemoveList(p.id)) else emptyList()
                        p == null -> if (o.url != null || o.file) listOf(Step.Import(o)) else emptyList()
                        else -> listOfNotNull(
                            o.name?.takeIf { it.isNotBlank() && it != p.name }?.let { Step.Rename(p.id, it) },
                            Step.Guide(p.id, o.guide).takeIf { o.guide.orEmpty() != p.guide.orEmpty() },
                        )
                    }
                }
                else -> {
                    if (o.host == null || o.ref == null) emptyList()
                    else {
                        val key = rootKey(o)
                        val present = roots.any { it.key == key }
                        when {
                            o.removed -> if (present && seen > 0) listOf(Step.RemoveShare(key)) else emptyList()
                            else -> listOf(Step.AddShare(o, present))
                        }
                    }
                }
            }
        }

    /**
     * Ce que le téléphone dit de ses sources au PC : ses listes (l'adresse seulement si c'en est une, [pcIds] : celles
     * venues du PC), et ses dossiers partagés ([host] : la place de leur appareil dans « hosts »).
     */
    fun lists(lists: List<IptvStore.Playlist>, pcIds: Map<String, String>): JSONArray = JSONArray().apply {
        for (p in lists) put(JSONObject().put("id", p.id).put("name", p.name).put("count", p.count).apply {
            if (p.isRemote) put("url", p.source)
            p.guide?.let { put("guide", it) }
            pcIds[p.id]?.let { put("pc", it) }
        })
    }

    /** Les sources ouvertes d'ici (codes du PC, dans l'ordre des sources) et les films libres, champ « open ». */
    fun open(on: Set<OpenSources.Source>, free: Boolean): JSONObject =
        JSONObject().put("on", JSONArray(OpenSources.Source.entries.filter { it in on }.map { it.name })).put("free", free)

    fun roots(roots: List<Videotheque.Root>, host: (Videotheque.Root) -> Int): JSONArray = JSONArray().apply {
        for (r in roots) if (r.kind == LanDevice.Kind.SHARE && r.ref.isNotEmpty())
            put(JSONObject().put("host", host(r)).put("ref", r.ref.trim('/')).put("title", r.title))
    }
}
