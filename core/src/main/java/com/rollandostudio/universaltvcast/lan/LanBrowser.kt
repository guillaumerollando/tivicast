package com.rollandostudio.universaltvcast.lan

import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.data.Details
import com.rollandostudio.universaltvcast.pc.Pc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Parcourir un appareil du réseau (NAS, ordinateur, serveur multimédia) et lancer ses vidéos, la même chose sur le
 * téléphone et la télé : le contenu d'un dossier, l'appareil retenu une fois ouvert, et la liste de lecture d'un
 * dossier (titres « Série S01E02 », reprise, épisode suivant, tout retenu pour « Reprendre »).
 */
object LanBrowser {
    /** Adresse de lecture d'une vidéo (celle que l'historique et « vu » retiennent). */
    fun playUrl(e: LanEntry, device: LanDevice? = e.device): String =
        when (device?.kind) {
            LanDevice.Kind.SHARE -> Smb.contentUri(device, e.ref).toString()
            LanDevice.Kind.PC -> Pc.contentUri(device, e.ref).toString()
            else -> e.ref
        }

    /**
     * Le contenu d'un dossier ([ref] null : la racine, les partages d'un ordinateur). Les photos sont écartées, sauf à
     * côté de vidéos : ce sont alors leurs affiches. Ouvert à la racine : l'appareil est retenu pour la prochaine fois
     * (sans toucher à son identifiant). Lève [Smb.NeedLogin] s'il faut un identifiant, une autre erreur s'il ne répond pas.
     */
    suspend fun list(device: LanDevice, ref: String?): List<LanEntry> = withContext(Dispatchers.IO) {
        val out = when {
            device.kind == LanDevice.Kind.MEDIA_SERVER -> keepPosters(MediaServers.browse(MediaServers.resolve(device), ref ?: "0"))
            device.kind == LanDevice.Kind.PC -> Pc.list(device, ref.orEmpty())
            ref == null -> Smb.answering { Smb.shares(device) }
            else -> Smb.answering { Smb.list(device, ref) }
        }
        // (Un PC avec le programme est retenu quand on le relie.)
        if (ref == null && device.kind != LanDevice.Kind.PC && LanStore.find(device.kind, device.host, device.port) == null)
            LanStore.save(LanStore.Saved(device.kind, device.name, device.host, device.port, location = device.location, share = device.share))
        out
    }

    /** Le contenu d'un sous-dossier tel quel (les saisons d'une série, montrées dépliables) ; vide s'il ne répond pas. */
    suspend fun children(folder: LanEntry): List<LanEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val d = folder.device!!
            when (d.kind) {
                LanDevice.Kind.MEDIA_SERVER -> MediaServers.browse(d, folder.ref)
                LanDevice.Kind.PC -> Pc.list(d, folder.ref)
                LanDevice.Kind.SHARE -> Smb.list(d, folder.ref)
            }
        }.getOrDefault(emptyList())
    }

    /** Photos écartées, sauf à côté de vidéos : ce sont alors leurs affiches (« Film.jpg », « Film-poster.jpg », « poster.jpg »). */
    fun keepPosters(all: List<LanEntry>): List<LanEntry> {
        fun base(n: String) = n.substringBeforeLast('.').lowercase()
        val videos = all.filter { it.kind == LanEntry.Kind.VIDEO }.map { base(it.name) }.toSet()
        return all.filter { e ->
            e.folder || e.kind != LanEntry.Kind.PHOTO || base(e.name).let { b ->
                videos.isNotEmpty() && (b in videos || videos.any { b.startsWith("$it-") } || b in setOf("poster", "folder", "cover"))
            }
        }
    }

    /** Le titre affiché : « Série – Titre de l'épisode », « Série S01E02 », ou le titre du film. */
    fun titleOf(i: Catalog.Info): String = when {
        i.isEpisode && i.episodeTitle != null -> "${i.title} – ${i.episodeTitle}"
        i.isEpisode -> "${i.title} S%02dE%02d".format(i.season, i.episode)
        else -> i.title
    }

    /**
     * Les vidéos du dossier dans l'ordre, chacune reprise selon [com.rollandostudio.universaltvcast.data.Resume], avec
     * l'adresse de la suivante d'un épisode à l'autre (pas entre deux films). [infos] : ce que l'annuaire en sait (par
     * nom de fichier), sinon ce que dit le nom. [url] : l'adresse de lecture (voir [playUrl]) ; [resume] : où reprendre.
     */
    fun medias(entries: List<LanEntry>, infos: Map<String, Catalog.Info> = emptyMap(), url: (LanEntry) -> String = { playUrl(it) },
               resume: (String) -> Double = LanStore::resumeAt): List<Media> {
        val order = entries.filter { it.kind == LanEntry.Kind.VIDEO }
        return order.mapIndexed { n, v -> mediaOf(v, order.getOrNull(n + 1), infos[v.name] ?: Catalog.parse(v.name), url, resume) }
    }

    private fun mediaOf(v: LanEntry, next: LanEntry?, i: Catalog.Info, url: (LanEntry) -> String = { playUrl(it) },
                        resume: (String) -> Double = LanStore::resumeAt): Media {
        val u = url(v)
        return Media(url = u, title = titleOf(i), mime = v.mime, fileName = v.name,
            posterUrl = i.poster ?: v.thumb, backdropUrl = i.still ?: i.backdrop, logoUrl = i.logo,
            // « Épisode suivant » : seulement d'un épisode à l'autre, pas entre deux films.
            season = i.season, episode = i.episode, nextUrl = next?.takeIf { i.isEpisode }?.let(url),
            startSec = resume(u))
    }

    /**
     * Lancer la vidéo [from] du dossier : toutes ses vidéos, dans l'ordre, sont retenues ([LanStore.remember]) pour que
     * « Épisode suivant » et « Reprendre » les rouvrent sans repasser par le dossier ; la liste commence à [from].
     */
    fun playlist(entries: List<LanEntry>, device: LanDevice, infos: Map<String, Catalog.Info>, from: LanEntry): Details.Playlist {
        val list = medias(entries, infos)
        list.forEach { LanStore.remember(it, device) }
        val at = list.indexOfFirst { it.url == playUrl(from) }
        return if (at >= 0) Details.Playlist(list, at)
        else Details.Playlist(listOf(mediaOf(from, null, infos[from.name] ?: Catalog.parse(from.name))), 0)
    }
}
