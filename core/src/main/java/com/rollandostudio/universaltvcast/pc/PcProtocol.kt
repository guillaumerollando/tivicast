package com.rollandostudio.universaltvcast.pc

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

// Parler au programme Tivicast de l'ordinateur. Le contrat est « openapi.yaml » du dépôt tivicast-desktop.

/** Erreur du PC à code stable (« disque_absent »…), ou [UNREACHABLE] : il est éteint, en veille, ou son pare-feu bloque. */
class PcError(val code: String, message: String? = null) : IOException(message ?: code) {
    companion object {
        const val UNREACHABLE = "pc_injoignable"
        const val NOT_LINKED = "appareil_inconnu"
        const val REMOVED = "appareil_retire"
    }
    /** Ce téléphone n'est plus (ou pas) relié à ce PC : il faut le relier. */
    val needsLink: Boolean get() = code == NOT_LINKED || code == REMOVED
}

/** Où joindre un PC : ses adresses, le port des commandes, et l'empreinte de son certificat (null : pas encore relié). */
data class PcAddress(val hosts: List<String>, val port: Int, val print: String?) {
    fun encode(): String = "p=$port&f=${print.orEmpty()}&a=${hosts.joinToString(",")}"

    companion object {
        fun decode(s: String?): PcAddress? {
            val q = query(s ?: return null)
            return PcAddress(q["a"].orEmpty().split(',').filter { it.isNotEmpty() }, q["p"]?.toIntOrNull() ?: return null,
                q["f"]?.ifEmpty { null })
        }
    }
}

/** Le contenu du QR code affiché par le PC. */
data class PcInvite(val id: String, val name: String, val address: PcAddress, val secret: String) {
    companion object {
        private val ID = Regex("[A-Za-z0-9_-]{1,64}")
        /** L'identifiant d'un PC sert de nom de fichier : rien d'autre que ces signes. */
        fun validId(id: String): Boolean = ID.matches(id)

        /** L'identifiant donné par le PC en réponse à la liaison : celui du PC choisi, sinon on n'enregistre rien. */
        fun pairedId(answer: JSONObject, expected: String): String =
            answer.optString("pc").takeIf { it == expected && validId(it) } ?: throw PcError("erreur_interne", "identifiant inattendu")

        /** « tivicast://pair?v=1&id=…&n=…&a=…&p=…&f=…&s=… » ; null si ce n'en est pas un, ou s'il est incomplet. */
        fun parse(link: String?): PcInvite? {
            if (link == null || !link.startsWith("tivicast://pair?")) return null
            val q = query(link.substringAfter('?'))
            val print = q["f"]?.takeIf { runCatching { PcCrypto.unb64(it).size == 32 }.getOrDefault(false) } ?: return null
            // Seulement des adresses de réseau local : un lien trouvé sur une page ne mène pas ailleurs.
            val hosts = q["a"].orEmpty().split(',').filter { PcAddresses.isLocal(it) }
            val port = q["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val id = q["id"]?.takeIf(::validId) ?: return null
            val secret = q["s"]?.ifEmpty { null } ?: return null
            if (hosts.isEmpty()) return null
            return PcInvite(id, q["n"]?.trim()?.take(60)?.ifEmpty { null } ?: "PC", PcAddress(hosts, port, print), secret)
        }
    }
}

object PcAddresses {
    /** Adresse IPv4 privée (10.x, 172.16-31.x, 192.168.x, 169.254.x), ou l'ordinateur lui-même (essais). */
    fun isLocal(host: String): Boolean {
        val p = host.split('.').map { it.toIntOrNull() ?: return false }
        if (p.size != 4 || p.any { it !in 0..255 }) return false
        return p[0] == 10 || p[0] == 127 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) || (p[0] == 169 && p[1] == 254)
    }
}

private fun query(s: String): Map<String, String> = s.split('&').filter { '=' in it }
    .associate { it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("") }

/** Le code tapé à la main : prouver qu'on le connaît, sans jamais l'envoyer. */
object PcCrypto {
    const val CODE_LENGTH = 8

    fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
    fun random(bytes: Int = 18): String = b64(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

    /** « k7qm-4xpd » → « K7QM4XPD ». */
    fun cleanCode(s: String): String = s.uppercase(java.util.Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }

    /** La clé tirée du code et du certificat du PC : un imposteur entre les deux aurait un autre certificat, donc une autre clé. */
    fun codeKey(code: String, print: ByteArray): ByteArray = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        .generateSecret(PBEKeySpec(cleanCode(code).toCharArray(), "tivicast-pair-v1".toByteArray() + print, 100_000, 256)).encoded

    fun proof(key: ByteArray, side: String, nonce: String): String =
        b64(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal("$side|$nonce".toByteArray()))
}

/**
 * Le certificat du PC est fait par lui-même : on n'accepte que celui dont l'empreinte est connue. [expected] null
 * (premier contact, avant le code) : l'empreinte reçue est notée dans [seen], et c'est la preuve du code qui dira si
 * c'est le bon PC ; aucune clé n'est envoyée avant.
 */
internal class PinnedTrust(private val expected: ByteArray?) : X509TrustManager, HostnameVerifier {
    @Volatile var seen: ByteArray? = null
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val cert = chain?.firstOrNull() ?: throw CertificateException("pas de certificat")
        val print = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        if (expected != null && !MessageDigest.isEqual(print, expected)) throw CertificateException("ce n'est pas le bon PC")
        seen = print
    }

    /** La liaison ouverte est-elle bien avec le certificat attendu (ou, au premier contact, celui qui vient d'être noté) ? */
    override fun verify(hostname: String?, session: SSLSession?): Boolean {
        val wanted = expected ?: seen ?: return false
        val cert = try { session?.peerCertificates?.firstOrNull() } catch (e: SSLPeerUnverifiedException) { null } ?: return false
        return MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(cert.encoded), wanted)
    }
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit = throw CertificateException("jamais utilisé")
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** Une connexion au PC, à une adresse donnée. [auth] : « appareil.clé », une fois relié. */
class PcClient(val host: String, val port: Int, print: String?, private val auth: String? = null) {
    private val trust = PinnedTrust(print?.let { PcCrypto.unb64(it) })
    // Une seule fabrique par connexion : Android réutilise la liaison ouverte d'une demande à l'autre.
    internal val sockets: SSLSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }.socketFactory
    val seenPrint: ByteArray? get() = trust.seen

    internal fun headers(): Map<String, String> =
        mapOf("Tivicast-Api" to "1") + (auth?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap())

    /** Une demande, et sa réponse. Lève [PcError] : la vraie raison donnée par le PC, ou [PcError.UNREACHABLE]. */
    fun call(method: String, path: String, body: JSONObject? = null, readTimeout: Int = 15_000): JSONObject {
        val c = URL("https", host, port, path).openConnection() as HttpsURLConnection
        try {
            c.sslSocketFactory = sockets
            // Le PC est joint par son adresse, que son certificat ne porte pas : c'est l'empreinte qui l'identifie.
            c.hostnameVerifier = trust
            c.requestMethod = method
            c.instanceFollowRedirects = false
            c.connectTimeout = 5000; c.readTimeout = readTimeout
            headers().forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                val b = body.toString().toByteArray()
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(b.size)
                c.outputStream.use { it.write(b) }
            }
            val code = c.responseCode
            if (code == HttpURLConnection.HTTP_NO_CONTENT) return JSONObject()
            val text = (if (code >= 400) c.errorStream else c.inputStream)?.use { String(it.readBytes()) }.orEmpty()
            val o = runCatching { JSONObject(text) }.getOrNull()
            if (code >= 400) {
                val e = o?.optJSONObject("error")
                throw PcError(e?.optString("code")?.ifEmpty { null } ?: "erreur_interne", e?.optString("message"))
            }
            return o ?: throw PcError("erreur_interne", "réponse illisible")
        } catch (e: PcError) {
            throw e
        } catch (e: IOException) {
            c.disconnect()
            throw PcError(PcError.UNREACHABLE, e.message).apply { initCause(e) }
        }
    }
}
