package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.data.Profiles
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.pc.Pc

/** Âges proposés pour un profil enfant. */
private val AGES = listOf(6, 10, 12, 16)

/** Le nom d'un profil (null : celui de départ, « Principal » tant qu'on ne l'a pas nommé). */
@Composable
internal fun profileName(p: Profiles.Profile?): String {
    val main by Profiles.main.collectAsState()
    return (p ?: main).name.ifBlank { stringResource(R.string.profile_main) }
}

/** La pastille d'un profil : son initiale sur sa couleur (null : celui de départ ; sans couleur choisie : celle de l'appli). */
@Composable
internal fun ProfileDot(p: Profiles.Profile?, size: Int = 36) {
    val c = MaterialTheme.colorScheme
    val main by Profiles.main.collectAsState()
    val q = p ?: main
    val own = q.color != 0L
    Box(Modifier.size(size.dp).background(if (own) Color(q.color) else c.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        Text((profileName(p).firstOrNull() ?: '?').uppercase(),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = if (own) Color.Black.copy(alpha = 0.8f) else c.onPrimaryContainer)
    }
}

/** Ligne des réglages : le profil choisi (ou l'invitation à en ajouter). */
@Composable
internal fun ProfileSettingsRow(onOpen: () -> Unit) {
    val all by Profiles.all.collectAsState()
    val now by Profiles.current.collectAsState()
    val main by Profiles.main.collectAsState()
    val p = all.firstOrNull { it.id == now }
    val any = all.isNotEmpty() || main.name.isNotBlank() || main.kid || main.color != 0L
    // Comme les autres réglages, avec la pastille du profil à la place de l'icône.
    ListItem(
        headlineContent = { Text(stringResource(R.string.profile_title)) },
        supportingContent = { Text(if (!any) stringResource(R.string.profile_sub_none) else profileName(p)) },
        leadingContent = { ProfileDot(p, 26) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.selectable(false, role = Role.Button, onClick = onOpen),
    )
}

/**
 * Les profils : un toucher pour changer, le crayon pour modifier (le profil de départ aussi), « Ajouter un profil » en bas.
 * Relié à un PC qui connaît les profils : il le dit (le PC range ce que regarde ce téléphone dans son profil, et peut le
 * changer), et quand le PC l'a changé, le profil choisi le dit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfilesSheet(onDismiss: () -> Unit) {
    val all by Profiles.all.collectAsState()
    val now by Profiles.current.collectAsState()
    val main by Profiles.main.collectAsState()
    val pcs by Pc.profilePcs.collectAsState()
    val setBy by Pc.profileSetBy.collectAsState()
    var editing by remember { mutableStateOf<Profiles.Profile?>(null) }
    var adding by remember { mutableStateOf(false) }
    if (adding || editing != null) ProfileDialog(editing) { adding = false; editing = null }
    val pcName = pcs.firstNotNullOfOrNull { Pc.saved(it)?.name }
    AppSheet(onDismiss, title = stringResource(R.string.profile_title), edgeToEdge = true, gap = 0.dp) {
        item(key = "explain") {
            Column(Modifier.padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.profile_explain), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (pcName != null) Text(stringResource(R.string.profile_pc_same, pcName), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(listOf<Profiles.Profile?>(null) + all, key = { it?.id ?: Profiles.MAIN }) { p ->
            val id = p?.id ?: Profiles.MAIN
            val q = p ?: main
            val kidSub = q.maxAge?.let { stringResource(R.string.profile_kid_until, it) }
            // Choisi depuis le PC : le dire sur ce profil, tant que le téléphone y est.
            val fromPc = setBy?.takeIf { it.second == id && id == now }?.let { stringResource(R.string.pc_profile_set_short, it.first) }
            SettingRow(profileName(p), sub = listOfNotNull(kidSub, fromPc).joinToString(" · ").ifEmpty { null },
                leading = { ProfileDot(p) },
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (id == now) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                        IconButton(onClick = { editing = q }) { Icon(Icons.Rounded.Edit, stringResource(R.string.profile_edit)) }
                    }
                }) { Profiles.switchTo(id); onDismiss() }
        }
        item(key = "add") {
            SettingRow(stringResource(R.string.profile_add), leading = {
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) }
            }) { adding = true }
        }
    }
}

/**
 * Ajouter ou modifier un profil : prénom, couleur, et « Profil enfant » avec son âge. Le profil de départ
 * ([Profiles.MAIN]) aussi : son nom peut rester vide (« Principal »), sa couleur être celle de l'appli ; il ne se
 * supprime pas.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileDialog(p: Profiles.Profile?, close: () -> Unit) {
    val isMain = p?.id == Profiles.MAIN
    var name by remember { mutableStateOf(p?.name.orEmpty()) }
    var kid by remember { mutableStateOf(p?.kid == true) }
    var age by remember { mutableStateOf(p?.maxAge ?: 10) }
    var unknown by remember { mutableStateOf(p?.showUnknown == true) }
    var color by remember { mutableStateOf(p?.color ?: 0L) }
    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete && p != null && !isMain) {
        // Rouge comme le bouton qui a ouvert la question : on supprime.
        ConfirmDialog(stringResource(R.string.profile_delete_q, p.name), stringResource(R.string.profile_delete_sub),
            confirm = stringResource(R.string.profile_delete), onDismiss = { confirmDelete = false }, destructive = true) {
            Profiles.remove(p.id); close()
        }
        return
    }
    AlertDialog(onDismissRequest = close,
        title = { Text(stringResource(if (p == null) R.string.profile_add else R.string.profile_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it.take(30) }, label = { Text(stringResource(R.string.profile_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    placeholder = if (isMain) ({ Text(stringResource(R.string.profile_main)) }) else null)
                // La couleur de sa pastille : celle de l'appli (pour le profil de départ : telle qu'à l'origine), puis les autres.
                Text(stringResource(R.string.profile_color), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    (if (isMain) listOf(0L) + Profiles.COLORS.drop(1) else Profiles.COLORS).forEach { col ->
                        val on = color == col
                        val cs = MaterialTheme.colorScheme
                        Box(Modifier.size(34.dp)
                            .then(if (on) Modifier.border(2.dp, cs.onSurface, CircleShape) else Modifier)
                            .padding(4.dp)
                            .background(if (col == 0L) cs.primaryContainer else Color(col), CircleShape)
                            .selectable(on, role = Role.RadioButton) { color = col })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.profile_kid), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.profile_kid_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(kid, { kid = it })
                }
                if (kid) FlowRow(horizontalArrangement = Arrangement.spacedBy(Gaps.chip)) {
                    AGES.forEach { a -> FilterChip(selected = age == a, onClick = { age = a }, label = { Text(stringResource(R.string.profile_age_n, a)) }) }
                }
                // Vidéos dont l'âge est inconnu (vidéos perso, fichiers non reconnus) : cachées, sauf si on les permet.
                if (kid) Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.profile_unknown), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.profile_unknown_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(unknown, { unknown = it })
                }
                if (p != null && !isMain) TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.profile_delete), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = isMain || name.isNotBlank(), onClick = {
                val max = if (kid) age else null
                if (p == null) Profiles.add(name, max, unknown, color) else Profiles.edit(p.id, name, max, unknown, color)
                // Un profil enfant : l'âge conseillé de chaque titre de la vidéothèque est cherché.
                if (kid) Videotheque.refreshAges()
                close()
            }) { Text(stringResource(R.string.profile_save)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_cancel)) } })
}
