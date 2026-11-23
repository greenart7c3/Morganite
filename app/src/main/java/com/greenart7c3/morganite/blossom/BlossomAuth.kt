package com.greenart7c3.morganite.blossom

import com.greenart7c3.morganite.toHex
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import com.vitorpamplona.quartz.nip19Bech32.bech32.bechToBytes
import kotlin.io.encoding.Base64

/** Blossom authorization verbs (the value of the `t` tag). */
internal object BlossomVerb {
    const val GET = "get"
    const val UPLOAD = "upload"
    const val LIST = "list"
    const val DELETE = "delete"
    const val MEDIA = "media"
}

/** Kind of the Blossom authorization event (BUD-01). */
internal const val BLOSSOM_AUTH_KIND = 24242

/** Prefix of the `Authorization` header carrying the base64-encoded auth event. */
internal const val AUTH_HEADER_SCHEME = "Nostr "

/**
 * The parts of a kind-24242 authorization event the rules care about. Kept as a
 * plain data holder so the rules can be unit-tested without parsing or verifying
 * a real event.
 */
internal data class BlossomAuthEventData(
    val pubkey: String,
    val createdAt: Long,
    val type: String?,
    val hashes: List<String>,
    val servers: List<String>,
    val expiration: Long?,
)

/** Outcome of validating an auth event against a request. */
internal sealed interface BlossomAuthOutcome {
    data object Allowed : BlossomAuthOutcome

    /** [status] is the HTTP status to answer with, [reason] goes into `X-Reason`. */
    data class Denied(val status: Int, val reason: String) : BlossomAuthOutcome
}

/**
 * Validates the tag/time rules of a Blossom authorization event against the
 * request being served (BUD-01). Signature and kind are checked before this, in
 * [parseAuthorizationHeader].
 *
 * @param hash blob hash the request targets, or null when it is not known yet
 *   (an upload only learns its hash after the body was hashed).
 * @param host value of the request's Host header, used to match `server` tags.
 * @param publicBaseUrl the public URL the user configured (blank when unset). A
 *   `server` tag naming it is accepted too: behind a tunnel or reverse proxy the
 *   Host header is often rewritten to the device's own address.
 * @param requireAllowlist true for write verbs, which are restricted to the
 *   pubkeys the user allowed.
 * @return null when the event authorizes the request, otherwise the denial.
 */
internal fun checkBlossomAuth(
    event: BlossomAuthEventData,
    verb: String,
    hash: String?,
    host: String?,
    allowedPubkeys: Set<String>,
    requireAllowlist: Boolean,
    nowSeconds: Long,
    publicBaseUrl: String = "",
): BlossomAuthOutcome {
    // BUD-11: created_at MUST be in the past. No clock skew is tolerated.
    if (event.createdAt > nowSeconds) {
        return denied(401, "Authorization event is from the future")
    }
    val expiration = event.expiration
        ?: return denied(401, "Authorization event has no expiration tag")
    if (expiration <= nowSeconds) {
        return denied(401, "Authorization event expired")
    }
    if (event.type != verb) {
        return denied(401, "Authorization event is for '${event.type}', expected '$verb'")
    }
    if (hash != null && hash !in event.hashes) {
        return denied(401, "Authorization event does not cover this blob")
    }
    if (event.servers.isNotEmpty() &&
        !event.servers.any { serverTagMatches(it, host) || serverTagMatches(it, publicBaseUrl) }
    ) {
        return denied(401, "Authorization event is for another server")
    }
    if (requireAllowlist && event.pubkey !in allowedPubkeys) {
        return denied(403, "This public key is not allowed to use this server")
    }
    return BlossomAuthOutcome.Allowed
}

private fun denied(status: Int, reason: String) = BlossomAuthOutcome.Denied(status, reason)

/**
 * Compares a `server` tag with the Host header of the request. Scheme and port are
 * ignored, so `https://blossom.example.com` matches `blossom.example.com:24243`,
 * and `*` matches any host.
 */
internal fun serverTagMatches(tag: String, host: String?): Boolean {
    if (tag.trim() == "*") return true
    if (host.isNullOrBlank()) return false
    return serverKey(tag) == serverKey(host)
}

private fun serverKey(value: String): String {
    val withoutScheme = value.trim().substringAfter("://")
    val authority = withoutScheme.substringBefore('/')
    return authority.substringBefore(':').lowercase()
}

/**
 * Parses an `Authorization: Nostr <base64 event>` header into the auth event it
 * carries, returning null when the header is missing, malformed, of the wrong
 * kind or not correctly signed.
 */
internal fun parseAuthorizationHeader(header: String?): Event? {
    if (header.isNullOrBlank()) return null
    if (!header.regionMatches(0, AUTH_HEADER_SCHEME, 0, AUTH_HEADER_SCHEME.length, ignoreCase = true)) return null

    val token = header.substring(AUTH_HEADER_SCHEME.length).trim()
    val json = decodeBase64(token) ?: return null
    val event = runCatching { Event.fromJsonOrNull(json) }.getOrNull() ?: return null
    if (event.kind != BLOSSOM_AUTH_KIND) return null
    if (!runCatching { event.verify() }.getOrDefault(false)) return null

    return event
}

/** Accepts both standard and url-safe base64, with or without padding. */
private fun decodeBase64(token: String): String? {
    val padded = token + "=".repeat((4 - token.length % 4) % 4)
    for (codec in listOf(Base64.Default, Base64.UrlSafe)) {
        for (candidate in listOf(token, padded)) {
            val decoded = runCatching { codec.decode(candidate).decodeToString() }.getOrNull()
            if (decoded != null) return decoded
        }
    }
    return null
}

/** Converts an auth event into the plain data holder the rules operate on. */
internal fun Event.toBlossomAuthData(): BlossomAuthEventData = BlossomAuthEventData(
    pubkey = pubKey,
    createdAt = createdAt,
    type = firstTagValue("t"),
    hashes = tagValues("x"),
    servers = tagValues("server"),
    expiration = firstTagValue("expiration")?.toLongOrNull(),
)

/** Blob hashes an auth event covers (its `x` tags). */
internal fun Event.blossomHashes(): List<String> = tagValues("x")

private fun Event.firstTagValue(name: String): String? =
    tags.firstOrNull { it.size > 1 && it[0] == name }?.get(1)

private fun Event.tagValues(name: String): List<String> =
    tags.filter { it.size > 1 && it[0] == name }.map { it[1] }

private val HEX_PUBKEY = Regex("^[0-9a-f]{64}$")

/**
 * Normalises a user-entered public key: hex keys are lowercased, `npub1...` keys
 * are decoded to hex. Returns null when the input is neither.
 */
fun normalizePubkeyHex(input: String): String? {
    val trimmed = input.trim().lowercase()
    if (HEX_PUBKEY.matches(trimmed)) return trimmed
    if (!trimmed.startsWith("npub1")) return null
    return runCatching { trimmed.bechToBytes("npub").toHex() }
        .getOrNull()
        ?.takeIf { HEX_PUBKEY.matches(it) }
}
