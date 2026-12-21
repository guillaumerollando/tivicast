package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Iptv
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * La liste de chaînes telle que le PC la reçoit (« /v1/channels »), et son empreinte pour ne pas la renvoyer pour rien.
 * [seen] : quand chaque chaîne regardée ici l'a été pour la dernière fois (millisecondes), par adresse.
 */
object PcChannels {
    const val MAX = 30_000

    fun hash(list: List<Iptv.Channel>, favs: Set<String>, seen: Map<String, Long> = emptyMap()): String {
        val d = MessageDigest.getInstance("SHA-256")
        d.update("1".toByteArray()) // à changer si la façon d'envoyer change
        for (c in list) d.update(listOf(c.name, c.url, c.logo, c.group, c.page, c.url in favs, c.headers.toSortedMap(), seen[c.url] ?: 0L).joinToString("\u0000", postfix = "\n").toByteArray())
        return PcCrypto.b64(d.digest())
    }

    fun json(list: List<Iptv.Channel>, favs: Set<String>, hash: String, seen: Map<String, Long> = emptyMap()): JSONObject {
        val a = JSONArray()
        for (c in list) a.put(JSONObject().put("name", c.name).put("url", c.url).apply {
            c.logo?.let { put("logo", it) }
            c.group?.let { put("group", it) }
            c.page?.let { put("page", it) }
            if (c.url in favs) put("fav", true)
            seen[c.url]?.let { put("seen", it) }
            if (c.headers.isNotEmpty()) put("headers", JSONObject(c.headers))
        })
        return JSONObject().put("hash", hash).put("channels", a)
    }
}
