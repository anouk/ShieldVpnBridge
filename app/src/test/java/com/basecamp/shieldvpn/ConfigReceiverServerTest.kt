package com.basecamp.shieldvpn

import com.wireguard.crypto.KeyPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Real end-to-end HTTP exercise of [ConfigReceiverServer] on localhost: the
 * same GET/POST flow a browser on the LAN performs, including validation via
 * the actual WireGuard parser.
 */
class ConfigReceiverServerTest {

    private fun validConf(): String {
        val iface = KeyPair()
        val peer = KeyPair()
        return """
            [Interface]
            PrivateKey = ${iface.privateKey.toBase64()}
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = ${peer.publicKey.toBase64()}
            Endpoint = 192.0.2.1:51820
            AllowedIPs = 0.0.0.0/0
        """.trimIndent()
    }

    private fun withServer(
        onReceived: (String, String) -> Unit = { _, _ -> },
        block: (ConfigReceiverServer) -> Unit,
    ) {
        val server = ConfigReceiverServer(
            validate = { text ->
                runCatching { TunnelConfigRepo.parse(text) }
                    .exceptionOrNull()?.let { it.message ?: "unparseable" }
            },
            onReceived = onReceived,
        )
        server.start()
        try {
            block(server)
        } finally {
            server.stop()
        }
    }

    private fun request(
        server: ConfigReceiverServer,
        path: String,
        body: String? = null,
    ): Pair<Int, String> {
        val conn = URL("http://127.0.0.1:${server.port}$path")
            .openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        if (body != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val text = (if (code < 400) conn.inputStream else conn.errorStream)
            ?.use { it.reader().readText() } ?: ""
        conn.disconnect()
        return code to text
    }

    @Test
    fun `GET with token serves the upload form`() = withServer { server ->
        val (code, page) = request(server, "/${server.token}")
        assertEquals(200, code)
        assertTrue(page.contains("Send WireGuard config"))
    }

    @Test
    fun `wrong path gets 404 without the form`() = withServer { server ->
        val (code, page) = request(server, "/nope")
        assertEquals(404, code)
        assertTrue(!page.contains("Send WireGuard config"))
    }

    @Test
    fun `invalid conf is rejected with 422 and not delivered`() {
        var delivered: String? = null
        withServer(onReceived = { text, _ -> delivered = text }) { server ->
            val (code, msg) = request(server, "/${server.token}", "not a wireguard conf")
            assertEquals(422, code)
            assertTrue(msg.startsWith("Config rejected"))
            assertNull(delivered)
        }
    }

    @Test
    fun `valid conf is accepted and delivered`() {
        val conf = validConf()
        val latch = CountDownLatch(1)
        var delivered: String? = null
        withServer(onReceived = { text, _ -> delivered = text; latch.countDown() }) { server ->
            val (code, msg) = request(server, "/${server.token}", conf)
            assertEquals(200, code)
            assertTrue(msg.contains("Config received"))
            assertTrue(latch.await(5, TimeUnit.SECONDS))
            assertEquals(conf, delivered)
        }
    }

    @Test
    fun `oversized body is refused`() = withServer { server ->
        val big = "x".repeat(65 * 1024)
        val (code, _) = request(server, "/${server.token}", big)
        assertEquals(413, code)
    }
}
