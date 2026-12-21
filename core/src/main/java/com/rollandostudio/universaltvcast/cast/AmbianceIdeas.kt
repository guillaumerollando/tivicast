package com.rollandostudio.universaltvcast.cast

/** Couleur du mode Ambiance (tuile, fenêtre) : un bleu-vert profond, à part des actions. */
const val AMBIANCE_COLOR = 0xFF16A3B8

/**
 * Une idée d'ambiance toute faite : des images, un style de musique, pour le visualiseur ceux qui vont avec, et la
 * durée de chaque photo ou visualiseur ([seconds]) : longue pour les ambiances calmes, courte pour les rythmées.
 */
class AmbianceIdea(val theme: Ambiance.Theme, val mood: Ambiance.Mood, val seconds: Int, val color: Long, val viz: List<Visualizer.Style>? = null) {
    // Les visualiseurs sans leur ordre : ceux réglés sont rangés dans l'ordre de la liste (Électro ne se voyait jamais choisie).
    fun matches(t: Ambiance.Theme, m: Ambiance.Mood, v: List<Visualizer.Style>) = t == theme && m == mood && (viz == null || v.toSet() == viz.toSet())
    fun apply() { Ambiance.setTheme(theme); Ambiance.setMood(mood); viz?.let { Ambiance.setVizSet(it) }; Ambiance.setSeconds(seconds) }
}

// Par ordre d'intérêt probable, en alternant visualiseur et photos (choix de Guillaume, 2026-12-03).
val AMBIANCE_IDEAS = listOf(
    AmbianceIdea(Ambiance.Theme.VISUALIZER, Ambiance.Mood.LOFI, 90, 0xFF8E5BD6, listOf(Visualizer.Style.JAPAN_SEA, Visualizer.Style.CUTOUTS, Visualizer.Style.LAVA, Visualizer.Style.JELLYFISH)),
    AmbianceIdea(Ambiance.Theme.MUSEUM, Ambiance.Mood.CLASSICAL, 180, 0xFFB8862F),
    AmbianceIdea(Ambiance.Theme.VISUALIZER, Ambiance.Mood.HIPHOP, 60, 0xFFE0603A, listOf(Visualizer.Style.BARS, Visualizer.Style.CIRCLE, Visualizer.Style.GROOVY, Visualizer.Style.SYNTHWAVE, Visualizer.Style.MEMPHIS)),
    AmbianceIdea(Ambiance.Theme.CITIES, Ambiance.Mood.JAZZ, 120, 0xFF2E5FB8),
    // Psyché et hypnotique (choix de Guillaume).
    AmbianceIdea(Ambiance.Theme.VISUALIZER, Ambiance.Mood.ELECTRO, 60, 0xFFD6338F, listOf(Visualizer.Style.KALEIDO, Visualizer.Style.TUNNEL, Visualizer.Style.MANDALA, Visualizer.Style.LIGHT_HEART)),
    AmbianceIdea(Ambiance.Theme.LANDSCAPES, Ambiance.Mood.REGGAE, 90, 0xFF2E9E57),
    AmbianceIdea(Ambiance.Theme.LAKES, Ambiance.Mood.PIANO, 180, 0xFF4F6E8F),
    AmbianceIdea(Ambiance.Theme.FORESTS, Ambiance.Mood.AMBIENT, 180, 0xFF2F8C7A),
    AmbianceIdea(Ambiance.Theme.SPACE, Ambiance.Mood.LOUNGE, 120, 0xFFC25A7C),
)

/**
 * La couleur d'une ambiance : celle de l'idée d'où elle vient (Électro : magenta…), sinon celle du favori qui lui
 * correspond, sinon la couleur de l'Ambiance. Sert aux écrans et à la notification.
 */
fun ambianceColorOf(theme: Ambiance.Theme, mood: Ambiance.Mood): Long =
    AMBIANCE_IDEAS.firstOrNull { it.matches(theme, mood, Ambiance.vizSet.value) }?.color
        ?: AMBIANCE_IDEAS.firstOrNull { it.theme == theme && it.mood == mood }?.color
        ?: Ambiance.presets.value.firstOrNull { it.theme == theme && it.mood == mood && it.color != null }?.color
        ?: AMBIANCE_COLOR
