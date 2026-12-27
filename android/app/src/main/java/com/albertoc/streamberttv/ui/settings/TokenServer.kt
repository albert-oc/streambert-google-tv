package com.albertoc.streamberttv.ui.settings

import android.content.Context
import android.net.ConnectivityManager
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom

/**
 * Tiny LAN-only HTTP server so the TMDB token can be pasted from a phone instead of typed with the remote.
 * Only serves one random path, only answers private-network clients, and only runs while Settings is open.
 */
class TokenServer(private val onToken: (String) -> Unit) {
    private val path = randomPath()
    private var server: ServerSocket? = null
    private var thread: Thread? = null

    /** Returns the phone URL, or null when the TV has no LAN IPv4 address or no free port. */
    fun start(context: Context): String? {
        val ip = lanIpv4(context) ?: return null
        val socket = PORTS.firstNotNullOfOrNull { port ->
            runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) } }.getOrNull()
        } ?: return null
        server = socket
        thread = Thread({ serve(socket) }, "token-server").apply { isDaemon = true; start() }
        return "http://$ip:${socket.localPort}/$path"
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        thread?.interrupt()
        thread = null
    }

    private fun serve(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            runCatching { client.use { handle(it) } }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 10_000
        val out = client.getOutputStream()
        val address = client.inetAddress
        if (!(address.isSiteLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress)) {
            return respond(out, 403, "Forbidden")
        }
        val input = BufferedInputStream(client.getInputStream())
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) return respond(out, 400, "Bad request")
        val method = parts[0]
        val target = parts[1].substringBefore("?").trimStart('/')

        var contentLength = 0
        while (true) {
            val header = readLine(input) ?: break
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
            }
        }
        if (target != path) return respond(out, 404, "Not found")

        when (method) {
            "GET" -> respond(out, 200, page(null))
            "POST" -> {
                if (contentLength !in 1..MAX_BODY) return respond(out, 413, page("That doesn't look like a token."))
                val body = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(body, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                val token = String(body, 0, read, Charsets.UTF_8)
                    .split("&")
                    .firstOrNull { it.startsWith("token=") }
                    ?.let { URLDecoder.decode(it.removePrefix("token="), "UTF-8") }
                    ?.trim()
                    .orEmpty()
                if (token.length < 20 || token.any { it.isWhitespace() }) {
                    respond(out, 200, page("That doesn't look like a TMDB token. Copy it again and retry."))
                } else {
                    onToken(token)
                    respond(out, 200, page("Saved. The TV is using the new token; you can close this page."))
                }
            }
            else -> respond(out, 405, "Method not allowed")
        }
    }

    private fun readLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buffer.size() == 0) null else buffer.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) return buffer.toString(Charsets.UTF_8.name()).trimEnd('\r')
            if (buffer.size() > 8_192) return null
            buffer.write(b)
        }
    }

    private fun respond(out: OutputStream, status: Int, body: String) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            else -> "Payload Too Large"
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private fun page(notice: String?): String = """
        <!doctype html>
        <html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>Streambert TV token</title>
        <style>
          body{font-family:system-ui,sans-serif;background:#0b0f14;color:#f5f7fa;margin:0;padding:24px;}
          h1{font-size:22px;margin:0 0 8px}
          p{color:#b8c0cc;line-height:1.45}
          textarea{width:100%;box-sizing:border-box;min-height:140px;border-radius:10px;border:1px solid #2a3340;
            background:#14181f;color:#f5f7fa;padding:12px;font:14px monospace}
          button{margin-top:14px;width:100%;padding:14px;border:0;border-radius:10px;background:#e50914;color:#fff;font-size:17px;font-weight:600}
          .notice{background:#14181f;border-left:4px solid #e50914;padding:12px;border-radius:6px;color:#f5f7fa}
          a{color:#ff6b72}
        </style></head>
        <body>
          <h1>Streambert TV</h1>
          ${notice?.let { "<p class=\"notice\">$it</p>" }.orEmpty()}
          <p>Paste your TMDB <b>API Read Access Token</b> (the long one that starts with <code>eyJ</code>) and tap Save.
          You can find it at <a href="https://www.themoviedb.org/settings/api">themoviedb.org/settings/api</a>.</p>
          <form method="post">
            <textarea name="token" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="eyJ..."></textarea>
            <button type="submit">Save to TV</button>
          </form>
        </body></html>
    """.trimIndent()

    private companion object {
        val PORTS = listOf(8787, 8788, 8789, 0)
        const val MAX_BODY = 16_384

        fun randomPath(): String {
            val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
            val random = SecureRandom()
            return (1..8).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
        }

        fun lanIpv4(context: Context): String? {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
            val network = cm.activeNetwork ?: return null
            return cm.getLinkProperties(network)?.linkAddresses
                ?.map { it.address }
                ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress
        }
    }
}
