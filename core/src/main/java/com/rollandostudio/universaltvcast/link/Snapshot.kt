package com.rollandostudio.universaltvcast.link

import android.content.Context
import com.rollandostudio.universaltvcast.Engine
import com.rollandostudio.universaltvcast.data.Backup
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Profiles
import com.rollandostudio.universaltvcast.data.Watchlist
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.pc.Pc
import com.rollandostudio.universaltvcast.util.PrefsCodec
import com.rollandostudio.universaltvcast.util.objects
import com.rollandostudio.universaltvcast.util.toStringMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Les réglages que le téléphone recopie vers la télé reliée : favoris, historique, dossiers du réseau (mots de passe
 * compris), listes de chaînes, sources, ambiances, style, pack soutien. Ce sont les préférences du moteur, telles
 * quelles (même code des deux côtés), sauf les mots de passe du réseau, rechiffrés par la télé.
 *
 * Sur la télé, une recopie reçue est gardée dans un fichier et appliquée au démarrage de l'appli, avant que le moteur
 * ne lise ses réglages ; l'appli redémarre d'elle-même si on n'est pas en train de regarder.
 */
object Snapshot {
    /** Les fichiers recopiés : ceux de la table de [Backup.FILES] marqués « vers la télé ». */
    private val PREFS = Backup.FILES.filter { it.toTv }
    private const val PENDING = "link-pending.json"

    fun export(ctx: Context): JSONObject {
        // Ce qui attend d'être écrit (avancement de la lecture) part d'abord : la copie est à jour.
        Engine.flush()
        val out = JSONObject()
        for (f in PREFS) out.put(f.name, Backup.exportPrefs(ctx, f))
        out.put("pw", JSONObject(LanStore.exportPasswords() as Map<*, *>))
        val owned = ctx.getSharedPreferences("support", Context.MODE_PRIVATE).getBoolean("owned", false)
        out.put("pack", owned)
        // Les listes de chaînes elles-mêmes (fichiers M3U gardés par le téléphone, compressés), 6 Mo au plus.
        val files = JSONObject(); var total = 0L
        File(ctx.filesDir, "iptv").listFiles()?.sortedBy { it.length() }?.forEach { f ->
            if (total + f.length() > 6_000_000L) return@forEach
            total += f.length()
            files.put("iptv/" + f.name, Wire.b64(gzip(f.readBytes())))
        }
        out.put("files", files)
        return out
    }

    private fun gzip(b: ByteArray): ByteArray = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    private fun gunzip(b: ByteArray): ByteArray = java.util.zip.GZIPInputStream(b.inputStream()).use { it.readBytes() }

    /** Télé : garde la recopie pour le prochain démarrage. */
    fun keep(ctx: Context, snap: JSONObject) = File(ctx.filesDir, PENDING).writeText(snap.toString())

    /** Télé, au démarrage, avant le moteur : applique la recopie gardée, s'il y en a une. */
    fun applyPending(ctx: Context): Boolean {
        val f = File(ctx.filesDir, PENDING)
        if (!f.exists()) return false
        val snap = runCatching { JSONObject(f.readText()) }.getOrNull()
        f.delete()
        snap ?: return false
        // Ordinateurs reliés sur la télé même (code tapé à la télécommande) : la recopie du téléphone ne les efface pas.
        val ownPcs = Pc.own(ctx)
        fun isOwnPc(o: JSONObject) = o.optString("kind") == LanDevice.Kind.PC.name && o.optString("host") in ownPcs
        fun withOwnPcs(tv: String?, phone: String?): String {
            val mine = runCatching { JSONArray(tv ?: "[]").objects().filter(::isOwnPc) }.getOrDefault(emptyList())
            val theirs = runCatching { JSONArray(phone ?: "[]").objects().filterNot(::isOwnPc) }.getOrDefault(emptyList())
            return JSONArray(mine + theirs).toString()
        }
        for (pf in PREFS) {
            val name = pf.name
            val o = snap.optJSONObject(name) ?: continue
            // L'historique de la télé n'est pas remplacé : il est fusionné avec celui du téléphone (le plus récent gagne).
            // De même pour ce qui a été vu, et où l'on en est, et pour la liste des profils (un par clé : chaque profil
            // a son historique et ses « vu ») : la télé garde ce qu'elle a vu elle-même.
            // Les retraits de « Reprendre » (« gone ») se fusionnent aussi : un retrait fait d'un côté vaut des deux.
            fun merged(k: String) = (name == "library" && (k == "recents" || k.startsWith("recents:") || k == "gone" || k.startsWith("gone:"))) ||
                (name == "lan" && (k == "watched" || k.startsWith("watched:"))) || (name == "profiles" && k == "list") ||
                (name == Watchlist.PREFS && (k == Watchlist.KEY || k.startsWith(Watchlist.KEY + ":")))
            val tvOwn = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all.filter { (k, v) -> merged(k) && v is String }.mapValues { it.value as String }
            val phone = PrefsCodec.decodeAll(o)
            // Retraits des deux côtés, profil par profil (clé de l'historique → retraits fusionnés).
            fun goneFor(recentsKey: String): Map<String, Long> {
                val g = "gone" + recentsKey.removePrefix("recents")
                return Library.mergeGone(Library.parseGone(tvOwn[g]), Library.parseGone(phone[g] as? String))
            }
            val pcList = when (name) { "lan" -> "devices"; "videotheque" -> "roots"; else -> null }?.takeIf { ownPcs.isNotEmpty() }
            val pcs = pcList?.let { withOwnPcs(ctx.getSharedPreferences(name, Context.MODE_PRIVATE).getString(it, null), phone[it] as? String) }
            // Les mots de passe déjà enregistrés sur la télé restent ; le reste est remplacé par celui du téléphone.
            Backup.replacePrefs(ctx, pf, phone) { e ->
                if (pcList != null) e.putString(pcList, pcs)
                tvOwn.forEach { (k, tv) ->
                    val p = phone[k] as? String
                    e.putString(k, when (name) {
                        "library" -> when {
                            k == "gone" || k.startsWith("gone:") -> Library.mergeGoneJson(tv, p)
                            else -> Library.mergeRecentsJson(tv, p, goneFor(k))
                        }
                        "lan" -> LanStore.mergeWatchedJson(tv, p)
                        Watchlist.PREFS -> Watchlist.mergeJson(tv, p)
                        else -> Profiles.mergeJson(tv, p)
                    })
                }
            }
        }
        snap.optJSONObject("files")?.let { files ->
            files.keys().forEach { k ->
                if (!k.startsWith("iptv/") || k.contains("..")) return@forEach
                File(ctx.filesDir, k).apply { parentFile?.mkdirs() }.writeBytes(gunzip(Wire.unb64(files.getString(k))))
            }
        }
        LanStore.init(ctx)
        LanStore.absorbMedia()
        snap.optJSONObject("pw")?.let { pw -> LanStore.importPasswords(pw.toStringMap().filterKeys { k -> ownPcs.none { k == "${LanDevice.Kind.PC.name}:$it:-1" } }) }
        // Pack soutien pris sur le téléphone : il vaut aussi sur la télé (même personne, téléphone relié par code).
        // Retenu à part (« fromPhone ») : la vérification de la boutique de la télé ne doit pas le retirer.
        ctx.getSharedPreferences("support", Context.MODE_PRIVATE).edit().putBoolean("fromPhone", snap.optBoolean("pack"))
            .apply { if (snap.optBoolean("pack")) putBoolean("owned", true) }.commit()
        return true
    }
}
