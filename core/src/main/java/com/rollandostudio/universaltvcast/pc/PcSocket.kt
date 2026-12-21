package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.util.Io
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.net.ssl.SSLSocket

/**
 * Les événements du PC en direct (WebSocket) : il prévient, on ne lui demande rien en boucle. Juste ce qu'il faut du
 * protocole (RFC 6455) pour recevoir de petits messages texte ; pas de bibliothèque pour ça.
 */
internal class PcSocket(client: PcClient, path: String) : Closeable {
    /** Le PC a fermé la liaison ; [code] 4001 : ce téléphone a été retiré. */
    class Closed(val code: Int) : IOException("fermé ($code)")

    private val raw = Socket()
    private val sock: SSLSocket
    private val inp: DataInputStream
    private val random = SecureRandom()

    init {
        try {
            raw.connect(InetSocketAddress(client.host, client.port), 5000)
            raw.soTimeout = 15_000
            sock = client.sockets.createSocket(raw, client.host, client.port, true) as SSLSocket
            sock.startHandshake()
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also { random.nextBytes(it) })
            val req = StringBuilder("GET $path HTTP/1.1\r\nHost: ${client.host}:${client.port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n")
            client.headers().forEach { (k, v) -> req.append("$k: $v\r\n") }
            sock.outputStream.apply { write(req.append("\r\n").toString().toByteArray()); flush() }
            inp = DataInputStream(BufferedInputStream(sock.inputStream))
            val status = line().split(' ').getOrNull(1)
            val head = HashMap<String, String>()
            while (true) { val l = line(); if (l.isEmpty()) break; head[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
            if (status != "101") {
                val n = head["content-length"]?.toIntOrNull()?.coerceIn(0, 65_536) ?: 0
                val code = runCatching { org.json.JSONObject(String(Io.readUpTo(inp, n))).getJSONObject("error").getString("code") }.getOrNull()
                throw PcError(code ?: "erreur_interne", "réponse $status")
            }
            if (head["sec-websocket-accept"] != accept(key)) throw IOException("réponse inattendue")
            // Le PC fait signe toutes les 40 s : au-delà de 100 s de silence, la liaison est morte.
            raw.soTimeout = 100_000
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }

    private fun line(): String {
        val b = StringBuilder()
        while (b.length < 8192) {
            val c = inp.read()
            if (c < 0) throw IOException("coupé")
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            b.append(c.toChar())
        }
        throw IOException("ligne trop longue")
    }

    /** Le prochain message texte (attend qu'il arrive). Lève [Closed] ou IOException quand la liaison tombe. */
    fun next(): String {
        val text = java.io.ByteArrayOutputStream()
        while (true) {
            val h = inp.readUnsignedByte(); val l = inp.readUnsignedByte()
            val size = when (val n = l and 0x7F) { 126 -> inp.readUnsignedShort().toLong(); 127 -> inp.readLong(); else -> n.toLong() }
            if (size !in 0..1_000_000 || l and 0x80 != 0) throw IOException("message refusé")
            val data = ByteArray(size.toInt()).also { inp.readFully(it) }
            when (h and 0x0F) {
                0, 1 -> { text.write(data); if (h and 0x80 != 0) return text.toString("UTF-8") }
                8 -> throw Closed(if (data.size >= 2) (data[0].toInt() and 0xFF shl 8) or (data[1].toInt() and 0xFF) else 1005)
                9 -> send(10, data)
            }
        }
    }

    private fun send(op: Int, data: ByteArray) {
        if (data.size > 125) return
        val mask = ByteArray(4).also { random.nextBytes(it) }
        val out = ByteArray(6 + data.size)
        out[0] = (0x80 or op).toByte(); out[1] = (0x80 or data.size).toByte()
        mask.copyInto(out, 2)
        data.forEachIndexed { i, b -> out[6 + i] = (b.toInt() xor mask[i % 4].toInt()).toByte() }
        synchronized(this) { sock.outputStream.apply { write(out); flush() } }
    }

    /** Coupe net : réveille [next] sur l'autre fil. */
    override fun close() { runCatching { raw.close() } }

    companion object {
        internal fun accept(key: String): String = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
    }
}
