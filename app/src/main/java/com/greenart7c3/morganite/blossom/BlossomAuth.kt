package com.greenart7c3.morganite.blossom

import com.greenart7c3.morganite.toHex
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import com.vitorpamplona.quartz.nip19Bech32.bech32.bechToBytes
import kotlin.io.encoding.Base64

internal object BlossomVerb {
    const val UPLOAD = "upload"
    const val LIST = "list"
    const val DELETE = "delete"
    const val MEDIA = "media"
}

internal const val BLOSSOM_AUTH_KIND = 24242
internal const val AUTH_HEADER_SCHEME = "Nostr "

internal data class BlossomAuthEventData(
    val pubkey: String,
    val createdAt: Long,
    val type: String?,
    val hashes: List<String>,
    val servers: List<String>,
    val expiration: Long?,
)

internal sealed interface BlossomAuthOutcome {
    data object Allowed : BlossomAuthOutcome
    data class Denied(val status: Int, val reason: String) : BlossomAuthOutcome
}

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

internal fun Event.toBlossomAuthData(): BlossomAuthEventData = BlossomAuthEventData(
    pubkey = pubKey,
    createdAt = createdAt,
    type = firstTagValue("t"),
    hashes = tagValues("x"),
    servers = tagValues("server"),
    expiration = firstTagValue("expiration")?.toLongOrNull(),
)

internal fun Event.blossomHashes(): List<String> = tagValues("x")

private fun Event.firstTagValue(name: String): String? = tags.firstOrNull { it.size > 1 && it[0] == name }?.get(1)

private fun Event.tagValues(name: String): List<String> = tags.filter { it.size > 1 && it[0] == name }.map { it[1] }

private val HEX_PUBKEY = Regex("^[0-9a-f]{64}$")

fun normalizePubkeyHex(input: String): String? {
    val trimmed = input.trim().lowercase()
    if (HEX_PUBKEY.matches(trimmed)) return trimmed
    if (!trimmed.startsWith("npub1")) return null
    return runCatching { trimmed.bechToBytes("npub").toHex() }
        .getOrNull()
        ?.takeIf { HEX_PUBKEY.matches(it) }
}
