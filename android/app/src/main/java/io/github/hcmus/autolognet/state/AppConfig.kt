package io.github.hcmus.autolognet.state

import io.github.hcmus.autolognet.portal.PortalOrigin

private const val MAX_PORTAL_CACHE_ENTRIES = 16
private const val MAX_TRUSTED_ORIGIN_ENTRIES = 16

data class AppConfig(
    val autoLogin: Boolean = true,
    val startOnBoot: Boolean = true,
    val termsAccepted: Boolean = false,
    val showLoginAlerts: Boolean = true,
    val portalCache: List<String> = emptyList(),
    val trustedPasswordOrigins: Set<String> = emptySet(),
) {
    fun withCachedPortal(originUrl: String): AppConfig {
        val raw = originUrl.trim()
        if (raw.isEmpty()) return this
        val clean = PortalOrigin.fromUrl(raw)?.baseUrl() ?: raw
        val filtered = portalCache.filterNot { it.equals(clean, ignoreCase = true) }
        val updated = (listOf(clean) + filtered).take(MAX_PORTAL_CACHE_ENTRIES)
        return copy(portalCache = updated)
    }

    fun withTrustedPasswordOrigin(originUrl: String): AppConfig {
        val clean = originUrl.trim()
        if (clean.isEmpty()) return this
        val normalized = clean.lowercase()
        if (trustedPasswordOrigins.any { it.equals(normalized, ignoreCase = true) }) {
            return this
        }
        val next = (trustedPasswordOrigins + normalized).toList().takeLast(MAX_TRUSTED_ORIGIN_ENTRIES).toSet()
        return copy(trustedPasswordOrigins = next)
    }

    fun isTrustedPasswordOrigin(originUrl: String): Boolean {
        val clean = originUrl.trim()
        return clean.isNotEmpty() && trustedPasswordOrigins.any { it.equals(clean, ignoreCase = true) }
    }
}

data class Credentials(
    val username: String = "",
    val password: String = "",
)

fun credentialsFingerprint(creds: Credentials): Long {
    var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325UL
    val prime = 0x100000001b3L
    for (b in creds.username.trim().toByteArray(Charsets.UTF_8)) {
        hash = (hash xor (b.toLong() and 0xFFL)) * prime
    }
    hash = (hash xor 0xFFL) * prime
    for (b in creds.password.toByteArray(Charsets.UTF_8)) {
        hash = (hash xor (b.toLong() and 0xFFL)) * prime
    }
    return hash
}
