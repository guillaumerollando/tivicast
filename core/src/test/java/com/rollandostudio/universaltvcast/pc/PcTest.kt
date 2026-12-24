package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.lan.LanDevice
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread

class PcTest {
    private val print = ByteArray(32) { it.toByte() }
    private val f = PcCrypto.b64(print)

    @Test fun preuveDuCodeCommeLeProgramme() {
        // Mêmes valeurs que tivicast-desktop/internal/pairing/testdata/reference.py.
        val key = PcCrypto.codeKey("k7qm-4xpd", print)
        assertEquals("PVvlky3MaPPcN8dB4ddq_98zI2HreN7NWELF3bm-XbI", PcCrypto.proof(key, "phone", "0123456789abcdef"))
        assertEquals("hxUEIgZc7jraKH-g-Ql-Mb5uVS_RI_m-bjyecKRjK3I", PcCrypto.proof(key, "pc", "0123456789abcdef"))
        assertTrue(PcCrypto.random().length >= 16)
    }

    @Test fun lectureDuQrCode() {
        val i = PcInvite.parse("tivicast://pair?v=1&id=abc_D-9&n=PC%20du%20salon&a=192.168.1.20,8.8.8.8,10.0.0.4&p=47632&f=$f&s=S3cret")!!
        assertEquals("abc_D-9", i.id); assertEquals("PC du salon", i.name); assertEquals("S3cret", i.secret)
        // Une adresse d'Internet est écartée : un lien piégé ne mène pas hors de la maison.
        assertEquals(PcAddress(listOf("192.168.1.20", "10.0.0.4"), 47632, f), i.address)
        assertEquals(i.address, PcAddress.decode(i.address.encode()))
        for (bad in listOf(null, "", "https://x/pair?id=a", "tivicast://pair?id=a&a=192.168.1.2&p=1&f=court&s=x", "tivicast://pair?id=a&a=8.8.8.8&p=1&f=$f&s=x",
            "tivicast://pair?id=a&a=192.168.1.2&p=99999&f=$f&s=x", "tivicast://pair?id=../a&a=192.168.1.2&p=1&f=$f&s=x", "tivicast://pair?id=a&a=192.168.1.2&p=1&f=$f"))
            assertNull(bad, PcInvite.parse(bad))
    }

    @Test fun identifiantRenduParLePc() {
        assertEquals("abc_D-9", PcInvite.pairedId(JSONObject("""{"pc":"abc_D-9"}"""), "abc_D-9"))
        // Un autre PC, un chemin de fichier ou rien : on n'enregistre pas.
        for (bad in listOf("""{"pc":"autre"}""", """{"pc":"../videotheque"}""", "{}"))
            assertThrows(bad, PcError::class.java) { PcInvite.pairedId(JSONObject(bad), "abc_D-9") }
        assertThrows(PcError::class.java) { PcInvite.pairedId(JSONObject("""{"pc":"../x"}"""), "../x") }
    }

    @Test fun adressesLocales() {
        for (a in listOf("10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.0.1", "169.254.1.1", "127.0.0.1")) assertTrue(a, PcAddresses.isLocal(a))
        for (a in listOf("172.32.0.1", "11.0.0.1", "192.169.0.1", "exemple.fr", "1.2.3", "10.0.0.256", "")) assertFalse(a, PcAddresses.isLocal(a))
    }

    @Test fun accordDuDirect() = assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", PcSocket.accept("dGhlIHNhbXBsZSBub25jZQ=="))

    /** Un vrai serveur TLS au certificat fait par lui-même : seul celui dont l'empreinte est connue est accepté. */
    @Test fun certificatDuPc() {
        fun certified(): java.security.KeyStore {
            val file = java.io.File.createTempFile("tivicast-pc", ".p12").also { it.delete() }
            try {
                val p = ProcessBuilder(System.getProperty("java.home") + "/bin/keytool", "-genkeypair", "-alias", "pc", "-keyalg", "EC", "-dname", "CN=PC",
                    "-storetype", "PKCS12", "-storepass", "secret", "-keystore", file.path).redirectErrorStream(true).start()
                val said = p.inputStream.bufferedReader().readText()
                assertEquals(said, 0, p.waitFor())
                return java.security.KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, "secret".toCharArray()) } }
            } finally { file.delete() }
        }
        fun printOf(k: java.security.KeyStore) = java.security.MessageDigest.getInstance("SHA-256").digest(k.getCertificate("pc").encoded)
        val right = certified(); val other = certified()
        val keys = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm()).apply { init(right, "secret".toCharArray()) }
        val tls = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        tls.serverSocketFactory.createServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { srv ->
            thread(isDaemon = true) {
                while (true) {
                    val s = try { srv.accept() } catch (_: IOException) { return@thread }
                    runCatching { s.use {
                        val r = s.getInputStream().bufferedReader()
                        while (!r.readLine().isNullOrEmpty()) Unit
                        s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: 11\r\nConnection: close\r\n\r\n{\"ok\":true}".toByteArray()); flush() }
                    } }
                }
            }
            val port = srv.localPort
            // Relié : le bon PC répond, un autre est refusé.
            assertTrue(PcClient("127.0.0.1", port, PcCrypto.b64(printOf(right))).call("GET", "/").getBoolean("ok"))
            assertEquals(PcError.UNREACHABLE, assertThrows(PcError::class.java) { PcClient("127.0.0.1", port, PcCrypto.b64(printOf(other))).call("GET", "/") }.code)
            // Premier contact : l'empreinte est notée, pour la preuve du code.
            val first = PcClient("127.0.0.1", port, null)
            assertTrue(first.call("GET", "/").getBoolean("ok"))
            assertArrayEquals(printOf(right), first.seenPrint)
            // La vérification du nom contrôle elle-même le certificat de la liaison, et refuse quand il n'y en a pas.
            val s = first.sockets.createSocket("127.0.0.1", port) as javax.net.ssl.SSLSocket
            s.use {
                it.startHandshake()
                assertTrue(PinnedTrust(printOf(right)).verify("127.0.0.1", it.session))
                assertFalse(PinnedTrust(printOf(other)).verify("127.0.0.1", it.session))
                assertFalse(PinnedTrust(null).verify("127.0.0.1", it.session))
            }
            assertFalse(PinnedTrust(printOf(right)).verify("127.0.0.1", null))
        }
    }

    private val pc = LanDevice(LanDevice.Kind.PC, "PC", "id")
    private fun item(id: String, path: String, folder: String = "F", kind: String = "video", at: Int = 1) =
        """{"id":"$id","folder":"$folder","path":"$path","kind":"$kind","mime":"video/x-matroska","size":10,"modified":$at,"subtitles":[{"path":"a.srt","lang":"fr"}],"seq":1}"""
    private fun answer(full: Boolean, seq: Int, items: List<String>, removed: String = "", folders: String = """{"id":"F","name":"Films","available":true}""") =
        JSONObject("""{"epoch":"e","seq":$seq,"full":$full,"folders":[$folders],"items":[${items.joinToString(",")}],"removed":[$removed]}""")

    @Test fun catalogueRangeEtMisAJour() {
        var c = PcCatalog().merge(answer(true, 5, listOf(item("1", "Alien.mkv"), item("2", "Series/Dark/S01E01.mkv", at = 7), item("3", "photo.jpg", kind = "photo"))))
        assertEquals(listOf("Films"), c.list(pc, "").map { it.name })
        assertEquals(listOf("Series", "Alien.mkv"), c.list(pc, "F").map { it.name })
        assertEquals("F/Series", c.list(pc, "F").first().ref)
        assertEquals(7L, c.list(pc, "F").first().date)
        assertEquals("2/S01E01.mkv", c.list(pc, "F/Series/Dark").single().ref)
        // Seulement ce qui change.
        c = c.merge(answer(false, 6, listOf(item("4", "Dune.mkv")), "\"1\""))
        assertEquals(listOf("Series", "Dune.mkv"), c.list(pc, "F").map { it.name })
        // Gardé sur le téléphone, puis relu : identique.
        val again = PcCatalog().merge(JSONObject(c.toJson().toString()))
        assertEquals(c.items, again.items); assertEquals(c.folders, again.folders); assertEquals(6L, again.seq)
        // Disque débranché : dit clairement ; l'inventaire garde les vidéos. Dossier retiré : ses vidéos partent.
        val off = c.merge(answer(false, 7, emptyList(), folders = """{"id":"F","name":"Films","available":false,"code":"disque_absent"}"""))
        assertEquals("disque_absent", assertThrows(PcError::class.java) { off.list(pc, "F") }.code)
        assertEquals(2, off.list(pc, "F", all = true).size)
        assertTrue(c.merge(answer(false, 8, emptyList(), folders = """{"id":"G","name":"Autre"}""")).items.isEmpty())
    }

    /** Un petit serveur HTTP à plages, qui note chaque demande ; [dead] : adresses qui ne répondent plus. */
    @Test fun lectureSuivieSansRedemander() {
        val data = ByteArray(2_000_000) { (it * 31 % 251).toByte() }
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { srv ->
            thread(isDaemon = true) {
                while (true) {
                    val s = try { srv.accept() } catch (_: IOException) { return@thread }
                    thread(isDaemon = true) {
                        runCatching { s.use {
                            val r = s.getInputStream().bufferedReader(); val first = r.readLine(); var from = 0
                            while (true) { val l = r.readLine(); if (l.isNullOrEmpty()) break; if (l.startsWith("Range:")) from = l.substringAfter("bytes=").substringBefore('-').toInt() }
                            asked += "${first.split(' ')[1]}@$from"
                            val o = s.getOutputStream()
                            if (first.contains("/vieux")) { o.write("HTTP/1.1 404 X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                            o.write("HTTP/1.1 206 X\r\nContent-Length: ${data.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
                            o.write(data, from, data.size - from); o.flush()
                        } }
                    }
                }
            }
            val base = "http://127.0.0.1:${srv.localPort}"
            val r = RangeReader { "$base/film" }
            fun check(at: Int, n: Int) { val b = ByteArray(n); assertEquals(n, r.read(at.toLong(), b, n)); assertArrayEquals(data.copyOfRange(at, at + n), b) }
            check(0, 1000); check(1000, 50_000); check(60_000, 1000)
            assertEquals(1, asked.size)
            check(1_900_000, 100_000); check(10, 10)
            assertEquals(listOf("/film@0", "/film@1900000", "/film@10"), asked.toList())
            r.close()
            // Lien expiré : un neuf est demandé, sans que la lecture s'en aperçoive.
            asked.clear()
            val old = RangeReader { fresh -> if (fresh) "$base/neuf" else "$base/vieux" }
            val b = ByteArray(5); old.read(7, b, 5); old.close()
            assertArrayEquals(data.copyOfRange(7, 12), b)
            assertEquals(listOf("/vieux@7", "/neuf@7"), asked.toList())
        }
    }

    /** L'empreinte ne change que si la liste change ; le PC reçoit les champs du contrat, et rien pour ce qui manque. */
    @Test fun chainesDonneesAuPc() {
        val a = com.rollandostudio.universaltvcast.data.Iptv.Channel("Arte", "https://x.test/a.m3u8", "https://x.test/a.png", "Culture", mapOf("User-Agent" to "X"))
        val b = com.rollandostudio.universaltvcast.data.Iptv.Channel("Deux", "udp://@239.0.0.1:1234")
        val h = PcChannels.hash(listOf(a, b), setOf(b.url))
        assertEquals(h, PcChannels.hash(listOf(a.copy(), b), setOf(b.url)))
        assertEquals(4, setOf(h, PcChannels.hash(listOf(b, a), setOf(b.url)), PcChannels.hash(listOf(a, b), emptySet()), PcChannels.hash(listOf(a), setOf(b.url))).size)
        val o = PcChannels.json(listOf(a, b), setOf(b.url), h)
        assertEquals(h, o.getString("hash"))
        val l = o.getJSONArray("channels")
        assertEquals("X", l.getJSONObject(0).getJSONObject("headers").getString("User-Agent"))
        assertEquals(setOf("name", "url", "fav"), l.getJSONObject(1).keys().asSequence().toSet())
        assertFalse(o.has("hidden") || o.has("guides"))
    }

    /** Programme, nom donné, chaînes masquées et guides : tout ce que le PC montre comme le téléphone. */
    @Test fun chainesAvecLeurProgramme() {
        val a = com.rollandostudio.universaltvcast.data.Iptv.Channel("Arte", "https://x.test/a.m3u8", tvgId = "Arte.fr", country = "fr")
        val m = com.rollandostudio.universaltvcast.data.Iptv.Channel("Masquée", "https://x.test/m.m3u8", "https://x.test/m.png")
        val x = PcChannels.Extra(labels = mapOf(a.url to "Mon Arte"), hidden = listOf(m),
            guides = listOf(com.rollandostudio.universaltvcast.data.IptvStore.Guide("https://g.test/g_FR1.xml.gz", true)))
        val h = PcChannels.hash(listOf(a), emptySet(), x)
        assertEquals(4, setOf(h, PcChannels.hash(listOf(a), emptySet()), PcChannels.hash(listOf(a), emptySet(), x.copy(hidden = emptyList())),
            PcChannels.hash(listOf(a), emptySet(), x.copy(labels = emptyMap()))).size)
        val o = PcChannels.json(listOf(a), emptySet(), h, x)
        val c = o.getJSONArray("channels").getJSONObject(0)
        assertEquals(listOf("Arte.fr", "fr", "Mon Arte"), listOf(c.getString("tvg"), c.getString("country"), c.getString("label")))
        assertEquals("https://x.test/m.png", o.getJSONArray("hidden").getJSONObject(0).getString("logo"))
        val g = o.getJSONArray("guides").getJSONObject(0)
        assertTrue(g.getBoolean("byCountry"))
        assertEquals("https://g.test/g_FR1.xml.gz", g.getString("url"))
    }
}
