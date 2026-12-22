package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Velocity

/**
 * À poser sur la liste d'une fenêtre glissante (`ModalBottomSheet`) : la fenêtre ne descend que si le geste vers le
 * bas a commencé page tout en haut (ou par sa poignée), comme une fenêtre glissante Android classique.
 *
 * Sans ça, la fenêtre de Material 3 se ferme toute seule : l'élan d'un défilement qui arrive en haut de la page lui
 * est passé. C'est la règle de défilement imbriqué ([SheetScrollRule]) qui l'en empêche.
 *
 * Ne JAMAIS « consommer » ici les mouvements du doigt (`change.consume()`) : la liste attend que le doigt ait
 * parcouru son seuil À LA VERTICALE avant de prendre le geste, et elle abandonne le geste pour de bon si quelqu'un
 * d'autre a consommé un mouvement avant. Une version précédente consommait dès que le doigt avait bougé du seuil
 * en DIAGONALE : un pouce qui part un peu de biais (le cas de presque tous les gestes réels, surtout lents, sur les
 * écrans qui relèvent le doigt 120 à 240 fois par seconde) franchissait ce seuil avant la liste, qui lâchait le
 * geste : la page ne défilait plus « une fois sur deux » (vu sur plusieurs téléphones, voir SheetScrollTest).
 * La liste prend d'elle-même tout glissement vertical avant la fenêtre (elle est dedans, elle passe en premier).
 */
@Composable
fun Modifier.sheetScroll(list: LazyListState): Modifier {
    val rule = remember(list) { SheetScrollRule() }
    return this
        // Où en est la page quand le doigt se pose (avant que la liste ne bouge). Lecture seule : rien n'est consommé.
        .pointerInput(rule) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                rule.fromTop = !list.canScrollBackward
            }
        }
        .nestedScroll(rule)
}

/** Le reste d'un défilement ou d'un élan ne va à la fenêtre que pour un geste vers le bas parti du haut de la page. */
private class SheetScrollRule : NestedScrollConnection {
    @Volatile var fromTop = true
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) =
        if (fromTop && available.y > 0f) Offset.Zero else available.copy(x = 0f)
    override suspend fun onPostFling(consumed: Velocity, available: Velocity) =
        if (fromTop && available.y > 0f) Velocity.Zero else available.copy(x = 0f)
}
