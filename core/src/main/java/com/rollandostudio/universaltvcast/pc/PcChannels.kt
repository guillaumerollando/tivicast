package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Iptv
import com.rollandostudio.universaltvcast.data.IptvStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * La liste de chaînes telle que le PC la reçoit (« /v1/channels »), et son empreinte pour ne pas la renvoyer pour rien.
 * [seen] : quand chaque chaîne regardée ici l'a été pour la dernière fois (millisecondes), par adresse ; [labels] : le
 * nom donné à une chaîne regardée (« Renommer »). [hidden] : les chaînes masquées ici, que le PC écarte aussi et peut
 * réafficher ; [guides] : les guides des programmes des listes, pour que le PC montre ce qui passe.
 */
object PcChannels {
    const val MAX = 30_000

    data class Extra(
        val seen: Map<String, Long> = emptyMap(),
        val labels: Map<String, String> = emptyMap(),
        val hidden: List<Iptv.Channel> = emptyList(),
        val guides: List<IptvStore.Guide> = emptyList(),
    )

    fun hash(list: List<Iptv.Channel>, favs: Set<String>, x: Extra = Extra()): String {
        val d = MessageDigest.getInstance("SHA-256")
        d.update("2".toByteArray()) // à changer si la façon d'envoyer change
        for (c in list) d.update(listOf(c.name, c.url, c.logo, c.group, c.page, c.url in favs, c.headers.toSortedMap(), x.seen[c.url] ?: 0L,
            c.tvgId, c.country, x.labels[c.url]).joinToString("\u0000", postfix = "\n").toByteArray())
        for (c in x.hidden) d.update(listOf("h", c.name, c.url, c.logo).joinToString("\u0000", postfix = "\n").toByteArray())
        for (g in x.guides) d.update(listOf("g", g.url, g.byCountry).joinToString("\u0000", postfix = "\n").toByteArray())
        return PcCrypto.b64(d.digest())
    }

    fun json(list: List<Iptv.Channel>, favs: Set<String>, hash: String, x: Extra = Extra()): JSONObject {
        val a = JSONArray()
        for (c in list) a.put(JSONObject().put("name", c.name).put("url", c.url).apply {
            c.logo?.let { put("logo", it) }
            c.group?.let { put("group", it) }
            c.page?.let { put("page", it) }
            if (c.url in favs) put("fav", true)
            x.seen[c.url]?.let { put("seen", it) }
            if (c.headers.isNotEmpty()) put("headers", JSONObject(c.headers))
            c.tvgId?.let { put("tvg", it) }
            c.country?.let { put("country", it) }
            x.labels[c.url]?.let { put("label", it) }
        })
        return JSONObject().put("hash", hash).put("channels", a).apply {
            if (x.hidden.isNotEmpty()) put("hidden", JSONArray().apply {
                for (c in x.hidden) put(JSONObject().put("name", c.name).put("url", c.url).apply { c.logo?.let { put("logo", it) } })
            })
            if (x.guides.isNotEmpty()) put("guides", JSONArray().apply {
                for (g in x.guides) put(JSONObject().put("url", g.url).apply { if (g.byCountry) put("byCountry", true) })
            })
        }
    }
}
