package com.rollandostudio.universaltvcast.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Les mesures de l'appli télé, en un seul endroit : chaque écran les prend ici au lieu d'écrire ses propres chiffres,
 * pour que marges, écarts, coins et tailles de vignettes soient partout les mêmes (demande de Guillaume, 2026-12-04).
 * Le téléphone a l'équivalent dans `Tiles` (app, MediaCard.kt).
 */
object TvDims {
    /** Marge à gauche (et à droite des rangées et grilles) de tous les écrans. */
    val edge = 40.dp
    /** Haut des écrans : titre de page, bandeau. */
    val top = 54.dp
    /** Les textes s'arrêtent là avant le bord droit (le bandeau laisse plus de place à son image). */
    val textEnd = 300.dp
    val heroTextEnd = 400.dp
    /** Bas des grilles, pour que la dernière rangée ne colle pas au bord. */
    val bottom = 60.dp

    /** Écart entre deux vignettes d'une rangée ou d'une grille (colonnes de la largeur exacte des vignettes), et entre deux lignes d'une grille. */
    val gap = 16.dp
    val gridRowGap = 20.dp
    /** Sous une vignette, son nom (assez loin pour que la vignette agrandie par la sélection ne le touche pas). */
    val nameGap = 14.dp

    /** Coins : vignettes 16:9 et carrées, affiches (plus étroites). Les boutons sont des capsules (moitié de la hauteur). */
    val cardCorner = 14.dp
    val posterCorner = 12.dp

    /** Vignette 16:9 (reprise, épisode). */
    val wideW = 220.dp; val wideH = 124.dp
    /** Petite vignette (couleur, chaîne, « tout voir »). */
    val tileW = 132.dp; val tileH = 82.dp
    /** Affiche (2:3). */
    val posterW = 104.dp; val posterH = 156.dp
    /** Grande vignette des idées d'ambiance. */
    val ideaW = 190.dp; val ideaH = 110.dp

    /** Boutons : hauteur normale, et grande (bouton principal, bouton avec une seconde ligne). */
    val button = 44.dp
    val buttonBig = 52.dp

    /** Agrandissement à la sélection : vignettes, boutons, lignes larges (menu, champ de recherche). */
    const val scaleCard = 1.08f
    const val scaleButton = 1.06f
    const val scaleWide = 1.02f
}

/** Les couleurs fixes de la télé (le reste vient du thème de l'appli). */
object TvColors {
    /** Fond d'un bouton éteint, sur fond sombre ou sur une image. */
    val buttonBg = Color.White.copy(alpha = 0.16f)
    /** Vignette sans image (chaîne sans logo, épisode sans photo). */
    val emptyCard = Brush.linearGradient(listOf(Color(0xFF22303A), Color(0xFF15181D)))
    /** Le vert-bleu sombre de la lueur en haut à gauche, la même que sur le PC (#1b3a36), sur tous les écrans. */
    val teal = Color(0xFF1B3A36)

    /** La lueur : du vert-bleu en haut à gauche qui s'éteint vers le fond de l'appli (à poser derrière un écran). */
    val glow = Brush.radialGradient(0f to teal, 1f to teal.copy(alpha = 0f), center = androidx.compose.ui.geometry.Offset(220f, 120f), radius = 1500f)
    /** Fond du menu de gauche. */
    val menu = Color(0xFF0B0D10)
    /** L'étoile de la note. */
    val star = Color(0xFFFFC94D)
}

/** Le titre d'un écran (Chaînes, Ambiance, un dossier…), à sa place habituelle. */
@Composable
fun PageTitle(text: String, modifier: Modifier = Modifier.padding(start = TvDims.edge)) {
    Text(text, style = MaterialTheme.typography.displaySmall, modifier = modifier)
}

/** L'avancement d'une vidéo en bas d'une vignette (à mettre dans la boîte de la vignette, aligné en bas). */
@Composable
fun ProgressBar(p: Float, modifier: Modifier = Modifier) {
    Box(modifier.padding(10.dp).fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.3f))) {
        Box(Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
    }
}
