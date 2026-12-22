package com.rollandostudio.universaltvcast.ui

import android.content.Context
import com.rollandostudio.universaltvcast.R

/**
 * Les listes de chaînes nomment leurs catégories en anglais, à peu près toujours les mêmes : elles s'affichent dans la
 * langue du téléphone (mêmes règles que le programme pour PC). Une catégorie inconnue garde son nom.
 */
internal object ChannelGroups {
    private val SAME = mapOf("cars" to "auto", "classics" to "classic", "undefined" to "other", "legislative" to "politics", "sport" to "sports",
        "movie" to "movies", "religion" to "religious", "shopping" to "shop", "outdoors" to "outdoor", "children" to "kids", "tv" to "general")
    private val NAMES = mapOf(
        "auto" to R.string.chan_group_auto, "business" to R.string.chan_group_business, "classic" to R.string.chan_group_classic,
        "cooking" to R.string.chan_group_cooking, "culture" to R.string.chan_group_culture, "education" to R.string.chan_group_education,
        "entertainment" to R.string.chan_group_entertainment, "general" to R.string.chan_group_general, "kids" to R.string.chan_group_kids,
        "politics" to R.string.chan_group_politics, "lifestyle" to R.string.chan_group_lifestyle, "movies" to R.string.chan_group_movies,
        "news" to R.string.chan_group_news, "outdoor" to R.string.chan_group_outdoor, "relax" to R.string.chan_group_relax,
        "religious" to R.string.chan_group_religious, "series" to R.string.chan_group_series, "science" to R.string.chan_group_science,
        "shop" to R.string.chan_group_shop, "sports" to R.string.chan_group_sports, "travel" to R.string.chan_group_travel,
        "weather" to R.string.chan_group_weather, "other" to R.string.chan_group_other)
    private val GENRES = setOf("action", "adventure", "animation", "comedy", "crime", "documentary", "drama", "family", "fantasy", "history",
        "horror", "music", "mystery", "romance", "scifi", "thriller", "war", "western")

    /** « News;Sports » → « Infos », « Sport ». */
    fun of(ctx: Context, raw: String): List<String> = raw.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { g ->
        val k = g.lowercase().let { SAME[it] ?: it }
        NAMES[k]?.let(ctx::getString) ?: if (k in GENRES) Labels.genre(ctx, k) else g
    }.distinct()
}
