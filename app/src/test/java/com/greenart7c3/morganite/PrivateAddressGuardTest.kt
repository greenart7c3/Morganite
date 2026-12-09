package com.greenart7c3.morganite

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PrivateAddressGuardTest {
    private lateinit var server: ServerSocket
    private lateinit var redirector: ServerSocket

    private fun serveOkOrRedirect(socket: ServerSocket, redirectTarget: String?) = thread(isDaemon = true) {
        while (!socket.isClosed) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            client.use {
                val reader = it.getInputStream().bufferedReader()
                while (reader.readLine()?.isNotEmpty() == true) {
                }
                val response = if (redirectTarget == null) {
                    "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                } else {
                    "HTTP/1.1 302 Found\r\nLocation: $redirectTarget\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                }
                it.getOutputStream().write(response.toByteArray())
            }
        }
    }

    @Before
    fun setUp() {
        server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        redirector = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        serveOkOrRedirect(server, null)
        serveOkOrRedirect(redirector, "http://127.0.0.1:${server.localPort}/")
    }

    @After
    fun tearDown() {
        server.close()
        redirector.close()
    }

    private val loopbackRebindingDns = Dns { listOf(InetAddress.getLoopbackAddress()) }

    private fun client(guarded: Boolean) = OkHttpClient.Builder()
        .dns(loopbackRebindingDns)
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

    @Test
    fun `blocks a redirecting host that resolves to loopback`() {
        assertEquals("ok", fetch(client(guarded = false), "http://public.example:${redirector.localPort}/").getOrThrow())
        val result = fetch(client(guarded = true), "http://public.example:${redirector.localPort}/")
        assertTrue("expected a block, got $result", result.exceptionOrNull() is BlockedAddressException)
    }
}
