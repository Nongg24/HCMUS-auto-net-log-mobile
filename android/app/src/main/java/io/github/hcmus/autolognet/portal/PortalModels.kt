package io.github.hcmus.autolognet.portal

enum class AuthType {
    ANONYMOUS,
    PASSWORD,
}

sealed interface PortalStatus {
    data class Authorized(val userName: String? = null) : PortalStatus
    data class Unauthorized(val authType: AuthType) : PortalStatus
}

data class PortalOrigin(
    val schemeHttps: Boolean,
    val host: String,
    val port: Int,
) {
    fun baseUrl(): String {
        val scheme = if (schemeHttps) "https" else "http"
        val defaultPort = if (schemeHttps) 443 else 80
        return if (port == defaultPort) {
            "$scheme://$host"
        } else {
            "$scheme://$host:$port"
        }
    }

    companion object {
        private val AUTHORITY_DELIMITERS = charArrayOf('/', '?', '#', '"', '\'', ' ', '\t', '\r', '\n', '<', '>')

        fun fromUrl(url: String): PortalOrigin? {
            val trimmed = url.trim()
            val (schemeHttps, rest) = when {
                trimmed.startsWith("https://", ignoreCase = true) -> true to trimmed.substring(8)
                trimmed.startsWith("http://", ignoreCase = true) -> false to trimmed.substring(7)
                else -> return null
            }

            val authorityEnd = rest.indexOfAny(AUTHORITY_DELIMITERS).let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, authorityEnd)
            if (authority.isEmpty()) return null

            val hostPort = authority.substringAfterLast('@')
            if (hostPort.contains('[') || hostPort.contains(']')) return null

            val defaultPort = if (schemeHttps) 443 else 80
            val colonIdx = hostPort.lastIndexOf(':')
            val (host, port) = if (colonIdx >= 0) {
                val h = hostPort.substring(0, colonIdx).trim()
                val p = hostPort.substring(colonIdx + 1).toIntOrNull() ?: return null
                if (p !in 1..65535) return null
                h to p
            } else {
                hostPort.trim() to defaultPort
            }

            if (host.isEmpty() || host.contains('/') || host.contains(':')) return null
            return PortalOrigin(schemeHttps = schemeHttps, host = host, port = port)
        }
    }
}

sealed interface ProbeResult {
    data object Online : ProbeResult
    data class CaptivePortal(val origin: PortalOrigin) : ProbeResult
    data object Unreachable : ProbeResult
}

class PortalException(message: String, cause: Throwable? = null) : Exception(message, cause)

private fun parseIpv4Octets(host: String): IntArray? {
    val parts = host.trim().split('.')
    if (parts.size != 4) return null
    val octets = IntArray(4)
    for (i in 0 until 4) {
        val part = parts[i]
        if (part.isEmpty() || part.any { it !in '0'..'9' }) return null
        val value = part.toIntOrNull() ?: return null
        if (value !in 0..255) return null
        octets[i] = value
    }
    return octets
}

fun isPrivateIpv4(host: String): Boolean {
    val octets = parseIpv4Octets(host) ?: return false
    val a = octets[0]
    val b = octets[1]
    return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
}

fun isCampus10Subnet(host: String): Boolean {
    val octets = parseIpv4Octets(host) ?: return false
    return octets[0] == 10
}

private fun isIgnoredProbeHost(host: String): Boolean {
    val h = host.lowercase()
    return h == "msftconnecttest.com" ||
        h.endsWith(".msftconnecttest.com") ||
        h == "msn.com" ||
        h.endsWith(".msn.com") ||
        h == "microsoft.com" ||
        h.endsWith(".microsoft.com")
}

private val META_TAG_REGEX = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
private val META_REFRESH_EQUIV_REGEX = Regex("http-equiv\\s*=\\s*[\"']?refresh[\"']?", RegexOption.IGNORE_CASE)
private val META_REFRESH_URL_REGEX = Regex("url\\s*=\\s*[\"']?(https?://[^\"'\\s>;]+)", RegexOption.IGNORE_CASE)
private val JS_LOCATION_REGEX = Regex(
    "(?:window\\.|document\\.)?location(?:\\.href)?\\s*(?:=|\\.(?:replace|assign)\\s*\\()\\s*[\"'](https?://[^\"']+)[\"']",
    RegexOption.IGNORE_CASE,
)

fun extractPortalOriginFromRedirect(input: String): PortalOrigin? {
    val trimmed = input.trimStart()
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        PortalOrigin.fromUrl(trimmed)?.let { origin ->
            if (!isIgnoredProbeHost(origin.host)) return origin
        }
        return null
    }

    for (metaMatch in META_TAG_REGEX.findAll(input)) {
        val tag = metaMatch.value
        if (!META_REFRESH_EQUIV_REGEX.containsMatchIn(tag)) continue
        val urlMatch = META_REFRESH_URL_REGEX.find(tag) ?: continue
        val origin = PortalOrigin.fromUrl(urlMatch.groupValues[1])
        if (origin != null && !isIgnoredProbeHost(origin.host)) {
            return origin
        }
    }

    for (jsMatch in JS_LOCATION_REGEX.findAll(input)) {
        val origin = PortalOrigin.fromUrl(jsMatch.groupValues[1])
        if (origin != null && !isIgnoredProbeHost(origin.host)) {
            return origin
        }
    }
    return null
}

fun encodeFormBody(user: String, password: String): String {
    return "user=${percentEncode(user)}&password=${percentEncode(password)}"
}

private fun percentEncode(input: String): String {
    val hex = "0123456789ABCDEF"
    val bytes = input.toByteArray(Charsets.UTF_8)
    val out = StringBuilder(bytes.size * 3)
    for (raw in bytes) {
        val b = raw.toInt() and 0xFF
        val isUnreserved = (b in 'A'.code..'Z'.code) ||
            (b in 'a'.code..'z'.code) ||
            (b in '0'.code..'9'.code) ||
            b == '-'.code || b == '_'.code || b == '.'.code || b == '~'.code
        if (isUnreserved) {
            out.append(b.toChar())
        } else {
            out.append('%')
            out.append(hex[(b ushr 4) and 0x0F])
            out.append(hex[b and 0x0F])
        }
    }
    return out.toString()
}

fun parseStatusJson(json: String): PortalStatus {
    val clientState = extractJsonStringField(json, "clientState")
        ?: throw PortalException("Thiếu trường clientState trong phản hồi portal")

    if (clientState.equals("AUTHORIZED", ignoreCase = true)) {
        val userName = extractJsonStringField(json, "userName")?.takeIf { it.isNotBlank() }
        return PortalStatus.Authorized(userName = userName)
    }

    val authType = when {
        extractJsonStringField(json, "authType").equals("none", ignoreCase = true) -> AuthType.ANONYMOUS
        else -> AuthType.PASSWORD
    }
    return PortalStatus.Unauthorized(authType = authType)
}

/** Minimal RFC-8259 top-level string field extractor safe for pure JVM unit tests. */
internal fun extractJsonStringField(json: String, targetKey: String): String? {
    var i = 0
    while (i < json.length) {
        if (json[i] == '"') {
            val (parsedKey, nextIdx) = parseJsonString(json, i) ?: return null
            i = skipJsonWhitespace(json, nextIdx)
            if (i < json.length && json[i] == ':') {
                val valueIdx = skipJsonWhitespace(json, i + 1)
                if (parsedKey == targetKey) {
                    if (valueIdx < json.length && json[valueIdx] == '"') {
                        return parseJsonString(json, valueIdx)?.first
                    }
                    return null
                }
            }
        } else {
            i++
        }
    }
    return null
}

private fun skipJsonWhitespace(s: String, start: Int): Int {
    var i = start
    while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) {
        i++
    }
    return i
}

private fun parseJsonString(s: String, startQuote: Int): Pair<String, Int>? {
    if (startQuote >= s.length || s[startQuote] != '"') return null
    val out = StringBuilder()
    var i = startQuote + 1
    while (i < s.length) {
        val ch = s[i]
        if (ch == '"') return out.toString() to (i + 1)
        if (ch == '\\') {
            i++
            if (i >= s.length) return null
            when (val esc = s[i]) {
                '"' -> out.append('"')
                '\\' -> out.append('\\')
                '/' -> out.append('/')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                't' -> out.append('\t')
                'u' -> {
                    if (i + 4 >= s.length) return null
                    val code = s.substring(i + 1, i + 5).toIntOrNull(16) ?: return null
                    out.append(code.toChar())
                    i += 4
                }
                else -> out.append(esc)
            }
            i++
        } else {
            out.append(ch)
            i++
        }
    }
    return null
}
