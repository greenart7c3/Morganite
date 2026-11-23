package com.greenart7c3.morganite

import com.greenart7c3.morganite.blossom.BlossomAuthEventData
import com.greenart7c3.morganite.blossom.BlossomAuthOutcome
import com.greenart7c3.morganite.blossom.BlossomVerb
import com.greenart7c3.morganite.blossom.ListQuery
import com.greenart7c3.morganite.blossom.MirrorSource
import com.greenart7c3.morganite.blossom.MirrorSourcesResult
import com.greenart7c3.morganite.blossom.blobHashFromPath
import com.greenart7c3.morganite.blossom.blobUrlsForServerHint
import com.greenart7c3.morganite.blossom.checkBlossomAuth
import com.greenart7c3.morganite.blossom.declaredMimeType
import com.greenart7c3.morganite.blossom.decodeUtf8Strict
import com.greenart7c3.morganite.blossom.parseListQuery
import com.greenart7c3.morganite.blossom.parseMirrorSources
import com.greenart7c3.morganite.blossom.normalizePubkeyHex
import com.greenart7c3.morganite.blossom.serverTagMatches
import com.greenart7c3.morganite.models.BlobDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class BlossomAuthTest {
    private val pubkey = "a".repeat(64)
    private val hash = "b".repeat(64)
    private val now = 1_700_000_000L

    private fun event(
        pubkey: String = this.pubkey,
        createdAt: Long = now,
        type: String? = BlossomVerb.UPLOAD,
        hashes: List<String> = listOf(hash),
        servers: List<String> = emptyList(),
        expiration: Long? = now + 60,
    ) = BlossomAuthEventData(
        pubkey = pubkey,
        createdAt = createdAt,
        type = type,
        hashes = hashes,
        servers = servers,
        expiration = expiration,
    )

    private fun check(
        event: BlossomAuthEventData,
        verb: String = BlossomVerb.UPLOAD,
        hash: String? = this.hash,
        host: String? = "192.168.1.10:24243",
        allowed: Set<String> = setOf(pubkey),
        requireAllowlist: Boolean = true,
    ) = checkBlossomAuth(
        event = event,
        verb = verb,
        hash = hash,
        host = host,
        allowedPubkeys = allowed,
        requireAllowlist = requireAllowlist,
        nowSeconds = now,
    )

    private fun assertDenied(status: Int, outcome: BlossomAuthOutcome) {
        assertTrue("expected a denial, got $outcome", outcome is BlossomAuthOutcome.Denied)
        assertEquals(status, (outcome as BlossomAuthOutcome.Denied).status)
    }

    @Test
    fun `accepts a well formed upload authorization`() {
        assertEquals(BlossomAuthOutcome.Allowed, check(event()))
    }

    @Test
    fun `rejects an expired event`() {
        assertDenied(401, check(event(expiration = now - 1)))
    }

    @Test
    fun `rejects a missing expiration tag`() {
        assertDenied(401, check(event(expiration = null)))
    }

    @Test
    fun `rejects an event from the future`() {
        assertDenied(401, check(event(createdAt = now + 120)))
    }

    @Test
    fun `rejects a created_at even one second in the future`() {
        assertDenied(401, check(event(createdAt = now + 1)))
    }

    @Test
    fun `accepts a created_at of now`() {
        assertEquals(BlossomAuthOutcome.Allowed, check(event(createdAt = now)))
    }

    @Test
    fun `rejects the wrong verb`() {
        assertDenied(401, check(event(type = BlossomVerb.DELETE)))
    }

    @Test
    fun `rejects a missing verb`() {
        assertDenied(401, check(event(type = null)))
    }

    @Test
    fun `rejects an event that does not cover the blob`() {
        assertDenied(401, check(event(hashes = listOf("c".repeat(64)))))
    }

    @Test
    fun `skips the hash check when the blob hash is not known yet`() {
        assertEquals(BlossomAuthOutcome.Allowed, check(event(hashes = emptyList()), hash = null))
    }

    @Test
    fun `rejects an event for another server`() {
        assertDenied(401, check(event(servers = listOf("https://blossom.example.com"))))
    }

    @Test
    fun `accepts an event for this server`() {
        val outcome = check(event(servers = listOf("http://192.168.1.10:24243/")))
        assertEquals(BlossomAuthOutcome.Allowed, outcome)
    }

    @Test
    fun `accepts a server tag naming the public url when the proxy rewrote the host`() {
        val outcome = checkBlossomAuth(
            event = event(servers = listOf("blossom.example.com")),
            verb = BlossomVerb.UPLOAD,
            hash = hash,
            host = "localhost:24243",
            allowedPubkeys = setOf(pubkey),
            requireAllowlist = true,
            nowSeconds = now,
            publicBaseUrl = "https://blossom.example.com/",
        )
        assertEquals(BlossomAuthOutcome.Allowed, outcome)
    }

    @Test
    fun `a blank public url does not match any server tag`() {
        val outcome = checkBlossomAuth(
            event = event(servers = listOf("blossom.example.com")),
            verb = BlossomVerb.UPLOAD,
            hash = hash,
            host = "localhost:24243",
            allowedPubkeys = setOf(pubkey),
            requireAllowlist = true,
            nowSeconds = now,
            publicBaseUrl = "  ",
        )
        assertDenied(401, outcome)
    }

    @Test
    fun `rejects a pubkey that is not allowlisted`() {
        assertDenied(403, check(event(), allowed = setOf("d".repeat(64))))
    }

    @Test
    fun `does not require the allowlist for list requests`() {
        val outcome = check(
            event(type = BlossomVerb.LIST),
            verb = BlossomVerb.LIST,
            hash = null,
            allowed = emptySet(),
            requireAllowlist = false,
        )
        assertEquals(BlossomAuthOutcome.Allowed, outcome)
    }

    @Test
    fun `matches server tags ignoring scheme and port`() {
        assertTrue(serverTagMatches("https://blossom.example.com", "blossom.example.com:24243"))
        assertTrue(serverTagMatches("*", null))
        assertTrue(!serverTagMatches("https://other.example.com", "blossom.example.com:24243"))
    }

    @Test
    fun `normalizes hex and npub pubkeys`() {
        val hex = "3bf0c63fcb93463407af97a5e5ee64fa883d107ef9e558472c4eb9aaaefa459d"
        assertEquals(hex, normalizePubkeyHex(hex.uppercase()))
        assertEquals(hex, normalizePubkeyHex("npub180cvv07tjdrrgpa0j7j7tmnyl2yr6yr7l8j4s3evf6u64th6gkwsyjh6w6"))
        assertEquals(null, normalizePubkeyHex("not-a-key"))
    }
}

class BlossomRequestsTest {
    private val hash = "b".repeat(64)

    @Test
    fun `takes the hash only from an exact blob path`() {
        assertEquals(hash, blobHashFromPath("/$hash"))
        assertEquals(hash, blobHashFromPath("/$hash.png"))
        assertEquals(null, blobHashFromPath("/foo/$hash/bar"))
        assertEquals(null, blobHashFromPath("/foo/$hash"))
        assertEquals(null, blobHashFromPath("/${hash}x"))
        assertEquals(null, blobHashFromPath("/${hash.uppercase()}"))
    }

    @Test
    fun `ignores missing, wildcard and generic content types`() {
        assertEquals(null, declaredMimeType(null))
        assertEquals(null, declaredMimeType(""))
        assertEquals(null, declaredMimeType("*/*"))
        assertEquals(null, declaredMimeType("image/*"))
        assertEquals(null, declaredMimeType("application/octet-stream"))
        assertEquals(null, declaredMimeType("not a type"))
    }

    @Test
    fun `keeps a real content type without its parameters`() {
        assertEquals("text/plain", declaredMimeType("text/plain; charset=utf-8"))
        assertEquals("image/svg+xml", declaredMimeType("image/svg+xml"))
    }
}

class MirrorSourcesTest {
    private val hash = "b".repeat(64)
    private val other = "c".repeat(64)

    private fun valid(body: String) = parseMirrorSources(body, hash) as MirrorSourcesResult.Valid

    private fun invalid(body: String) = parseMirrorSources(body, hash) as MirrorSourcesResult.Invalid

    @Test
    fun `accepts http urls and blossom uris across lf and crlf lines`() {
        val sources = valid(
            "  https://cdn.example.com/$hash.pdf \r\n\r\nhttp://other.example.com/$hash\n" +
                "blossom:$hash.pdf?xs=cdn.example.com&as=${"e".repeat(64)}&sz=42",
        ).sources
        assertEquals(MirrorSource.Http("https://cdn.example.com/$hash.pdf"), sources[0])
        assertEquals(MirrorSource.Http("http://other.example.com/$hash"), sources[1])
        assertEquals(
            MirrorSource.Blossom(hash, "pdf", listOf("cdn.example.com"), listOf("e".repeat(64)), 42),
            sources[2],
        )
    }

    @Test
    fun `accepts a final line without a newline`() {
        assertEquals(1, valid("https://cdn.example.com/$hash").sources.size)
    }

    @Test
    fun `rejects an empty body or a body of blank lines`() {
        assertEquals(400, invalid("").status)
        assertEquals(400, invalid("\r\n  \n\t\n").status)
    }

    @Test
    fun `rejects unsupported or malformed references`() {
        assertEquals(400, invalid("ftp://cdn.example.com/$hash").status)
        assertEquals(400, invalid("cdn.example.com/$hash").status)
        assertEquals(400, invalid("https://cdn.example.com/$hash\nnot a url").status)
        // blossom: URIs need a lowercase hash and an extension.
        assertEquals(400, invalid("blossom:$hash").status)
        assertEquals(400, invalid("blossom:${hash.uppercase()}.pdf").status)
        assertEquals(400, invalid("blossom:$hash.pdf?as=nothex").status)
        assertEquals(400, invalid("blossom:$hash.pdf?sz=0").status)
    }

    @Test
    fun `a blossom uri for another blob is a conflict`() {
        assertEquals(409, invalid("https://cdn.example.com/$hash\nblossom:$other.pdf").status)
    }

    @Test
    fun `malformed lines win over a conflicting blossom uri`() {
        assertEquals(400, invalid("blossom:$other.pdf\nnot a url").status)
    }

    @Test
    fun `server hints without a scheme try https then http`() {
        assertEquals(
            listOf("https://cdn.example.com/$hash.pdf", "http://cdn.example.com/$hash.pdf"),
            blobUrlsForServerHint("cdn.example.com/", hash, "pdf"),
        )
        assertEquals(listOf("http://cdn.example.com/$hash.pdf"), blobUrlsForServerHint("http://cdn.example.com", hash, "pdf"))
    }

    @Test
    fun `decodes utf8 strictly`() {
        assertEquals("ok", decodeUtf8Strict("ok".toByteArray()))
        assertEquals(null, decodeUtf8Strict(byteArrayOf(0xff.toByte(), 0xfe.toByte())))
    }

    @Test
    fun `parses list paging parameters`() {
        assertEquals(ListQuery(null, null, 0, Long.MAX_VALUE), parseListQuery(null, null, null, null))
        assertEquals(ListQuery(hash, 10, 5, 9), parseListQuery(hash, "10", "5", "9"))
        assertEquals(null, parseListQuery("nothex", null, null, null))
        assertEquals(null, parseListQuery(null, "0", null, null))
        assertEquals(null, parseListQuery(null, "ten", null, null))
        assertEquals(null, parseListQuery(null, null, "yesterday", null))
    }
}

class NonPublicAddressTest {
    private fun nonPublic(address: String) = InetAddress.getByName(address).isNonPublic()

    @Test
    fun `blocks the device, the lan and reserved ranges`() {
        listOf(
            "127.0.0.1", "0.0.0.0", "10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.50.240",
            "169.254.169.254", "100.64.0.31", "224.0.0.1", "255.255.255.255",
            "::1", "::", "fe80::1", "fd00::1", "::ffff:192.168.1.1", "64:ff9b::10.0.0.1",
        ).forEach { assertTrue("$it should be blocked", nonPublic(it)) }
    }

    @Test
    fun `allows public addresses`() {
        listOf("1.1.1.1", "8.8.8.8", "172.32.0.1", "100.128.0.1", "2606:4700:4700::1111", "64:ff9b::1.1.1.1")
            .forEach { assertTrue("$it should be allowed", !nonPublic(it)) }
    }
}

class BlobDescriptorTest {
    @Test
    fun `serializes a descriptor with nip94 tags`() {
        val descriptor = BlobDescriptor(
            url = "http://localhost:24243/abc.jpg",
            sha256 = "abc",
            size = 42,
            type = "image/jpeg",
            uploaded = 1_700_000_000,
        )

        assertEquals(
            "{\"url\":\"http://localhost:24243/abc.jpg\",\"sha256\":\"abc\",\"size\":42," +
                "\"type\":\"image/jpeg\",\"uploaded\":1700000000," +
                "\"nip94\":[[\"url\",\"http://localhost:24243/abc.jpg\"],[\"m\",\"image/jpeg\"]," +
                "[\"x\",\"abc\"],[\"ox\",\"abc\"],[\"size\",\"42\"]]}",
            descriptor.toJson(),
        )
    }
}
