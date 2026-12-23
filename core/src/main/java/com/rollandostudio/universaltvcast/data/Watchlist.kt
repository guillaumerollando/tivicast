package com.rollandostudio.universaltvcast.data

import android.content.Context
import android.content.SharedPreferences
import com.rollandostudio.universaltvcast.lan.Tmdb
import com.rollandostudio.universaltvcast.util.objects
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * « À voir » : les films et séries mis de côté pour plus tard, pas encore commencés (ce qu'on a commencé est dans
 * « Reprendre », les sites et séries suivies dans les favoris). Le même pour toutes les sources (vidéothèque du réseau,
 * abonnements, films libres, services gratuits, et celles à venir) : un titre est retenu par son identifiant TMDB quand
 * on le connaît (le contrat [Available.Type] de Contrechamp : « movie:27205 », « show:1399 »), sinon par la clé de sa
 * tuile ([HomeFeed.Item.key] : la source et l'adresse, « k:… »). Ce qu'il faut pour le dessiner (titre, année, affiche)
 * est gardé avec lui : un titre qu'aucune source ne donne plus reste dans la liste, marqué « plus disponible ».
 *
 * Une liste par profil (comme « Reprendre »), gardée sur l'appareil (fichier de préférences « watchlist », dans la
 * sauvegarde), recopiée sur la télé reliée et mise en commun avec un PC relié. Chaque changement est daté ([Entry.at]) et
 * un retrait est gardé (marqué [Entry.gone]) : en réunissant deux listes, le changement le plus récent gagne, et un titre
 * retiré d'un côté ne revient pas de l'autre.
 */
object Watchlist {
    /**
     * Un titre mis de côté. [id] : « movie:… », « show:… » ou « k:… » ([idOf]) ; [key] : la clé de la tuile au moment de
     * l'ajout (pour la retrouver même sans TMDB) ; [added] : date de l'ajout (l'ordre de la rangée) ; [at] : dernier
     * changement (ajout ou retrait) ; [gone] : retiré.
     */
    data class Entry(
        val id: String, val title: String, val year: Int? = null, val poster: String? = null, val series: Boolean = false,
        val type: Available.Type? = null, val tmdb: Int? = null, val key: String? = null,
        val added: Long = 0, val at: Long = 0, val gone: Boolean = false,
    )

    /** Fichier de préférences (dans la sauvegarde et la recopie vers la télé : [Backup.FILES]). */
    const val PREFS = "watchlist"
    /** Clé de la liste du profil de départ ; les autres profils : « list:<id> » ([Profiles.key]). */
    const val KEY = "list"
    /** Un retrait plus vieux qu'un an est oublié (la liste ne grossit pas sans fin). */
    private const val FORGET_MS = 365L * 86_400_000L

    fun idOf(type: Available.Type?, tmdb: Int?, key: String?): String =
        if (type != null && tmdb != null && tmdb > 0) "${type.word}:$tmdb" else "k:${key.orEmpty()}"

    // ---- Lecture, écriture, fusion (sans Android : testé sur la JVM)

    fun read(json: String?): List<Entry> = runCatching {
        JSONArray(json ?: return emptyList()).objects().mapNotNull { o ->
            val id = o.optString("id").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Entry(id, o.optString("title"), o.optInt("year", 0).takeIf { it > 0 }, o.optString("poster").takeIf { it.isNotEmpty() },
                o.optBoolean("series"), Available.Type.of(o.optString("type").takeIf { it.isNotEmpty() }),
                o.optInt("tmdb", 0).takeIf { it > 0 }, o.optString("key").takeIf { it.isNotEmpty() },
                o.optLong("added"), o.optLong("at"), o.optBoolean("gone"))
        }
    }.getOrDefault(emptyList())

    fun write(list: List<Entry>): String = JSONArray(list.map { e ->
        JSONObject().put("id", e.id).put("title", e.title).put("series", e.series).put("added", e.added).put("at", e.at)
            .apply {
                e.year?.let { put("year", it) }; e.poster?.let { put("poster", it) }; e.type?.let { put("type", it.word) }
                e.tmdb?.let { put("tmdb", it) }; e.key?.let { put("key", it) }; if (e.gone) put("gone", true)
            }
    }).toString()

    /**
     * Deux listes en une : pour chaque titre, le changement le plus récent gagne (à égalité, celui de [b]) ; les retraits
     * de plus d'un an ([now]) sont oubliés. L'ordre : les derniers ajoutés d'abord.
     */
    fun merge(a: List<Entry>, b: List<Entry>, now: Long = System.currentTimeMillis()): List<Entry> {
        val out = LinkedHashMap<String, Entry>()
        (a + b).forEach { e ->
            val o = out[e.id]
            if (o == null || e.at >= o.at) out[e.id] = e
        }
        return out.values.filter { !it.gone || now - it.at < FORGET_MS }.sortedByDescending { it.added }
    }

    fun mergeJson(a: String?, b: String?, now: Long = System.currentTimeMillis()): String = write(merge(read(a), read(b), now))

    /** Ajoute [e] (daté [now]) : de nouveau là s'il avait été retiré. */
    fun added(list: List<Entry>, e: Entry, now: Long): List<Entry> =
        merge(list, listOf(e.copy(added = now, at = maxOf(now, (list.firstOrNull { it.id == e.id }?.at ?: 0) + 1), gone = false)), now)

    /** Retire le titre [id] (gardé comme retiré, pour l'autre appareil). */
    fun removed(list: List<Entry>, id: String, now: Long): List<Entry> {
        val o = list.firstOrNull { it.id == id } ?: return list
        return merge(list, listOf(o.copy(gone = true, at = maxOf(now, o.at + 1))), now)
    }

    // ---- Retrouver un titre dans les sources

    /** Le titre TMDB d'une tuile, sans réseau (identifiant de la source, sinon ce que le cache de TMDB sait déjà). */
    fun tmdbOf(i: HomeFeed.Item): Pair<Available.Type, Int>? {
        val type = if (i.isSeries) Available.Type.SHOW else Available.Type.MOVIE
        val cached = { t: String, y: Int?, s: Boolean -> Tmdb.cached(t, y, s)?.id }
        val id = runCatching {
            when (i) {
                is HomeFeed.Lib -> i.tile.movie?.let { Available.lanId(it, cached) }
                    ?: i.tile.episodes?.firstNotNullOfOrNull { Available.lanId(it, cached) }
                is HomeFeed.Vod -> i.movie?.let(Available::movieId) ?: i.series?.let(Available::seriesId)
                is HomeFeed.Web -> i.hit.tmdb
            }
        }.getOrNull()
        return id?.takeIf { it > 0 }?.let { type to it }
    }

    /** Ce qu'on retient d'une tuile ; [tmdb] : identifiant trouvé ailleurs (fiche ouverte), quand la tuile n'en a pas. */
    fun entryOf(i: HomeFeed.Item, tmdb: Int? = null): Entry {
        val known = tmdbOf(i) ?: tmdb?.takeIf { it > 0 }?.let { (if (i.isSeries) Available.Type.SHOW else Available.Type.MOVIE) to it }
        return Entry(idOf(known?.first, known?.second, i.key), i.title, HomeFeed.year(i), i.poster, i.isSeries,
            known?.first, known?.second, i.key)
    }

    /**
     * Chaque titre de [entries] et la tuile qui le donne aujourd'hui parmi [pool] (null : plus disponible). Par sa clé
     * d'abord, puis par son identifiant TMDB (une autre source peut le donner : le NAS a remplacé l'abonnement).
     * [tmdbOf] : l'identifiant d'une tuile (remplacé dans les essais).
     */
    fun resolve(entries: List<Entry>, pool: List<HomeFeed.Item>,
                tmdbOf: (HomeFeed.Item) -> Pair<Available.Type, Int>? = Watchlist::tmdbOf): List<Pair<Entry, HomeFeed.Item?>> {
        if (entries.isEmpty()) return emptyList()
        val byKey = pool.associateBy { it.key }
        val wanted = entries.filter { it.tmdb != null && it.type != null && byKey[it.key] == null }.map { it.id }.toHashSet()
        val byId = HashMap<String, HomeFeed.Item>()
        if (wanted.isNotEmpty()) for (i in pool) {
            val t = tmdbOf(i) ?: continue
            val id = idOf(t.first, t.second, null)
            if (id in wanted && id !in byId) { byId[id] = i; if (byId.size == wanted.size) break }
        }
        return entries.map { e -> e to (e.key?.let(byKey::get) ?: byId[e.id]) }
    }

    /** L'entrée de [entries] qui correspond à la tuile [i] (même clé, ou même titre TMDB) ; null : pas dans la liste. */
    fun find(entries: List<Entry>, i: HomeFeed.Item, tmdb: Int? = null): Entry? {
        entries.firstOrNull { it.key == i.key }?.let { return it }
        val id = entryOf(i, tmdb).id
        return entries.firstOrNull { it.id == id }
    }

    // ---- La liste de l'appareil

    private lateinit var prefs: SharedPreferences
    private val _items = MutableStateFlow<List<Entry>>(emptyList())
    /** La liste du profil choisi, sans les retraits, les derniers ajoutés d'abord. */
    val items: StateFlow<List<Entry>> = _items

    private val _changes = MutableStateFlow(0L)
    /** Change à chaque changement des listes de cet appareil (ici, ou repris de la télé ou d'un PC) : le PC relié relit. */
    val changes: StateFlow<Long> = _changes

    fun init(ctx: Context) {
        if (::prefs.isInitialized) return
        Profiles.init(ctx)
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        reload()
        Profiles.onSwitch { reload() }
    }

    /** Relit la liste du profil choisi (changement de profil, recopie reçue, fusion). */
    fun reload() {
        if (!::prefs.isInitialized) return
        _items.value = raw().filter { !it.gone }
    }

    private fun raw(key: String = Profiles.key(KEY)) = read(prefs.getString(key, null))

    private fun save(list: List<Entry>) {
        prefs.edit().putString(Profiles.key(KEY), write(list)).apply()
        _items.value = list.filter { !it.gone }
        _changes.value++
    }

    fun has(i: HomeFeed.Item, tmdb: Int? = null): Boolean = find(_items.value, i, tmdb) != null

    /** Met la tuile [i] de côté, ou l'en retire si elle y est déjà. Vrai : elle y est maintenant. */
    fun toggle(i: HomeFeed.Item, tmdb: Int? = null): Boolean {
        if (!::prefs.isInitialized) return false
        val now = System.currentTimeMillis()
        val there = find(_items.value, i, tmdb)
        save(if (there != null) removed(raw(), there.id, now) else added(raw(), entryOf(i, tmdb), now))
        return there == null
    }

    fun remove(id: String) {
        if (!::prefs.isInitialized) return
        save(removed(raw(), id, System.currentTimeMillis()))
    }

    /** Toutes les listes (une par profil, retraits compris), pour la télé et le PC : clé → liste en JSON. */
    fun allJson(): JSONObject = JSONObject().apply {
        if (!::prefs.isInitialized) return@apply
        prefs.all.forEach { (k, v) -> if ((k == KEY || k.startsWith("$KEY:")) && v is String) put(k, v) }
    }

    /** Les listes d'un autre appareil (télé, PC), réunies avec celles d'ici. */
    fun mergeAll(o: JSONObject?) {
        if (o == null || !::prefs.isInitialized) return
        val e = prefs.edit()
        var changed = false
        o.keys().forEach { k ->
            if (k != KEY && !k.startsWith("$KEY:")) return@forEach
            val mine = prefs.getString(k, null)
            val m = mergeJson(mine, o.optString(k))
            if (m != write(read(mine))) { e.putString(k, m); changed = true }
        }
        if (!changed) return
        e.commit()
        reload()
        _changes.value++
    }
}
