package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Téléphone couché (ou fenêtre plus large que haute) : l'écran de lecture se met sur deux colonnes. */
@Composable
internal fun isLandscape(): Boolean =
    LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

/**
 * Mise en page commune des écrans de lecture (ambiance, vidéo ou musique sur la télé, chaîne, album photo), sur le
 * modèle de l'Ambiance. Debout : l'image en haut, sur toute la largeur, puis les commandes, le tout défile.
 * Couché : l'image à gauche, la plus grande qui tienne en hauteur, et les commandes à droite, qui défilent seules.
 * [preview] reçoit la largeur à prendre ; il pose lui-même son rapport (16/9, 4/3).
 */
@Composable
internal fun PlayerLayout(
    preview: @Composable (Modifier) -> Unit,
    ratio: Float = 16f / 9f,
    spacing: Dp = 12.dp,
    controls: @Composable ColumnScope.() -> Unit,
) {
    if (isLandscape()) {
        Row(
            Modifier.fillMaxSize().padding(bottom = LocalBottomInset.current).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            BoxWithConstraints(Modifier.weight(1.15f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                // Le plus grand cadre qui tienne dans la place (ni sous l'en-tête, ni sous la barre d'onglets).
                preview(Modifier.width(minOf(maxWidth, maxHeight * ratio)))
            }
            Column(
                Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically), content = controls,
            )
        }
    } else {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            preview(Modifier.fillMaxWidth())
            controls()
            Spacer(Modifier.height(8.dp + LocalBottomInset.current))
        }
    }
}
