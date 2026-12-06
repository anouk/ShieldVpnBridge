package com.basecamp.shieldvpn

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom

/**
 * Tiny on-demand HTTP server for getting a `.conf` onto the TV from another
 * device on the LAN: the user opens `http://<tv-ip>:<port>/<token>` in a
 * browser, pastes or drag-drops the conf, and we hand the text back to the
 * caller. Typing a WireGuard key with a TV remote is the alternative — this
 * exists so nobody ever has to do that.
 *
 * Deliberately NOT always-on:
 *  - It only runs while the "Receive over network" dialog is open, and the
 *    caller stops it on dismiss (plus a belt-and-braces auto-stop timeout).
 *  - Upload-only: it never serves the current config, only accepts a new one.
 *  - The URL path is a random one-time token; requests for any other path get
 *    a 404 without the upload form, so a LAN port-scan can't even find the
 *    form, let alone post to it.
 *  - Uploads are capped at [MAX_BODY_BYTES] and validated with the WireGuard
 *    parser before being accepted.
 *
 * Plaintext HTTP, so the conf (private key included) crosses the LAN
 * unencrypted — same trust model as pushing it over adb. Acceptable for a
 * home LAN; the server's whole lifetime is a few seconds of one config away
 * from closing.
 */
class ConfigReceiverServer(
    /** Returns an error message to show in the browser, or null to accept. */
    private val validate: (String) -> String?,
    /** Called off the main thread with the accepted conf text. */
    private val onReceived: (text: String, remoteHost: String) -> Unit,
) {
    companion object {
        const val PREFERRED_PORT = 8099
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val TOKEN_CHARS = "abcdefghjkmnpqrstuvwxyz23456789" // no 0/O/1/l/i
        private const val TOKEN_LEN = 6

        /** Site-local IPv4 of this device, or null when there's no LAN. */
        fun deviceLanAddress(): String? =
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
                .flatMap { it.inetAddresses.asSequence() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.hostAddress
    }

    private var socket: ServerSocket? = null
    private var thread: Thread? = null
    @Volatile private var stopped = false

    val token: String = buildString {
        val rng = SecureRandom()
        repeat(TOKEN_LEN) { append(TOKEN_CHARS[rng.nextInt(TOKEN_CHARS.length)]) }
    }

    var port: Int = -1
        private set

    /** Full URL to show on the TV, or null if we couldn't find a LAN address. */
    fun url(): String? = deviceLanAddress()?.let { "http://$it:$port/$token" }

    /** Bind and start accepting. Throws if no port can be bound. */
    fun start() {
        val sock = try {
            ServerSocket(PREFERRED_PORT)
        } catch (_: java.io.IOException) {
            ServerSocket(0) // preferred port busy — any free one
        }
        socket = sock
        port = sock.localPort
        thread = Thread({
            while (!stopped) {
                val client = try {
                    sock.accept()
                } catch (_: SocketException) {
                    break // socket closed by stop()
                }
                runCatching { client.use { handle(it) } }
            }
        }, "config-receiver").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        stopped = true
        runCatching { socket?.close() }
    }

    // ---- request handling --------------------------------------------------

    private fun handle(client: Socket) {
        client.soTimeout = 10_000
        val input = client.getInputStream()
        val reader = BufferedReader(InputStreamReader(input, Charsets.ISO_8859_1))

        val requestLine = reader.readLine() ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) return
        val (method, path) = parts

        var contentLength = 0
        while (true) {
            val line = reader.readLine() ?: return
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).equals("Content-Length", ignoreCase = true)) {
                contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
            }
        }

        if (path.trimEnd('/') != "/$token") {
            respond(client, "404 Not Found", "text/plain", "not here")
            return
        }

        when (method) {
            "GET" -> respond(client, "200 OK", "text/html; charset=utf-8", FORM_PAGE)
            "POST" -> {
                if (contentLength <= 0 || contentLength > MAX_BODY_BYTES) {
                    respond(client, "413 Payload Too Large", "text/plain; charset=utf-8",
                        "Config must be between 1 byte and $MAX_BODY_BYTES bytes.")
                    return
                }
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = reader.read(buf, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                // Body was read as ISO-8859-1 chars == raw bytes; re-decode UTF-8.
                val text = String(
                    String(buf, 0, read).toByteArray(Charsets.ISO_8859_1),
                    Charsets.UTF_8,
                ).trim()
                val error = validate(text)
                if (error != null) {
                    respond(client, "422 Unprocessable Entity", "text/plain; charset=utf-8",
                        "Config rejected: $error")
                } else {
                    respond(client, "200 OK", "text/plain; charset=utf-8",
                        "Config received — check the TV screen.")
                    onReceived(text, client.inetAddress?.hostAddress ?: "?")
                }
            }
            else -> respond(client, "405 Method Not Allowed", "text/plain", "GET or POST only")
        }
    }

    private fun respond(client: Socket, status: String, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        client.getOutputStream().apply {
            write(head.toByteArray(Charsets.ISO_8859_1))
            write(bytes)
            flush()
        }
    }
}

/**
 * The upload page. Self-contained: dark, remote-free, works with paste or
 * drag-and-drop of a .conf file. Posts the raw text back to the same URL.
 */
private val FORM_PAGE = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Shield VPN Bridge — send config</title>
<style>
  body { background:#101820; color:#eee; font-family:system-ui,sans-serif;
         max-width:640px; margin:40px auto; padding:0 16px; }
  h1 { font-size:1.3rem; }
  #drop { border:2px dashed #4a90d9; border-radius:8px; padding:24px;
          text-align:center; color:#9bb; margin-bottom:12px; }
  #drop.hover { background:#18242e; border-color:#7fd4c1; }
  textarea { width:100%; height:16rem; background:#000; color:#eee;
             font-family:ui-monospace,monospace; font-size:.85rem;
             border:1px solid #333; border-radius:6px; padding:10px;
             box-sizing:border-box; }
  button { margin-top:12px; background:#4a90d9; border:0; color:#fff;
           padding:10px 22px; font-size:1rem; border-radius:6px; cursor:pointer; }
  button:disabled { opacity:.5; }
  #msg { margin-top:12px; min-height:1.4em; }
  .ok { color:#7fd4c1; } .err { color:#e08080; }
</style>
</head>
<body>
<h1>Send WireGuard config to the TV</h1>
<div id="drop">Drop a <code>.conf</code> file here, or paste below</div>
<textarea id="conf" placeholder="[Interface]&#10;PrivateKey = …" spellcheck="false"></textarea>
<button id="send">Send to TV</button>
<div id="msg"></div>
<script>
  const drop = document.getElementById('drop');
  const conf = document.getElementById('conf');
  const msg  = document.getElementById('msg');
  const send = document.getElementById('send');
  ['dragover','dragenter'].forEach(e => drop.addEventListener(e, ev => {
    ev.preventDefault(); drop.classList.add('hover');
  }));
  ['dragleave','drop'].forEach(e => drop.addEventListener(e, ev => {
    ev.preventDefault(); drop.classList.remove('hover');
  }));
  drop.addEventListener('drop', async ev => {
    const f = ev.dataTransfer.files[0];
    if (f) conf.value = await f.text();
  });
  send.addEventListener('click', async () => {
    send.disabled = true; msg.textContent = 'Sending…'; msg.className = '';
    try {
      const r = await fetch(location.href, { method:'POST', body: conf.value });
      msg.textContent = await r.text();
      msg.className = r.ok ? 'ok' : 'err';
    } catch (e) {
      msg.textContent = 'Could not reach the TV — did the dialog close?';
      msg.className = 'err';
    }
    send.disabled = false;
  });
</script>
</body>
</html>
""".trimIndent()
