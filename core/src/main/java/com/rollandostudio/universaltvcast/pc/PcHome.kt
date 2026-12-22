package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.lan.LanStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * « Mes favoris » de l'accueil en commun avec un PC relié : ordre, nom, icône, couleur, ajouts et retraits. Mêmes clés
 * que [Library.favOrder] des deux côtés du protocole (« f: » dossier, « c: » adresse de chaîne, « s: » clé de site,
 * « a: » ambiance) ; le PC fait la traduction vers les siennes.
 *
 * Comme [PcSources] : le PC donne ses changements en ordres numérotés (« /v1/home ») ; le téléphone applique ceux qu'il
 * n'a pas vus, puis donne ses favoris et le dernier ordre appliqué (champ « home » de « /v1/library »).
 */
internal object PcHome {
    data class Style(val name: String?, val icon: String?, val color: String?)
    data class Order(val at: Long, val kind: String, val key: String?, val keys: List<String>, val style: Style?, val url: String?, val name: String?,
                     val logo: String? = null, val headers: Map<String, String> = emptyMap(), val page: String? = null)
    /** Un site favori : [key] = Bookmark.key. */
    data class Site(val key: String, val url: String, val name: String)
    /** Une ambiance favorite (seulement ce que le PC en connaît). */
    data class Preset(val id: String, val name: String, val icon: String?, val color: Long?)

    /**
     * Ordres connus. Chaînes, par leur adresse : « channel » mise en favori, « hide » et « unhide » masquée et réaffichée,
     * « forget » retirée des récentes, « rename » chaîne regardée renommée.
     */
    private val KINDS = setOf("order", "style", "remove", "site", "channel", "hide", "unhide", "forget", "rename")

    fun parse(o: JSONObject): List<Order> {
        val a = o.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { n ->
            val j = a.optJSONObject(n) ?: return@mapNotNull null
            fun s(k: String, from: JSONObject = j) = from.optString(k).ifEmpty { null }
            val kind = j.optString("kind")
            if (kind !in KINDS) return@mapNotNull null
            val keys = j.optJSONArray("keys")?.let { k -> (0 until k.length()).map { k.getString(it) } }.orEmpty()
            val style = j.optJSONObject("style")?.let { Style(s("name", it), s("icon", it), s("color", it)) }
            // Une chaîne ne garde que ce qui sert à la lancer (comme les listes : User-Agent et Referer).
            val headers = j.optJSONObject("headers")?.let { h -> h.keys().asSequence().filter { it in setOf("User-Agent", "Referer") }
                .associateWith { h.optString(it) }.filterValues { it.isNotBlank() } }.orEmpty()
            Order(j.optLong("at"), kind, s("key"), keys, style, s("url"), s("name"), s("logo")?.takeIf { it.startsWith("http") }, headers,
                s("page")?.takeIf { it.startsWith("http") })
        }.sortedBy { it.at }
    }

    /** Couleur ARGB du téléphone ↔ « #RRGGBB » du PC. */
    fun hex(argb: Long?): String? = argb?.takeIf { it != 0L }?.let { "#%06X".format(it and 0xFFFFFF) }
    fun argb(hex: String?): Long? = hex?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { it or 0xFF000000 }

    /** Ordre venu du PC : ses clés d'abord, puis celles qu'il ne connaît pas (un serveur DLNA, une ambiance d'ici). */
    fun merge(pc: List<String>, mine: List<String>): List<String> = pc.distinct() + mine.filter { it !in pc }

    /** Ce que le téléphone donne au PC. */
    fun report(folders: List<LanStore.Folder>, channels: List<Library.FavChannel>, sites: List<Site>, presets: List<Preset>,
               order: List<String>, seen: Long): JSONObject {
        val styles = JSONObject()
        fun style(key: String, name: String?, icon: String?, color: Long?) {
            if (name.isNullOrBlank() && icon == null && hex(color) == null) return
            styles.put(key, JSONObject().apply { name?.takeIf { it.isNotBlank() }?.let { put("name", it) }; icon?.let { put("icon", it) }; hex(color)?.let { put("color", it) } })
        }
        val f = JSONArray()
        for (x in folders) {
            f.put(JSONObject().put("key", x.key).put("kind", x.kind.name).put("host", x.host).put("port", x.port).put("device", x.deviceName)
                .put("ref", x.ref).put("title", x.title))
            style("f:" + x.key, x.label, x.icon, x.color)
        }
        val c = JSONArray()
        for (x in channels) { c.put(JSONObject().put("url", x.url).put("name", x.name)); style("c:" + x.url, x.name, null, null) }
        val s = JSONArray()
        for (x in sites) { s.put(JSONObject().put("key", x.key).put("url", x.url).put("name", x.name)); style("s:" + x.key, x.name, null, null) }
        val a = JSONArray()
        for (x in presets) { a.put(x.id); style("a:" + x.id, x.name, x.icon, x.color) }
        return JSONObject().put("order", JSONArray(order)).put("styles", styles).put("folders", f).put("channels", c).put("sites", s)
            .put("ambiances", a).put("seen", seen)
    }
}
