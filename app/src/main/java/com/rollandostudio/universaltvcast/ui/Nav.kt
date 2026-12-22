package com.rollandostudio.universaltvcast.ui

import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.HomeFeed
import com.rollandostudio.universaltvcast.lan.LanStore
import kotlinx.coroutines.flow.MutableStateFlow

// La navigation de l'appli : l'onglet affiché, les écrans et fenêtres demandés d'ailleurs (widgets, autres applis).

enum class Tab { HOME, SEARCH, BROWSER, PLAYER }

/** Onglet affiché ; les intentions venues d'autres applis basculent sur « Lecture ». */
object Nav {
    val tab = MutableStateFlow(Tab.HOME)
    val openUrl = MutableStateFlow<String?>(null)
    /** Épisode suivant à charger en arrière-plan (sa vidéo part sans repasser par le navigateur). */
    val nextEpisode = MutableStateFlow<String?>(null)
    /** Épisode suivant en cours de recherche (le bouton le montre). */
    val nextLoading = MutableStateFlow(false)
    /** Page d'une carte « Reprendre » rouverte en arrière-plan : sa vidéo part seule, sans montrer le site. */
    val resuming = MutableStateFlow<String?>(null)
    /** Choix demandé par le widget « Photos et vidéos » : "photos" ou "videos". */
    val pick = MutableStateFlow<String?>(null)
    /** Panneau d'aide ouvert (bouton « ? », secousse, lien dans une erreur). */
    val help = MutableStateFlow(false)
    /** Fenêtre du mode Ambiance ouverte (depuis l'accueil ou la Personnalisation). */
    val ambiance = MutableStateFlow(false)
    /** Demande d'ouvrir le choix de la télé (depuis l'aide). */
    val tvs = MutableStateFlow(false)
    /** Écran des listes de chaînes ouvert : id de la liste à montrer ("" : la première). */
    val iptv = MutableStateFlow<String?>(null)
    /** Ouvrir l'écran Chaînes directement sur les films ou les séries (« MOVIES » / « SERIES ») d'une catégorie (ou null). */
    val vodStart = MutableStateFlow<Pair<String, String?>?>(null)
    /** Écran « Sources » ouvert. */
    val sources = MutableStateFlow(false)
    /** Ouvrir la fenêtre « Colle un lien » depuis un autre écran (abonnement IPTV de l'écran Sources). */
    val pasteLink = MutableStateFlow(false)
    /** Fenêtre « Source ajoutée » (première source ou premier abonnement). */
    val sourceAdded = MutableStateFlow(false)
    /** L'appli est réduite en petite fenêtre « image dans l'image » : seule la vidéo est montrée. */
    val pip = MutableStateFlow(false)
    /** Page « Réseau » (ordinateurs, NAS) ouverte par-dessus l'accueil. */
    val network = MutableStateFlow(false)
    /** Dossier favori à ouvrir directement en arrivant sur « Réseau ». */
    val networkFolder = MutableStateFlow<LanStore.Folder?>(null)
    /** Ordinateur à relier, dont le QR code vient d'être lu : une fenêtre demande confirmation. */
    val pcToLink = MutableStateFlow<PcToLink?>(null)
    /** Fiche d'un film ou d'une série à ouvrir (lien « universaltvcast://title/… » venu de Contrechamp). */
    val openTitle = MutableStateFlow<HomeFeed.Item?>(null)
    /** Texte à chercher en arrivant sur l'onglet Rechercher (titre demandé qui n'est plus disponible). */
    val searchQuery = MutableStateFlow<String?>(null)
    /** Filtre à poser en arrivant sur l'onglet Rechercher (« Tout voir » d'une rangée de l'accueil). */
    val searchFilter = MutableStateFlow<SearchFilter?>(null)
    /** Titre d'une source ouverte vu chez plusieurs services : la fenêtre « Où le regarder » est ouverte. */
    val chooseHit = MutableStateFlow<com.rollandostudio.universaltvcast.data.OpenSources.Hit?>(null)
    /** Le navigateur affiche son bouton « N vidéos » (en bas à droite). */
    val browserVideoButton = MutableStateFlow(false)
}

/** Lance une vidéo (sur la télé ou le téléphone, selon le choix en cours) et montre l'écran de lecture. */
fun playNow(m: Media, toTv: Boolean = false) {
    TvCast.open(m, toTv = toTv)
    Nav.tab.value = Tab.PLAYER
}
