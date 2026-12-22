package com.rollandostudio.universaltvcast.net

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class ImagesRefusedTest {
    /**
     * Retour du 22/12 : l'image d'une vidéo de site s'affichait sur le PC, pas sur le téléphone. Un site qui refuse le
     * navigateur annoncé par le téléphone (403) la donne au nom sous lequel le PC la demande.
     */
    @Test fun imageRefuseeAuNavigateurRedemandeeCommeLePC() {
        val png = byteArrayOf(1, 2, 3)
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                s.use {
                    val lines = it.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { l -> l.isNotEmpty() }.toList() }
                    val path = lines.first().split(' ')[1]
                    val ua = lines.firstOrNull { l -> l.startsWith("User-Agent:", true) }?.substringAfter(':')?.trim().orEmpty(); seen += ua
                    val out = it.getOutputStream()
                    when {
                        path == "/absente.jpg" -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        ua.contains("Mozilla") -> out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        else -> { out.write("HTTP/1.1 200 OK\r\nContent-Length: ${png.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(png) }
                    }
                    out.flush()
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            assertArrayEquals(png, Images.direct("$base/affiche.jpg").bytes)
            assertEquals(listOf(Http.DEFAULT_UA, Images.PC_UA), seen.toList())
            // Vraiment absente (404) : pas de second essai.
            seen.clear()
            try { Images.direct("$base/absente.jpg"); fail() } catch (e: HttpError) { assertEquals(404, e.code) }
            assertEquals(1, seen.size)
        } finally { server.close() }
    }
}
