package com.rollandostudio.universaltvcast.lan

import android.net.Uri
import android.util.Log
import com.rollandostudio.universaltvcast.net.Mime
import com.rollandostudio.universaltvcast.net.Net
import com.rollandostudio.universaltvcast.net.Parallel
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbAuthException
import jcifs.smb.SmbFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException

/**
 * Dossiers partagés du réseau (SMB) : un ordinateur Windows ou Mac, un NAS, une box avec un disque.
 * La télé ne sait pas les lire : le téléphone ouvre le fichier et le relaie (voir [SmbProvider]).
 */
object Smb {
    /** Le partage demande un identifiant (ou celui donné est refusé). */
    class NeedLogin : Exception()

    /** Pourquoi une connexion a échoué, pour le dire tel quel au lieu d'accuser le mot de passe. */
    enum class Failure { REFUSED, DENIED, UNREACHABLE, OTHER }

    /**
     * La cause d'un échec. Compte accepté mais sans droit sur ce dossier : [Failure.DENIED]. Compte bloqué ou désactivé :
     * [Failure.OTHER]. Aucun des deux n'est un mauvais mot de passe.
     */
    fun failure(e: Throwable): Failure {
        if (unreachable(e)) return Failure.UNREACHABLE
        val auth = causes(e).filterIsInstance<SmbAuthException>().firstOrNull()
        return when {
            auth != null -> when (auth.ntStatus) {
                in BAD_LOGIN -> Failure.REFUSED
                ACCESS_DENIED -> Failure.DENIED
                else -> Failure.OTHER
            }
            e is NeedLogin && e.cause == null -> Failure.REFUSED
            else -> Failure.OTHER
        }
    }

    /** Le détail donné par l'ordinateur, avec son code (« Access is denied. 0xC0000022 »), à recopier dans un signalement. */
    fun detail(e: Throwable): String {
        val smb = causes(e).filterIsInstance<jcifs.smb.SmbException>().firstOrNull()
        val text = (smb ?: e).let { it.message ?: it.javaClass.simpleName }.lineSequence().first().take(120)
        // 0xC0000001 : « échec » sans précision, mis par la bibliothèque pour ses propres erreurs.
        return if (smb != null && smb.ntStatus < 0 && smb.ntStatus != 0xC0000001.toInt()) "$text 0x%08X".format(smb.ntStatus) else text
    }

    private fun causes(e: Throwable) = generateSequence(e) { it.cause }.take(10)

    /** Nom inconnu, mauvais mot de passe, échec de connexion. */
    private val BAD_LOGIN = setOf(0xC0000064.toInt(), 0xC000006A.toInt(), 0xC000006D.toInt())

    private const val ACCESS_DENIED = 0xC0000022.toInt()

    /** Nom de domaine sous lequel Windows range les comptes Microsoft (l'identifiant est l'adresse e-mail entière). */
    internal const val MICROSOFT = "MicrosoftAccount"

    /**
     * Un compte envoyé tel quel. Le constructeur habituel de jcifs-ng coupe « nom@outlook.com » en « nom » du domaine
     * « outlook.com », même quand un domaine est donné : un compte Microsoft était donc toujours refusé.
     */
    internal class Account(domain: String, user: String, password: String) :
        NtlmPasswordAuthenticator(null as String?, domain, user, password, AuthenticationType.USER)

    /** Domaine donné : le compte tel quel. Sinon jcifs-ng choisit (« nom@entreprise.fr » : « nom » du domaine « entreprise.fr »). */
    internal fun credentials(user: String, password: String, domain: String?): NtlmPasswordAuthenticator =
        if (domain.isNullOrEmpty()) NtlmPasswordAuthenticator("", user, password) else Account(domain, user, password)

    /** Groupe de travail habituel : l'ordinateur cherche alors l'adresse e-mail entière parmi ses propres comptes. */
    private const val WORKGROUP = "WORKGROUP"

    /** Domaines à essayer pour ce compte : une adresse e-mail est un compte d'entreprise (ou de NAS), ou un compte Microsoft. */
    internal fun domainsFor(user: String?, domain: String?): List<String?> =
        if (domain.isNullOrEmpty() && user != null && '@' in user) listOf(null, MICROSOFT, WORKGROUP) else listOf(domain)

    /** Un compte donné sans « Retenir » : gardé en mémoire jusqu'à la fermeture de l'appli, jamais écrit. */
    private class Login(val user: String, val password: String?, val domain: String?)
    private val sessionLogins = ConcurrentHashMap<String, Login>()

    /**
     * Ce qu'il faut dire à l'écran quand l'appareil refuse. Sans compte : en demander un. Avec un compte accepté mais sans
     * droit, bloqué… : redemander le mot de passe tournerait en rond, on laisse la vraie cause.
     */
    private fun refused(e: jcifs.smb.SmbException, d: LanDevice): Exception =
        if (!hasLogin(d) || failure(e) == Failure.REFUSED) NeedLogin().apply { initCause(e) } else e

    private fun hasLogin(d: LanDevice) =
        sessionLogins.containsKey("${d.host}:${d.port}") || LanStore.find(LanDevice.Kind.SHARE, d.host, d.port)?.user != null

    private const val TAG = "TvCastLan"

    private val config by lazy {
        PropertyConfiguration(Properties().apply {
            // SMB 1 pour les vieux NAS et box, jusqu’à SMB 3.0.2 (Windows 10 et 11 l’acceptent ; la 3.1.1 de jcifs-ng
            // échoue à vérifier la signature avec certains serveurs).
            setProperty("jcifs.smb.client.minVersion", "SMB1")
            setProperty("jcifs.smb.client.maxVersion", "SMB302")
            // On parle à une adresse IP : pas de recherche de nom (WINS, diffusion) qui ferait attendre.
            setProperty("jcifs.resolveOrder", "DNS")
            setProperty("jcifs.smb.client.connTimeout", "6000")
            setProperty("jcifs.smb.client.responseTimeout", "20000")
            setProperty("jcifs.smb.client.soTimeout", "60000")
            setProperty("jcifs.smb.client.dfs.disabled", "true")
            // Sans mot de passe (invité), il n'y a pas de clé pour signer : par défaut jcifs-ng refuse alors de demander
            // la liste des partages (« IPC signing is enforced »). On signe toujours quand l'ordinateur l'exige.
            setProperty("jcifs.smb.client.ipcSigningEnforced", "false")
        })
    }

    /** Contextes ouverts (un par appareil et identifiant) : la connexion est réutilisée d'un dossier à l'autre. */
    private val contexts = ConcurrentHashMap<String, CIFSContext>()

    private fun context(host: String, port: Int, user: String?, password: String?, domain: String?): CIFSContext {
        val key = "$host:$port|${user.orEmpty()}|${domain.orEmpty()}|${password?.hashCode() ?: 0}"
        return contexts.getOrPut(key) {
            val base = BaseContext(config)
            when {
                user.isNullOrEmpty() -> base.withGuestCrendentials()
                else -> base.withCredentials(credentials(user, password.orEmpty(), domain))
            }
        }
    }

    /**
     * Une réponse en [ANSWER_MS] au plus. Chaque demande a déjà son délai, mais ils s'additionnent (plusieurs demandes,
     * nouvel essai) : un ordinateur qui se tait faisait tourner l'écran 40 s et plus. L'attente d'un disque de NAS qui
     * se réveille (10 à 15 s) reste permise.
     */
    suspend fun <T> answering(work: () -> T): T {
        val job = CoroutineScope(SupervisorJob() + Dispatchers.IO).async { work() }
        try {
            return withTimeout(ANSWER_MS) { job.await() }
        } catch (e: TimeoutCancellationException) {
            throw TimeoutException("pas de réponse en ${ANSWER_MS / 1000} s")
        } finally {
            job.cancel()
        }
    }

    private const val ANSWER_MS = 25_000L

    /** Ferme les connexions ouvertes (appli quittée, appareil oublié) : rien ne reste en mémoire. */
    fun closeAll() {
        contexts.values.forEach { runCatching { it.close() } }
        contexts.clear()
        sessionLogins.clear()
    }

    private fun root(host: String, port: Int) = if (port > 0 && port != 445) "smb://$host:$port/" else "smb://$host/"

    /** Contexte à utiliser pour un appareil : l'identifiant donné pour cette fois, sinon l'enregistré, sinon invité. */
    private fun contextFor(host: String, port: Int): CIFSContext {
        sessionLogins["$host:$port"]?.let { return context(host, port, it.user, it.password, it.domain) }
        val s = LanStore.find(LanDevice.Kind.SHARE, host, port)
        return context(host, port, s?.user, s?.let { LanStore.password(it) }, s?.domain)
    }

    /** Fichier ou dossier [path] (« Films/Dune.mkv ») du partage [share]. */
    private fun file(ctx: CIFSContext, host: String, port: Int, share: String, path: List<String>, dir: Boolean): SmbFile {
        var f = SmbFile(SmbFile(root(host, port), ctx), "$share/")
        path.forEachIndexed { i, seg -> f = SmbFile(f, if (dir || i < path.size - 1) "$seg/" else seg) }
        return f
    }

    /**
     * Vérifie l'accès et enregistre l'appareil. [user] vide : accès invité.
     * @throws NeedLogin si l'appareil demande un identifiant (ou refuse celui-ci).
     */
    fun login(d: LanDevice, user: String?, password: String?, domain: String? = null, remember: Boolean = true): List<LanEntry> {
        val tries = domainsFor(user, domain)
        for ((i, dom) in tries.withIndex()) {
            val shares = try {
                listShares(context(d.host, d.port, user, password, dom), d)
            } catch (e: jcifs.smb.SmbException) {
                if (failure(e) == Failure.REFUSED && i < tries.lastIndex) continue
                throw if (unreachable(e)) e else NeedLogin().apply { initCause(e) }
            }
            keep(d, user?.ifEmpty { null }, password, dom, remember)
            return shares
        }
        throw NeedLogin()
    }

    /** Retient le compte qui vient de marcher : sur l'appareil, ou le temps de cette session. */
    private fun keep(d: LanDevice, user: String?, password: String?, domain: String?, remember: Boolean) {
        val key = "${d.host}:${d.port}"
        if (remember || user == null) {
            sessionLogins.remove(key)
            if (remember) LanStore.save(LanStore.Saved(LanDevice.Kind.SHARE, d.name, d.host, d.port, user, domain, share = d.share),
                password?.takeIf { user != null })
        } else sessionLogins[key] = Login(user, password, domain)
    }

    /** Partages de l'appareil, avec l'identifiant enregistré. */
    fun shares(d: LanDevice): List<LanEntry> = try {
        listShares(contextFor(d.host, d.port), d)
    } catch (e: SmbAuthException) {
        throw refused(e, d)
    } catch (e: jcifs.smb.SmbException) {
        // Accès invité refusé sans réponse claire (certains serveurs coupent la connexion) : on demande l'identifiant.
        if (!hasLogin(d) && !unreachable(e))
            throw NeedLogin().apply { initCause(e) }
        throw e
    }

    /** L'appareil ne répond pas du tout (éteint, mauvaise adresse), par opposition à un accès refusé. */
    private fun unreachable(e: Throwable): Boolean = causes(e).any {
        // Muet en cours de route (il accepte la connexion puis ne répond plus) : pas une histoire de mot de passe.
        it is jcifs.util.transport.RequestTimeoutException || it is jcifs.util.transport.ConnectionTimeoutException ||
            it is TimeoutException || it is java.net.ConnectException || it is java.net.SocketTimeoutException || it is java.net.UnknownHostException ||
            it is java.net.NoRouteToHostException
    }

    private fun listShares(ctx: CIFSContext, d: LanDevice): List<LanEntry> {
        // Partage donné à la main : on vérifie seulement qu'il s'ouvre.
        d.share?.let { s ->
            file(ctx, d.host, d.port, s, emptyList(), dir = true).listFiles()
            return listOf(LanEntry(name = s, folder = true, ref = s, device = d))
        }
        // Le type vient de la liste reçue (locator) : « SmbFile.type » ouvrirait chaque partage pour le vérifier. Tout
        // Windows a C$ et ADMIN$, interdits aux comptes ordinaires : ce refus faisait échouer la connexion entière.
        return SmbFile(root(d.host, d.port), ctx).listFiles()
            .filter { it.locator.type == SmbFile.TYPE_SHARE }
            .map { it.name.trimEnd('/') }
            // C$, ADMIN$, IPC$ : partages cachés du système, sans intérêt ici.
            .filter { !it.endsWith("$") && !it.equals("print", true) }
            .map { LanEntry(name = it, folder = true, ref = it, device = d) }
            .sortedWith(Lan.ORDER)
    }

    /**
     * Contenu d'un dossier ([ref] : « partage/dossier/sous-dossier »). Seuls les dossiers et les médias sont gardés,
     * et les fiches « .nfo » (Kodi, Jellyfin…) quand [sidecars] : la vidéothèque s'en sert, le navigateur ne les montre pas.
     */
    fun list(d: LanDevice, ref: String, sidecars: Boolean = false): List<LanEntry> = try {
        val parts = ref.split('/').filter { it.isNotEmpty() }
        val dir = file(contextFor(d.host, d.port), d.host, d.port, parts.first(), parts.drop(1), dir = true)
        dir.listFiles().mapNotNull { f ->
            val name = f.name.trimEnd('/')
            if (name.startsWith(".") || runCatching { f.isHidden }.getOrDefault(false)) return@mapNotNull null
            val date = runCatching { f.lastModified() }.getOrNull()?.takeIf { it > 0 }
            if (f.isDirectory) LanEntry(name = name, folder = true, ref = "$ref/$name", device = d, date = date)
            else {
                val kind = Lan.kindOf(null, name).takeIf { it != LanEntry.Kind.OTHER || (sidecars && name.endsWith(".nfo", true)) }
                    ?: return@mapNotNull null
                LanEntry(name = name, folder = false, ref = "$ref/$name", kind = kind, mime = Mime.forFile(name),
                    size = runCatching { f.length() }.getOrNull(), device = d, date = date)
            }
        }.sortedWith(Lan.ORDER)
    } catch (e: SmbAuthException) {
        throw refused(e, d)
    }

    // ------------------------------------------------------------------ lecture d'un fichier

    /** Adresse « content:// » d'un fichier partagé : le reste de l'appli le lit comme un fichier du téléphone. */
    fun contentUri(d: LanDevice, ref: String): Uri = Uri.Builder().scheme("content").authority(authority)
        .appendPath(d.address).apply { ref.split('/').filter { it.isNotEmpty() }.forEach { appendPath(it) } }.build()

    /** Nom de [SmbProvider] : propre à chaque appli (téléphone, télé), donné au démarrage par [init]. */
    internal var authority = ""
        private set

    fun init(ctx: android.content.Context) { authority = ctx.packageName + ".smb" }

    /** Le fichier d'une adresse de [contentUri], à lire d'un bout à l'autre par gros blocs (téléchargement). */
    fun openForCopy(uri: Uri): jcifs.smb.SmbRandomAccessFile = jcifs.smb.SmbRandomAccessFile(open(uri), "r")

    /** Ce dossier est-il là ? (Un mot de passe refusé répond aussi : l'appareil est bien celui-là, mais on ne peut pas lire.) */
    fun exists(d: LanDevice, ref: String): Boolean {
        val parts = ref.split('/').filter { it.isNotEmpty() }
        return file(contextFor(d.host, d.port), d.host, d.port, parts.first(), parts.drop(1), dir = true).exists()
    }

    /** Ouvre le fichier désigné par une adresse de [contentUri] (pour [SmbProvider]). */
    internal fun open(uri: Uri): SmbFile {
        val seg = uri.pathSegments
        require(seg.size >= 3) { "adresse incomplète" }
        val (host, port) = Lan.parseAddress(seg[0]) ?: error("adresse")
        return file(contextFor(host, port), host, port, seg[1], seg.drop(2), dir = false)
    }

    // ------------------------------------------------------------------ recherche sur le réseau

    /**
     * Cherche les appareils qui partagent des dossiers (port 445 ouvert) sur le réseau du téléphone, et leur nom
     * (NetBIOS pour Windows et les NAS, sinon le nom donné par la box).
     */
    fun discover(onFound: (LanDevice) -> Unit) {
        val me = Net.localIp() ?: return
        val prefix = me.substringBeforeLast('.')
        // 48 adresses vérifiées à la fois, sur les fils partagés.
        val pool = Parallel.Batch(48)
        for (i in 1..254) {
            val ip = "$prefix.$i"
            if (ip == me) continue
            pool.add {
                if (!Net.portOpen(ip, 445, 400)) return@add
                val name = netbiosName(ip) ?: reverseName(ip) ?: ip
                onFound(LanDevice(LanDevice.Kind.SHARE, name, ip))
            }
        }
        pool.await(15_000)
    }

    private fun reverseName(ip: String): String? = runCatching {
        InetAddress.getByName(ip).canonicalHostName.takeIf { it != ip }?.substringBefore('.')
    }.getOrNull()

    /** Demande son nom à l'appareil (« état du nœud » NetBIOS, port 137). */
    fun netbiosName(ip: String): String? = runCatching {
        DatagramSocket().use { s ->
            s.soTimeout = 700
            val q = ByteArray(50)
            q[0] = 0x13; q[1] = 0x37 // identifiant de la requête
            q[5] = 1 // une question
            q[12] = 0x20
            // Nom « * » complété de zéros, codé en demi-octets (« CK » puis « AA »…).
            val raw = ByteArray(16).also { it[0] = '*'.code.toByte() }
            for (i in 0 until 16) {
                q[13 + 2 * i] = ('A'.code + (raw[i].toInt() shr 4 and 0xF)).toByte()
                q[14 + 2 * i] = ('A'.code + (raw[i].toInt() and 0xF)).toByte()
            }
            q[45] = 0; q[46] = 0; q[47] = 0x21; q[48] = 0; q[49] = 1
            s.send(DatagramPacket(q, q.size, InetAddress.getByName(ip), 137))
            val buf = ByteArray(1024)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            parseNodeStatus(buf.copyOf(p.length))
        }
    }.onFailure { Log.d(TAG, "pas de nom NetBIOS pour $ip") }.getOrNull()

    internal fun parseNodeStatus(b: ByteArray): String? {
        if (b.size < 57) return null
        val count = b[56].toInt() and 0xFF
        for (i in 0 until count) {
            val o = 57 + i * 18
            if (o + 18 > b.size) break
            val suffix = b[o + 15].toInt() and 0xFF
            val group = (b[o + 16].toInt() and 0x80) != 0
            if (!group && (suffix == 0x00 || suffix == 0x20)) {
                return String(b, o, 15, Charsets.ISO_8859_1).trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }
}
