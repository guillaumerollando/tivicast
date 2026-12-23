package com.rollandostudio.universaltvcast.data

import android.content.Context
import com.rollandostudio.universaltvcast.Engine
import android.net.Uri
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.util.PrefsCodec
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Sauvegarde des données de l'appli dans un seul fichier (ZIP), pour changer de téléphone sans compte ni serveur
 * (téléphones sans Google compris) : historique et « Reprendre », « À voir », favoris, appareils du réseau et dossiers suivis,
 * vu / avancement, listes de chaînes, personnalisation et photos de l'écran d'attente, réglages.
 *
 * Pas dans le fichier : les caches (ils se refont seuls), l'achat du pack (Google le revérifie), et les mots de
 * passe du réseau, chiffrés par une clé propre à ce téléphone : on les ressaisit sur le nouveau. Ce qui va où :
 * [FILES].
 */
object Backup {
    /** 2 : valeurs au format de [PrefsCodec] (celui de la recopie vers la télé) ; les sauvegardes 1 restent lisibles. */
    private const val FORMAT = 2

    /**
     * Un fichier de préférences du moteur : [backup] dans la sauvegarde, [toTv] recopié vers la télé reliée
     * (link/Snapshot), [skip] : clés jamais copiées (et gardées telles quelles sur l'appareil qui reçoit).
     */
    class PrefFile(val name: String, val backup: Boolean, val toTv: Boolean, val skip: (String) -> Boolean = { false })

    /**
     * Tous les fichiers de préférences copiés. Jamais copiés : « tmdb », « localized » (caches, ils se refont seuls),
     * « link_tv », « link_phone » (liaison propre à l'appareil), « profile_here » (profil choisi sur cet appareil),
     * « support » (achat : Google le revérifie ; la télé reçoit le pack à part), « search » (recherches de l'écran).
     */
    val FILES = listOf(
        PrefFile("library", backup = true, toTv = true),
        // Mots de passe chiffrés par une clé propre à l'appareil : illisibles ailleurs (la télé les reçoit à part).
        PrefFile("lan", backup = true, toTv = true, skip = { it.startsWith("pw:") }),
        PrefFile("look", backup = true, toTv = true),
        PrefFile("iptv", backup = true, toTv = true),
        PrefFile("xtream", backup = true, toTv = true),
        PrefFile("sources", backup = true, toTv = true),
        PrefFile("ambiance", backup = true, toTv = true),
        // Dossiers suivis ; la date du dernier inventaire reste celle de l'appareil (sinon le nouveau n'inventorie pas).
        PrefFile("videotheque", backup = true, toTv = true, skip = { it == "scannedAt" }),
        PrefFile("profiles", backup = true, toTv = true),
        // « À voir » ([Watchlist]) : une liste par profil, fusionnée avec celle de la télé (pas remplacée).
        PrefFile(Watchlist.PREFS, backup = true, toTv = true),
        PrefFile("review", backup = true, toTv = false),
        // Le réglage « Affiches des films » ; pas les réponses de l'annuaire gardées là avant (cache).
        PrefFile("catalog", backup = true, toTv = false, skip = { it.startsWith("found") || it.startsWith("infile") }),
    )
    private val BACKED = FILES.filter { it.backup }.associateBy { it.name }

    /** Un fichier de préférences en JSON (sauvegarde et recopie), avec ce qui est gardé ailleurs que dans le fichier. */
    fun exportPrefs(ctx: Context, f: PrefFile): JSONObject {
        val o = PrefsCodec.encodeAll(ctx.getSharedPreferences(f.name, Context.MODE_PRIVATE).all, f.skip)
        // Les vidéos du réseau déjà lancées (gardées dans un fichier à part) : sous leur ancienne clé.
        if (f.name == "lan") o.put("media", PrefsCodec.encode(LanStore.mediaJson()))
        return o
    }

    /**
     * Remplace le fichier de préférences [f] par [values] (lues par [PrefsCodec.decodeAll]), sauf les clés [PrefFile.skip],
     * gardées telles quelles. [also] : de quoi écrire autre chose dans la même transaction.
     */
    fun replacePrefs(ctx: Context, f: PrefFile, values: Map<String, Any>, also: (android.content.SharedPreferences.Editor) -> Unit = {}) {
        val p = ctx.getSharedPreferences(f.name, Context.MODE_PRIVATE)
        val keep = p.all.filterKeys(f.skip)
        val ed = p.edit().clear()
        keep.forEach { (k, v) -> v?.let { PrefsCodec.put(ed, k, it) } }
        values.forEach { (k, v) -> if (!f.skip(k)) PrefsCodec.put(ed, k, v) }
        also(ed)
        ed.commit()
    }
    /** Dossiers sauvegardés, sous filesDir. */
    private val DIRS = listOf("iptv", "idle", "attente")

    class BadFile : Exception()

    /** Écrit la sauvegarde dans [uri] (choisi par l'utilisateur). */
    fun export(ctx: Context, uri: Uri) {
        // Ce qui attend d'être écrit (avancement de la lecture) part d'abord : la copie est à jour.
        Engine.flush()
        ctx.contentResolver.openOutputStream(uri)?.use { raw ->
            ZipOutputStream(raw.buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("universal-tv-cast.json"))
                zip.write(JSONObject().put("app", ctx.packageName).put("format", FORMAT)
                    .put("date", System.currentTimeMillis()).toString().toByteArray())
                zip.closeEntry()
                for (f in BACKED.values) {
                    zip.putNextEntry(ZipEntry("prefs/${f.name}.json"))
                    zip.write(exportPrefs(ctx, f).toString().toByteArray())
                    zip.closeEntry()
                }
                for (d in DIRS) {
                    File(ctx.filesDir, d).walkTopDown().filter { it.isFile }.forEach { f ->
                        zip.putNextEntry(ZipEntry("files/" + f.relativeTo(ctx.filesDir).path))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
        } ?: throw java.io.IOException("fichier introuvable")
    }

    /**
     * Remplace les données de l'appli par celles de la sauvegarde [uri]. Vérifie d'abord que c'est bien une
     * sauvegarde de Tivicast ([BadFile] sinon), puis écrit tout. L'appli doit redémarrer ensuite.
     */
    fun import(ctx: Context, uri: Uri) {
        // Première passe : lecture et vérification, sans rien toucher.
        val prefs = mutableMapOf<String, JSONObject>()
        val files = mutableMapOf<String, ByteArray>()
        var ok = false
        ctx.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered()).use { zip ->
                var total = 0L
                while (true) {
                    val e = zip.nextEntry ?: break
                    val bytes = zip.readBytes()
                    total += bytes.size
                    if (total > 200L * 1024 * 1024) throw BadFile() // fichier anormalement gros
                    val n = e.name
                    when {
                        n == "universal-tv-cast.json" -> ok = runCatching { JSONObject(String(bytes)).optInt("format") in 1..FORMAT }.getOrDefault(false)
                        n.startsWith("prefs/") && n.endsWith(".json") -> {
                            val name = n.removePrefix("prefs/").removeSuffix(".json")
                            if (name in BACKED) prefs[name] = JSONObject(String(bytes))
                        }
                        n.startsWith("files/") && !n.contains("..") && DIRS.any { n.startsWith("files/$it/") } -> files[n.removePrefix("files/")] = bytes
                    }
                }
            }
        } ?: throw java.io.IOException("fichier introuvable")
        if (!ok) throw BadFile()
        // Ce qui attendait d'être écrit part avant : rien ne viendra ensuite écraser la sauvegarde restaurée.
        Engine.flush()
        // Seconde passe : on remplace.
        // Les mots de passe déjà présents sur ce téléphone restent (ils ne sont jamais dans la sauvegarde).
        for ((name, o) in prefs) replacePrefs(ctx, BACKED.getValue(name), PrefsCodec.decodeAll(o))
        for (d in DIRS) if (files.keys.any { it.startsWith("$d/") }) File(ctx.filesDir, d).deleteRecursively()
        for ((rel, bytes) in files) File(ctx.filesDir, rel).apply { parentFile?.mkdirs() }.writeBytes(bytes)
    }

    /** Relance l'appli (après une restauration : tout est relu depuis les fichiers). */
    fun restart(activity: android.app.Activity) {
        val i = activity.packageManager.getLaunchIntentForPackage(activity.packageName) ?: return
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        activity.startActivity(i)
        Runtime.getRuntime().exit(0)
    }
}
