package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.cos
import kotlin.math.sin

/**
 * Le défilement d'une fenêtre glissante ([sheetScroll]) avec un doigt qui part sur un élément touchable, comme sur un
 * vrai téléphone : le pouce ne monte jamais tout droit, il part un peu de biais. Le geste doit toujours faire défiler.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SheetScrollTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var list: LazyListState
    private var slop = 0f

    private fun page(withSheetScroll: Boolean) {
        rule.setContent {
            list = rememberLazyListState()
            slop = LocalViewConfiguration.current.touchSlop
            Box(Modifier.size(400.dp, 600.dp)) {
                LazyColumn((if (withSheetScroll) Modifier.sheetScroll(list) else Modifier).testTag("page"), state = list) {
                    items(60) { i ->
                        // Des cartes touchables partout : le doigt part toujours sur l'une d'elles.
                        Box(Modifier.fillMaxWidth().height(80.dp).clickable { }.testTag("carte$i"))
                    }
                }
            }
        }
    }

    private fun scrolled() = rule.runOnIdle { list.firstVisibleItemIndex * 10_000 + list.firstVisibleItemScrollOffset }

    /**
     * Glissement vers le haut parti sur une carte, dans une direction à [angle] degrés de la verticale, à petits pas
     * de [step] px (un doigt lent fait de petits pas, un doigt rapide de grands). Rend le défilement obtenu.
     */
    private fun swipeUp(angle: Double, step: Float): Int {
        val before = scrolled()
        val rad = Math.toRadians(angle)
        val dir = Offset(sin(rad).toFloat(), -cos(rad).toFloat())
        rule.onNodeWithTag("page").performTouchInput {
            down(center)
            var moved = 0f
            while (moved < 400f) { moveBy(dir * step); moved += step }
            up()
        }
        rule.mainClock.advanceTimeBy(2_000)
        return scrolled() - before
    }

    /** Taux de réussite sur des angles de 0 à 50° (pouce de biais) et des pas de 2 à 40 px. */
    private fun successes(withSheetScroll: Boolean): Pair<Int, Int> {
        page(withSheetScroll)
        var ok = 0; var n = 0
        for (angle in listOf(0.0, 10.0, 20.0, 30.0, 40.0, 50.0)) for (step in listOf(2f, 5f, 10f, 20f, 40f)) {
            n++
            if (swipeUp(angle, step) > 100) ok++ else println("  bloqué : $angle° de biais, pas de $step px")
            // Retour en haut entre deux essais (sans geste) : chaque essai part du même endroit.
            rule.runOnIdle { kotlinx.coroutines.runBlocking { list.scrollToItem(0) } }
        }
        println("sheetScroll=$withSheetScroll : $ok/$n balayages ont fait défiler (seuil du toucher : $slop px)")
        return ok to n
    }

    // ------------------------------------------------------------------ dans une vraie fenêtre (AppSheet, Material 3)

    private var dismissed = false
    /** Changer ce numéro rouvre une fenêtre neuve (page tout en haut) : chaque essai part du même endroit. */
    private val round = mutableIntStateOf(0)

    private fun sheet() {
        dismissed = false
        rule.setContent {
            slop = LocalViewConfiguration.current.touchSlop
            key(round.intValue) {
                AppSheet(onDismiss = { dismissed = true }, full = true) {
                    items(60) { i -> Box(Modifier.fillMaxWidth().height(80.dp).clickable { }.testTag("carte$i")) }
                }
            }
        }
        rule.mainClock.advanceTimeBy(2_000)
    }

    private fun reopen() { rule.runOnIdle { round.intValue++ }; rule.mainClock.advanceTimeBy(2_000) }

    /** Haut de la carte à l'écran ; null si elle est sortie de la page (la page a beaucoup défilé). */
    private fun top(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
        .firstOrNull()?.boundsInRoot?.top

    /** Glissement parti sur la carte [tag], de biais ([angle] degrés), petits pas ; vers le haut si [up]. */
    private fun drag(tag: String, angle: Double, step: Float, length: Float, up: Boolean) {
        val rad = Math.toRadians(angle)
        val dir = Offset(sin(rad).toFloat(), (if (up) -1f else 1f) * cos(rad).toFloat())
        rule.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
            down(center)
            var moved = 0f
            while (moved < length) { moveBy(dir * step); moved += step }
            up()
        }
        rule.mainClock.advanceTimeBy(2_000)
    }

    @Test fun `fenêtre - pouce de biais sur une carte fait défiler la page`() {
        sheet()
        var ok = 0; var n = 0
        for (angle in listOf(0.0, 10.0, 20.0, 30.0, 40.0, 50.0)) for (step in listOf(2f, 5f, 10f, 20f)) {
            n++
            val before = top("carte3")!!
            drag("carte3", angle, step, 160f, up = true)
            val after = top("carte3")
            val moved = if (after == null) Float.MAX_VALUE else before - after
            if (moved > 60f) ok++ else println("  bloqué dans la fenêtre : $angle°, pas de $step px (déplacement $moved)")
            assertTrue("la fenêtre s'est fermée", !dismissed)
            reopen()
        }
        println("fenêtre : $ok/$n balayages ont fait défiler (seuil du toucher : $slop px)")
        assertEquals(n, ok)
    }

    @Test fun `fenêtre - un élan vers le bas qui arrive en haut ne ferme pas la fenêtre`() {
        sheet()
        drag("carte2", 0.0, 20f, 300f, up = true)
        val sheetTop = top("carte0") ?: -1000f
        // Grand geste rapide vers le bas, parti page défilée : la page remonte, la fenêtre reste.
        rule.onNodeWithTag("carte6", useUnmergedTree = true).performTouchInput { swipeDown(centerY, centerY + 700f, durationMillis = 80) }
        rule.mainClock.advanceTimeBy(3_000)
        assertTrue("fenêtre fermée par l'élan", !dismissed)
        assertTrue("la page n'est pas revenue en haut", (top("carte0") ?: -1000f) > sheetTop)
    }

    @Test fun `fenêtre - tirer vers le bas depuis le haut ferme la fenêtre`() {
        sheet()
        rule.onNodeWithTag("carte1", useUnmergedTree = true).performTouchInput { swipeDown(centerY, centerY + 900f, durationMillis = 200) }
        rule.mainClock.advanceTimeBy(3_000)
        assertTrue("la fenêtre ne se ferme plus au geste classique", dismissed)
    }

    @Test fun `liste ordinaire - témoin`() {
        val (ok, n) = successes(withSheetScroll = false)
        assertEquals(n, ok)
    }

    @Test fun `fenêtre glissante - un pouce de biais fait défiler comme tout droit`() {
        val (ok, n) = successes(withSheetScroll = true)
        assertEquals(n, ok)
    }

    @Test fun `fenêtre glissante - glissement tout droit`() {
        page(withSheetScroll = true)
        assertTrue(swipeUp(0.0, 10f) > 300)
    }
}
