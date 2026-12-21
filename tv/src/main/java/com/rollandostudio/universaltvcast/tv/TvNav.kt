package com.rollandostudio.universaltvcast.tv

import androidx.compose.runtime.mutableStateListOf
import com.rollandostudio.universaltvcast.lan.LanStore

/** Les écrans de l'appli télé. Le menu en ouvre cinq ; les autres s'ouvrent depuis l'accueil. */
sealed class Screen {
    data object Home : Screen()
    data object Search : Screen()
    data object Channels : Screen()
    data object Ambiance : Screen()
    data object Settings : Screen()
    data class Folder(val folder: LanStore.Folder, val path: List<Pair<String, String>> = emptyList()) : Screen()
    data object Player : Screen()
    data object AmbiancePlay : Screen()
    data object Link : Screen()
    /** Relier un ordinateur : le code qu'il affiche se tape à la télécommande. */
    data class LinkPc(val pc: com.rollandostudio.universaltvcast.pc.Pc.Found) : Screen()
    /** La fiche d'un film ou d'une série ; [from] : l'écran d'où on l'ouvre (son entrée reste allumée dans le menu). */
    data class Detail(val item: com.rollandostudio.universaltvcast.data.HomeFeed.Item, val from: Screen = Home) : Screen()
}

/** Pile des écrans : Retour revient au précédent ; les entrées du menu repartent de l'accueil. */
object TvNav {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    val current: Screen get() = stack.last()
    fun go(s: Screen) { if (current != s) { left = null; stack.add(s) } }
    fun menu(s: Screen) { stack.clear(); stack.add(Screen.Home); if (s != Screen.Home) stack.add(s) }
    /** Où l'on était sur l'accueil (rangée, vignette) : on y revient en sortant du lecteur ou d'une fiche. */
    var homeSpot: Pair<Int, Int>? = null

    /** Le bandeau de l'accueil au moment où on l'a quitté : il est déjà là au retour (pas de titre de l'appli qui clignote). */
    var homeHero: Hero? = null
    /** L'écran qu'on vient de quitter par Retour : l'accueil revient de la fiche en remontant ses rangées. */
    var left: Screen? = null
        private set

    /** false : on est à l'accueil (Retour quitte l'appli). */
    fun back(): Boolean = if (stack.size > 1) { left = stack.removeAt(stack.lastIndex); true } else false
}
