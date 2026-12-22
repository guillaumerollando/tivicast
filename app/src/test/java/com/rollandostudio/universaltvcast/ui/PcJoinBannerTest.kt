package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.cast.AppRemote
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.RemoteOffer
import com.rollandostudio.universaltvcast.cast.RemoteStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Le bandeau « Rejoindre la lecture » : ce qu'il dit, ses deux boutons, et qu'il s'en va quand la proposition part. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "fr")
class PcJoinBannerTest {
    @get:Rule val rule = createComposeRule()

    private object Pc : AppRemote {
        override val name = "Salon"
        override suspend fun play(m: Media) = false
        override suspend fun status(): RemoteStatus? = null
        override suspend fun control(action: String, value: Double) {}
    }

    @Test fun rejoindreOuFermer() {
        var offer by mutableStateOf<RemoteOffer?>(RemoteOffer(Pc, Media(url = "tivicast-pc://pc1/cast", title = "Dune"), "Salon", "pc1|Salon|1"))
        var joined = 0
        var closed = 0
        rule.setContent {
            Box(Modifier.size(400.dp, 700.dp)) { PcJoinBanner(offer, bottom = 100.dp, onJoin = { joined++ }, onDismiss = { closed++ }) }
        }
        rule.onNodeWithText("Ton PC diffuse sur Salon").assertIsDisplayed()
        rule.onNodeWithText("Dune").assertIsDisplayed()
        rule.onNodeWithText("Rejoindre la lecture").performClick()
        rule.onNodeWithContentDescription("Fermer").performClick()
        rule.runOnIdle { assertEquals(1, joined); assertEquals(1, closed) }
        // Télé sans nom.
        offer = offer!!.copy(tv = "")
        rule.onNodeWithText("Ton PC diffuse sur une télé").assertIsDisplayed()
        // La lecture du PC s'arrête : le bandeau redescend et disparaît.
        offer = null
        rule.mainClock.advanceTimeBy(1000)
        rule.waitForIdle()
        rule.onNodeWithText("Rejoindre la lecture").assertDoesNotExist()
    }

    /** Sur l'écran de lecture, il se pose en haut (en bas, il cacherait les commandes de lecture). */
    @Test fun enHautSurLEcranDeLecture() {
        val offer = RemoteOffer(Pc, Media(url = "tivicast-pc://pc1/cast", title = "Dune"), "Salon", "pc1|Salon|1")
        rule.setContent {
            Box(Modifier.size(400.dp, 700.dp)) { PcJoinBanner(offer, bottom = 100.dp, onJoin = {}, onDismiss = {}, top = 80.dp) }
        }
        val b = rule.onNodeWithText("Ton PC diffuse sur Salon").getUnclippedBoundsInRoot()
        assertTrue("en haut : ${b.top}", b.top < 160.dp && b.top > 80.dp)
    }
}
