package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.lan.Lan
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanEntry
import com.rollandostudio.universaltvcast.util.objects
import com.rollandostudio.universaltvcast.util.strings
import org.json.JSONArray
import org.json.JSONObject

/**
 * La liste des vidéos d'un PC, gardée sur le téléphone : les dossiers s'ouvrent tout de suite, et le PC n'envoie
 * ensuite que ce qui a changé ([merge]).
 */
class PcCatalog(val epoch: String = "", val seq: Long = 0, val folders: List<Folder> = emptyList(), val items: Map<String, Item> = emptyMap()) {
    data class Folder(val id: String, val name: String, val available: Boolean, val scanning: Boolean, val code: String?)
    data class Item(val id: String, val folder: String, val path: String, val mime: String, val size: Long, val modified: Long, val subs: List<Sub>) {
        val name: String get() = path.substringAfterLast('/')
    }
    data class Sub(val path: String, val lang: String?)

    /** La réponse de /v1/catalog appliquée à cette liste. */
    fun merge(o: JSONObject): PcCatalog {
        val folders = o.optJSONArray("folders").objects().map { f ->
            Folder(f.getString("id"), f.getString("name"), f.optBoolean("available", true), f.optBoolean("scanning"), f.optString("code").ifEmpty { null })
        }
        val keep = folders.map { it.id }.toSet()
        val next = if (o.optBoolean("full")) HashMap() else HashMap(items)
        o.optJSONArray("removed").strings().forEach { next.remove(it) }
        o.optJSONArray("items").objects().filter { it.optString("kind") == "video" }.forEach { i ->
            next[i.getString("id")] = Item(i.getString("id"), i.getString("folder"), i.getString("path"), i.optString("mime"), i.optLong("size"),
                i.optLong("modified"), i.optJSONArray("subtitles").objects().map { Sub(it.getString("path"), it.optString("lang").ifEmpty { null }) })
        }
        // Un dossier qui n'est plus partagé emporte ses vidéos.
        next.values.removeAll { it.folder !in keep }
        return PcCatalog(o.getString("epoch"), o.getLong("seq"), folders, next)
    }

    /** Pour la garder sur le téléphone : le même format que la réponse du PC. */
    fun toJson(): JSONObject = JSONObject().put("epoch", epoch).put("seq", seq).put("full", true)
        .put("folders", JSONArray(folders.map { JSONObject().put("id", it.id).put("name", it.name).put("available", it.available).put("scanning", it.scanning).put("code", it.code.orEmpty()) }))
        .put("items", JSONArray(items.values.map { i ->
            JSONObject().put("id", i.id).put("folder", i.folder).put("path", i.path).put("kind", "video").put("mime", i.mime).put("size", i.size).put("modified", i.modified)
                .apply { if (i.subs.isNotEmpty()) put("subtitles", JSONArray(i.subs.map { s -> JSONObject().put("path", s.path).put("lang", s.lang.orEmpty()) })) }
        }))

    /** Les dossiers et vidéos, rangés par dossier une seule fois (« <dossier partagé>/<sous-dossiers> » → son contenu). */
    private val tree: Map<String, List<LanEntry>> by lazy {
        val files = HashMap<String, ArrayList<LanEntry>>()
        val dirs = HashMap<String, HashMap<String, Long>>()
        for (i in items.values) {
            val parts = i.path.split('/')
            var ref = i.folder
            for (d in parts.dropLast(1)) {
                // Un sous-dossier a la date de sa vidéo la plus récente (« ajoutés récemment »).
                dirs.getOrPut(ref) { HashMap() }.merge(d, i.modified) { a, b -> maxOf(a, b) }
                ref += "/$d"
            }
            files.getOrPut(ref) { ArrayList() } += LanEntry(name = i.name, folder = false, ref = "${i.id}/${i.name}", kind = LanEntry.Kind.VIDEO,
                mime = i.mime, size = i.size, date = i.modified)
        }
        (files.keys + dirs.keys).associateWith { ref ->
            (dirs[ref].orEmpty().map { (n, date) -> LanEntry(name = n, folder = true, ref = "$ref/$n", date = date) } + files[ref].orEmpty()).sortedWith(Lan.ORDER)
        }
    }

    /** Le contenu d'un dossier ([ref] vide : les dossiers partagés). Disque débranché : [PcError] avec la raison, sauf [all]. */
    fun list(device: LanDevice, ref: String, all: Boolean = false): List<LanEntry> {
        if (ref.isEmpty()) return folders.map { LanEntry(name = it.name, folder = true, ref = it.id, device = device) }.sortedWith(Lan.ORDER)
        val f = folders.firstOrNull { it.id == ref.substringBefore('/') } ?: throw PcError("dossier_introuvable")
        if (!f.available && !all) throw PcError(f.code ?: "dossier_introuvable")
        return tree[ref].orEmpty().map { it.copy(device = device) }
    }

}
