package com.rollandostudio.universaltvcast.ui

import com.rollandostudio.universaltvcast.data.Profiles
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import kotlinx.coroutines.launch
import com.rollandostudio.universaltvcast.core.R as CoreR

// L'accueil du nouveau venu : présentation, grandes tuiles pour caster, contenu gratuit pour essayer.

/**
 * L'accueil du nouveau venu (rien à reprendre, aucune source) : la présentation, les quatre façons de caster en
 * grandes tuiles, les autres sources, du contenu gratuit pour essayer tout de suite.
 */
@Composable
internal fun NewcomerHome(
    onBrowse: (String?) -> Unit,
    onPickFile: () -> Unit,
    onNetwork: () -> Unit,
    onPickPhotos: () -> Unit,
    onPasteLink: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    // Profil enfant : ni sites web, ni lien à coller, ni listes de chaînes, ni « Pour commencer » (KidFilter).
    val kid by Profiles.isKid.collectAsState()
    val shown = KidFilter.actions(kid)
    // « Coller un lien » de la carte des chaînes gratuites : on remonte jusqu'à la tuile et on la met en surbrillance,
    // pour montrer où elle se trouve (on la touchera soi-même la prochaine fois).
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showLinkTile by remember { mutableStateOf(false) }
    LaunchedEffect(showLinkTile) { if (showLinkTile) { kotlinx.coroutines.delay(3200); showLinkTile = false } }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp + LocalBottomInset.current),
        verticalArrangement = Arrangement.spacedBy(Gaps.section),
    ) {
        item {
            Box(
                Modifier
                    .padding(horizontal = Screen.edge)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.hero))
                    .background(Brush.linearGradient(listOf(c.primaryContainer, c.secondaryContainer)))
                    .castArcs(c.onPrimaryContainer)
                    .padding(22.dp)
            ) {
                Column {
                    Icon(painterResource(CoreR.drawable.ic_logo), null, Modifier.size(36.dp), tint = c.onPrimaryContainer)
                    Spacer(Modifier.height(10.dp))
                    Text(stringResource(R.string.home_title), style = MaterialTheme.typography.headlineSmall,
                        color = c.onPrimaryContainer, modifier = Modifier.semantics { heading() })
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.home_subtitle), style = MaterialTheme.typography.bodyLarge,
                        color = c.onPrimaryContainer.copy(alpha = Alpha.onColorSecondary))
                }
            }
        }

        // Les quatre façons de caster, en grandes tuiles aux couleurs des actions (les mêmes que « Caster autre chose »).
        item {
            Column(Modifier.padding(horizontal = Tiles.edge), verticalArrangement = Arrangement.spacedBy(Tiles.gap)) {
                // Deux par rangée ; profil enfant : sans « Sites web » ni « Coller un lien », Album et Réseau côte à côte.
                val big = buildList<@Composable RowScope.() -> Unit> {
                    if (KidFilter.Action.WEB in shown) add { BigActionTile(Icons.Rounded.Public, stringResource(R.string.home_browse_tile), stringResource(R.string.home_browse_short), ActionColors.WEB, Modifier.weight(1f)) { onBrowse(null) } }
                    add { BigActionTile(Icons.Rounded.PhotoLibrary, stringResource(CoreR.string.home_photos), stringResource(R.string.home_photos_short), ActionColors.ALBUM, Modifier.weight(1f), onClick = onPickPhotos) }
                    add { BigActionTile(Icons.Rounded.Lan, stringResource(R.string.home_network), stringResource(R.string.home_network_short), ActionColors.NETWORK, Modifier.weight(1f), onClick = onNetwork) }
                    if (KidFilter.Action.LINK in shown) add { BigActionTile(Icons.Rounded.Link, stringResource(R.string.home_link), stringResource(R.string.home_link_short), ActionColors.LINK, Modifier.weight(1f),
                        highlight = showLinkTile, onClick = { showLinkTile = false; onPasteLink() }) }
                }
                big.chunked(2).forEach { pair -> Row(horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) { pair.forEach { it() } } }
            }
        }
        // Les autres sources (listes de chaînes, fichiers) : en tuiles, comme sur l'accueil d'un habitué.
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = Tiles.edge), horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
                if (KidFilter.Action.LISTS in shown) item { ActionTile(Icons.Rounded.LiveTv, stringResource(R.string.home_lists_tile), ActionColors.LISTS) { Nav.iptv.value = "" } }
                item { ActionTile(Icons.Rounded.FolderOpen, stringResource(R.string.home_files_tile), ActionColors.FILES, onClick = onPickFile) }
                item { AmbianceTile() }
            }
        }

        // Nouveau venu : du contenu gratuit et légal pour essayer l'appli tout de suite.
        item {
            StarterSection(onBrowse = { onBrowse(it) }, onPasteLink = {
                scope.launch { listState.animateScrollToItem(1); showLinkTile = true }
            })
        }

        // Astuce : ouvrir une vidéo depuis une autre appli (« Partager », « Ouvrir avec »).
        item { OtherAppTip() }
        item { Spacer(Modifier.height(16.dp)) }
    }
}
