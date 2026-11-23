package com.greenart7c3.morganite

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * The guard must judge the address actually connected to, not the URL: here a
 * public-looking host name resolves to loopback (what DNS rebinding does).
 */
class PrivateAddressGuardTest {
    private lateinit var server: ServerSocket
    private lateinit var redirector: ServerSocket

    // Answers every request with "ok", or with a redirect to [target] when set.
    private fun serve(socket: ServerSocket, target: String?) = thread(isDaemon = true) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            client.use {
                val reader = it.getInputStream().bufferedReader()
                while (reader.readLine()?.isNotEmpty() == true) Unit
                val response = if (target == null) {
                    "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                } else {
                    "HTTP/1.1 302 Found\r\nLocation: $target\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                }
                it.getOutputStream().write(response.toByteArray())
            }
        }
    }

    @Before
    fun setUp() {
        server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        redirector = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        serve(server, null)
        serve(redirector, "http://127.0.0.1:${server.localPort}/")
    }

    @After
    fun tearDown() {
        server.close()
        redirector.close()
    }

    // Resolves every host name to loopback, as a rebinding DNS server would.
    private val rebindingDns = Dns { listOf(InetAddress.getLoopbackAddress()) }

    private fun client(guarded: Boolean) = OkHttpClient.Builder()
        .dns(rebindingDns)
        .apply { if (guarded) addNetworkInterceptor(PrivateAddressGuard) }
        .build()

    private fun fetch(client: OkHttpClient, url: String): Result<String> = runCatching {
        client.newCall(Request.Builder().url(url).build()).execute().use { it.body.string() }
    }

    @Test
    fun `an unguarded client reaches the loopback server (control)`() {
        assertEquals("ok", fetch(client(guarded = false), "http://public.example:${server.localPort}/").getOrThrow())
    }

    @Test
    fun `blocks a public host name that resolves to loopback`() {
        val result = fetch(client(guarded = true), "http://public.example:${server.localPort}/")
        assertTrue("expected a block, got $result", result.exceptionOrNull() is BlockedAddressException)
    }

    // Both servers are on loopback, so this blocks on the first hop; it does not
    // prove per-hop checking on its own (that is OkHttp's network-interceptor
    // contract: they run once per network request, redirects included).
    @Test
    fun `blocks a redirecting host that resolves to loopback`() {
        // The unguarded client follows the redirect to the "ok" server...
        assertEquals("ok", fetch(client(guarded = false), "http://public.example:${redirector.localPort}/").getOrThrow())
        // ...the guarded one refuses.
        val result = fetch(client(guarded = true), "http://public.example:${redirector.localPort}/")
        assertTrue("expected a block, got $result", result.exceptionOrNull() is BlockedAddressException)
    }
}
