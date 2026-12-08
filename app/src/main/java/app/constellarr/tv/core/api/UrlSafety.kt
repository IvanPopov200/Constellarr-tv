package app.constellarr.tv.core.api

import app.constellarr.tv.core.session.SavedConnection
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import kotlinx.serialization.Serializable

data class PairingLink(
    val serverUrl: String,
    val code: String,
)

@Serializable
private data class SetupPayload(
    val version: Int? = null,
    val serverURL: String? = null,
    val token: String? = null,
)

private data class ParsedAuthority(
    val scheme: String,
    val host: String,
    val v6: String?,
    val name: String?,
    val port: String?,
    val rest: String,
)

// ASCII-only host, IPv4, or bracketed IPv6 without a zone id (which Android's HTTP stack refuses).
private val AUTHORITY_REGEX = Regex(
    "^(https?)://(?:\\[([\\da-fA-F:.]+)]|([A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*\\.?))(?::(\\d{1,5}))?(?=[/?#]|$)(.*)$",
    RegexOption.IGNORE_CASE,
)

private val REST_PATH_REGEX = Regex("^(/[^?#\\s]*)?$")
private val OCTET = "(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)"
private val IPV4_REGEX = Regex("^$OCTET\\.$OCTET\\.$OCTET\\.$OCTET$")
private val IPV6_QUAD_REGEX = Regex("^(.*:)(\\d+\\.[\\d.]+)$")
private val IPV6_GROUP_REGEX = Regex("^[\\da-fA-F]{1,4}$")
private val HEX_LITERAL_REGEX = Regex("^0x[\\da-f]+$")

private fun isUnreservedAscii(code: Int): Boolean =
    (code in 'A'.code..'Z'.code) ||
        (code in 'a'.code..'z'.code) ||
        (code in '0'.code..'9'.code) ||
        code == '-'.code ||
        code == '.'.code ||
        code == '_'.code ||
        code == '~'.code

private fun isPathUnescapedAscii(code: Int): Boolean =
    isUnreservedAscii(code) ||
        code == '!'.code ||
        code == '$'.code ||
        code == '&'.code ||
        code == '\''.code ||
        code == '('.code ||
        code == ')'.code ||
        code == '*'.code ||
        code == '+'.code ||
        code == ','.code ||
        code == ';'.code ||
        code == '='.code ||
        code == ':'.code ||
        code == '@'.code

private fun hexDigit(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> -1
}

internal fun decodePercentUtf8(input: String): String {
    val out = ByteArrayOutputStream(input.length)
    var i = 0
    while (i < input.length) {
        val ch = input[i]
        if (ch == '%') {
            if (i + 2 >= input.length) throw IllegalArgumentException("Incomplete percent escape")
            val hi = hexDigit(input[i + 1])
            val lo = hexDigit(input[i + 2])
            if (hi < 0 || lo < 0) throw IllegalArgumentException("Invalid percent escape")
            out.write((hi shl 4) or lo)
            i += 3
        } else {
            val cp: Int
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 >= input.length || !Character.isLowSurrogate(input[i + 1])) {
                    throw IllegalArgumentException("Unpaired surrogate")
                }
                cp = Character.toCodePoint(ch, input[i + 1])
                i += 2
            } else if (Character.isLowSurrogate(ch)) {
                throw IllegalArgumentException("Unpaired surrogate")
            } else {
                cp = ch.code
                i += 1
            }
            val bytes = String(Character.toChars(cp)).toByteArray(StandardCharsets.UTF_8)
            out.write(bytes)
        }
    }
    val decoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
}

private fun canonicalizeSegment(segment: String): String {
    val decoded = decodePercentUtf8(segment)
    if (decoded.isEmpty() || decoded == "." || decoded == "..") {
        throw IllegalArgumentException("Invalid path segment")
    }
    for (c in decoded) {
        if (c == '/' || c == '\\' || c.code <= 0x1f || c.code == 0x7f) {
            throw IllegalArgumentException("Disallowed path character")
        }
    }
    val sb = StringBuilder(segment.length)
    var i = 0
    while (i < segment.length) {
        val ch = segment[i]
        if (ch == '%') {
            val hi = hexDigit(segment[i + 1])
            val lo = hexDigit(segment[i + 2])
            val byteVal = (hi shl 4) or lo
            // RFC 3986 §6.2.2: decode unreserved escapes; keep reserved/non-ASCII escapes uppercase.
            if (isUnreservedAscii(byteVal)) {
                sb.append(byteVal.toChar())
            } else {
                sb.append('%')
                sb.append(segment[i + 1].uppercaseChar())
                sb.append(segment[i + 2].uppercaseChar())
            }
            i += 3
        } else {
            val cp: Int
            if (Character.isHighSurrogate(ch)) {
                cp = Character.toCodePoint(ch, segment[i + 1])
                i += 2
            } else {
                cp = ch.code
                i += 1
            }
            if (cp < 0x80 && isPathUnescapedAscii(cp)) {
                sb.append(cp.toChar())
            } else {
                val utf8 = String(Character.toChars(cp)).toByteArray(StandardCharsets.UTF_8)
                for (b in utf8) {
                    val u = b.toInt() and 0xff
                    sb.append('%')
                    sb.append("0123456789ABCDEF"[u ushr 4])
                    sb.append("0123456789ABCDEF"[u and 0x0f])
                }
            }
        }
    }
    return sb.toString()
}

private fun canonicalPath(path: String): String? {
    if (path.isEmpty()) return ""
    return try {
        val segments = path.substring(1).split('/')
        buildString {
            for (segment in segments) {
                append('/')
                append(canonicalizeSegment(segment))
            }
        }
    } catch (_: Exception) {
        null
    }
}

private fun ipv6Groups(text: String): IntArray? {
    val quadMatch = IPV6_QUAD_REGEX.matchEntire(text)
    val expandedText = if (quadMatch != null) {
        val v4Match = IPV4_REGEX.matchEntire(quadMatch.groupValues[2]) ?: return null
        val a = v4Match.groupValues[1].toInt()
        val b = v4Match.groupValues[2].toInt()
        val c = v4Match.groupValues[3].toInt()
        val d = v4Match.groupValues[4].toInt()
        "${quadMatch.groupValues[1]}${((a shl 8) or b).toString(16)}:${((c shl 8) or d).toString(16)}"
    } else {
        text
    }

    val halves = expandedText.split("::")
    if (halves.size > 2) return null
    val head = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
    val tail = if (halves.size == 2) {
        if (halves[1].isEmpty()) emptyList() else halves[1].split(':')
    } else {
        null
    }

    val missing = 8 - head.size - (tail?.size ?: 0)
    if (tail != null) {
        if (missing < 1) return null
    } else {
        if (missing != 0) return null
    }

    val rawGroups = ArrayList<String>(8)
    rawGroups.addAll(head)
    if (tail != null) {
        repeat(missing) { rawGroups.add("0") }
        rawGroups.addAll(tail)
    }

    val result = IntArray(8)
    for (idx in 0 until 8) {
        val group = rawGroups[idx]
        if (!IPV6_GROUP_REGEX.matches(group)) return null
        result[idx] = group.toInt(16)
    }
    return result
}

private fun parseAuthority(url: String): ParsedAuthority? {
    val match = AUTHORITY_REGEX.matchEntire(url) ?: return null
    val scheme = match.groupValues[1].lowercase()
    val v6 = match.groupValues[2].ifEmpty { null }
    val name = match.groupValues[3].ifEmpty { null }
    val port = match.groupValues[4].ifEmpty { null }
    val rest = match.groupValues[5]

    if (v6 != null && ipv6Groups(v6) == null) return null
    if (port != null) {
        val portNum = port.toIntOrNull() ?: return null
        if (portNum !in 1..65535) return null
    }

    val host = if (v6 != null) "[${v6.lowercase()}]" else name!!.lowercase()
    return ParsedAuthority(
        scheme = scheme,
        host = host,
        v6 = v6?.lowercase(),
        name = name?.lowercase(),
        port = port,
        rest = rest,
    )
}

fun normalizeServerUrl(input: String): Result<String> {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) {
        return Result.failure(IllegalArgumentException("Enter the address of your Constellarr server."))
    }
    val parsed = parseAuthority(trimmed)
    if (parsed == null || !REST_PATH_REGEX.matches(parsed.rest)) {
        return Result.failure(IllegalArgumentException("Enter a full address, for example http://192.168.1.10:8080."))
    }
    val path = canonicalPath(parsed.rest.trimEnd('/'))
        ?: return Result.failure(
            IllegalArgumentException("Use the address with a plain base path, such as /constellarr, without . or .. parts or encoded separators like %2F."),
        )
    val portPart = parsed.port?.let { ":$it" }.orEmpty()
    return Result.success("${parsed.scheme}://${parsed.host}$portPart$path")
}

private fun isPrivateV4(a: Int, b: Int): Boolean =
    a == 10 ||
        a == 127 ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 100 && b in 64..127)

private fun isPrivateHost(parsed: ParsedAuthority): Boolean {
    val v6 = parsed.v6
    if (v6 != null) {
        val g = ipv6Groups(v6) ?: return false
        val zeros = { count: Int -> (0 until count).all { g[it] == 0 } }
        if (zeros(5) && g[5] == 0xffff) {
            return isPrivateV4(g[6] ushr 8, g[6] and 0xff)
        }
        return (zeros(7) && g[7] == 1) ||
            (g[0] and 0xfe00) == 0xfc00 ||
            (g[0] and 0xffc0) == 0xfe80
    }
    val host = parsed.name!!.removeSuffix(".")
    val v4Match = IPV4_REGEX.matchEntire(host)
    if (v4Match != null) {
        return isPrivateV4(v4Match.groupValues[1].toInt(), v4Match.groupValues[2].toInt())
    }
    if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".ts.net")) {
        return true
    }
    // Single-label local/Docker hostnames (e.g. "jellyfin", "nas"), excluding numeric/hex IP literals.
    return !host.contains('.') &&
        host.isNotEmpty() &&
        !host.all { it.isDigit() } &&
        !HEX_LITERAL_REGEX.matches(host)
}

fun sendsInTheClear(serverUrl: String): Boolean {
    if (!serverUrl.startsWith("http:", ignoreCase = true)) return false
    val parsed = parseAuthority(serverUrl) ?: return true
    return !isPrivateHost(parsed)
}

fun normalizePairingCode(raw: String): String =
    raw.replace(Regex("[\\s-]"), "").uppercase()

fun parseSetupText(raw: String): Result<SavedConnection> {
    val payload = try {
        ApiJson.decodeFromString(SetupPayload.serializer(), raw)
    } catch (_: Exception) {
        return Result.failure(
            IllegalArgumentException("That is not a Constellarr connection. Copy setup from the web app and paste it again."),
        )
    }
    val serverUrl = payload.serverURL
    val token = payload.token
    if (payload.version != 1 || serverUrl.isNullOrBlank() || token.isNullOrBlank()) {
        return Result.failure(
            IllegalArgumentException("That connection is from a version of Constellarr this app does not understand."),
        )
    }
    return normalizeServerUrl(serverUrl).map { normalized ->
        SavedConnection(serverUrl = normalized, token = token, minted = false)
    }
}

fun parsePastedToken(raw: String, fallbackServerUrl: String): Result<SavedConnection> {
    val text = raw.trim()
    if (text.isEmpty()) {
        return Result.failure(IllegalArgumentException("Enter an API token or paste setup text."))
    }
    if (!text.startsWith('{')) {
        return normalizeServerUrl(fallbackServerUrl).map { normalized ->
            SavedConnection(serverUrl = normalized, token = text, minted = false)
        }
    }
    val parsed = parseSetupText(text).getOrElse { return Result.failure(it) }
    if (fallbackServerUrl.isBlank()) return Result.success(parsed)
    val confirmed = normalizeServerUrl(fallbackServerUrl).getOrElse { return Result.failure(it) }
    if (parsed.serverUrl != confirmed) {
        return Result.failure(
            IllegalArgumentException(
                "This setup text is for ${parsed.serverUrl}. Change the server to that address first, or copy setup for $confirmed.",
            ),
        )
    }
    return Result.success(parsed)
}

fun parsePairingLink(server: String?, code: String?): Result<PairingLink>? {
    if (server == null && code == null) return null
    val normalizedServer = server?.let { normalizeServerUrl(it).getOrNull() }
    val normalizedCode = code?.let { normalizePairingCode(it) }.orEmpty()
    if (normalizedServer == null || normalizedCode.isEmpty()) {
        return Result.failure(
            IllegalArgumentException("This link is not a complete Connect a phone link. Show the code again in the web app, or enter the address below."),
        )
    }
    return Result.success(PairingLink(serverUrl = normalizedServer, code = normalizedCode))
}

fun deviceDisplayName(name: String?): String {
    val trimmed = name?.trim()?.take(64).orEmpty()
    return trimmed.ifEmpty { "Android TV" }
}
