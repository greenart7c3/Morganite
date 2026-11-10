package com.greenart7c3.morganite

import com.greenart7c3.morganite.blossom.BlossomAuthEventData
import com.greenart7c3.morganite.blossom.BlossomAuthOutcome
import com.greenart7c3.morganite.blossom.BlossomVerb
import com.greenart7c3.morganite.blossom.checkBlossomAuth
import com.greenart7c3.morganite.blossom.normalizePubkeyHex
import com.greenart7c3.morganite.blossom.serverTagMatches
import com.greenart7c3.morganite.models.BlobDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun `accepts a created_at within the clock skew`() {
        assertEquals(BlossomAuthOutcome.Allowed, check(event(createdAt = now + 30)))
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
