package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.lan.LanDevice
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
                     val logo: String? = null, val headers: Map<String, String> = emptyMap(), val page: String? = null,
                     val folder: Folder? = null)
    /**
     * Ordre « folder » : un dossier d'un partage réseau (SMB) mis en favori sur le PC. Pas de mot de passe : le PC n'en
     * donne jamais ; celui que le téléphone a pour ce NAS ([LanStore.find]) sert à l'ouvrir. [port] : -1 = habituel.
     */
    data class Folder(val host: String, val port: Int, val device: String?, val ref: String, val title: String?)
    /** Un site favori : [key] = Bookmark.key. */
    data class Site(val key: String, val url: String, val name: String)
    /** Une ambiance favorite (seulement ce que le PC en connaît). */
    data class Preset(val id: String, val name: String, val icon: String?, val color: Long?)

    /**
     * Ordres connus. Chaînes, par leur adresse : « channel » mise en favori, « hide » et « unhide » masquée et réaffichée,
     * « forget » retirée des récentes, « rename » chaîne regardée renommée. « folder » : dossier du réseau mis en favori.
     */
    private val KINDS = setOf("order", "style", "remove", "site", "channel", "hide", "unhide", "forget", "rename", "folder")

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
            // Seulement un partage SMB (le PC n'en met pas d'autre en favori) ; sans hôte, l'ordre ne sert à rien.
            val folder = if (kind != "folder") null else j.optJSONObject("folder")?.takeIf { it.optString("kind") == "SHARE" }?.let { f ->
                val host = f.optString("host").trim().ifEmpty { null } ?: return@let null
                Folder(host, f.optInt("port", -1), s("device", f), f.optString("ref").trim('/'), s("title", f))
            }
            if (kind == "folder" && folder == null) return@mapNotNull null
            Order(j.optLong("at"), kind, s("key"), keys, style, s("url"), s("name"), s("logo")?.takeIf { it.startsWith("http") }, headers,
                s("page")?.takeIf { it.startsWith("http") }, folder)
        }.sortedBy { it.at }
    }

    /** Port d'un partage SMB : 445 et « habituel » (0, -1) sont le même. */
    private fun smbPort(p: Int) = if (p <= 0 || p == 445) -1 else p

    /** Le favori [f] du téléphone est-il celui de la clé « f:… » [key] du PC ? Même NAS au port habituel près. */
    fun sameFolder(key: String, f: LanStore.Folder): Boolean {
        if (key == "f:" + f.key) return true
        if (f.kind != LanDevice.Kind.SHARE || !key.startsWith("f:SHARE:")) return false
        val rest = key.removePrefix("f:SHARE:")
        val host = rest.substringBefore(':'); val port = rest.substringAfter(':').substringBefore(':').toIntOrNull() ?: return false
        val ref = rest.substringAfter(':').substringAfter(':', "")
        return host.equals(f.host, true) && smbPort(port) == smbPort(f.port) && ref.trim('/') == f.ref.trim('/')
    }

    /**
     * Le favori à ajouter pour l'ordre « folder » [o], ouvert comme le téléphone ouvre ce NAS : [saved] est l'appareil
     * qu'il a retenu (son port, son partage, son identifiant). Null : ordre sans dossier, ou NAS que le téléphone ne
     * connaît pas, ou dossier déjà parmi [mine] (pas de doublon).
     */
    fun folderToAdd(o: Order, saved: LanStore.Saved?, mine: List<LanStore.Folder>): LanStore.Folder? {
        val f = o.folder ?: return null
        val d = saved?.takeIf { it.kind == LanDevice.Kind.SHARE && it.host.equals(f.host, true) && smbPort(it.port) == smbPort(f.port) } ?: return null
        val key = "f:SHARE:${f.host}:${f.port}:${f.ref}"
        if (mine.any { sameFolder(key, it) }) return null
        val title = f.title?.takeIf { it.isNotBlank() } ?: o.name?.takeIf { it.isNotBlank() } ?: f.ref.substringAfterLast('/').ifEmpty { f.device ?: d.name }
        return LanStore.Folder(LanDevice.Kind.SHARE, d.host, d.port, d.name, f.ref, title, d.share, d.location)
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
