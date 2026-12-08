package cn.raincheck.core

/**
 * 凭据与站点输入的智能清洗与脱敏工具（支持直接粘贴完整请求头、Cookie 串或完整 URL，与 iOS `CredentialSanitizer` 100% 对齐）。
 */
object CredentialSanitizer {
    private val cookieAttributeNames: Set<String> = setOf(
        "path", "domain", "expires", "max-age", "samesite", "httponly", "secure", "priority", "partitioned",
    )

    private val whitespaceRun = Regex("""\s+""")
    private val bearerRedactRegex = Regex(
        """\bBearer\s+[A-Za-z0-9._~+/=-]+""",
        RegexOption.IGNORE_CASE,
    )
    private val kvSecretRedactRegex = Regex(
        """\b(sessionid|sid|csrftoken|csrf_token|set-auth|authorization|cookie)\s*[:=]\s*(?!\[REDACTED\])[^;\s,"'\}\]]+""",
        RegexOption.IGNORE_CASE,
    )
    private val jsonSecretRedactRegex = Regex(
        """"(bearer|sessionId|sessionid|csrfToken|csrftoken|lessonToken|access_token|refresh_token)"\s*:\s*"[^"]*"""",
        RegexOption.IGNORE_CASE,
    )
    private val urlSecretRedactRegex = Regex(
        """([?&])(token|bearer|sessionid|sid|csrftoken|csrf_token|authorization|auth|cookie)=(?!\[REDACTED\])([^&#"'\s,\}\];\\]*)""",
        RegexOption.IGNORE_CASE,
    )

    private fun String.trimQuoteAndSpace(): String =
        trim { it.isWhitespace() || it == '"' || it == '\'' || it == '`' }

    fun cleanBearer(raw: String): String? {
        var working = raw
            .replace("\r", "")
            .replace("\n", " ")
            .trimQuoteAndSpace()
        if (working.isEmpty()) return null

        for (prefix in listOf("authorization:", "set-auth:")) {
            if (working.lowercase().startsWith(prefix)) {
                working = working.drop(prefix.length).trimQuoteAndSpace()
            }
        }

        while (working.lowercase().startsWith("bearer ")) {
            working = working.drop("bearer ".length).trimQuoteAndSpace()
        }

        if (working.equals("bearer", ignoreCase = true)) {
            return null
        }

        working = working.trimQuoteAndSpace()
        return working.takeIf { it.isNotEmpty() }
    }

    /**
     * 将逗号拼接的多条 `Set-Cookie` 响应头按真实 Cookie 边界拆分：
     * 仅在引号外遇到 `,` 且其后紧跟非属性名的 `<cookie-name>=` 时切分，
     * 绝不破坏 `expires=Tue, 23-Nov-2027 11:52:14 GMT` 等日期中的逗号。
     */
    fun splitSetCookieHeader(raw: String): List<String> {
        val count = raw.length
        val entries = mutableListOf<String>()
        var segmentStart = 0
        var inQuotes = false
        var index = 0

        while (index < count) {
            val ch = raw[index]
            if (ch == '"') {
                inQuotes = !inQuotes
                index++
                continue
            }
            if (ch == ',' && !inQuotes && isCookieBoundary(raw, index + 1)) {
                val piece = raw.substring(segmentStart, index).trim()
                if (piece.isNotEmpty()) {
                    entries.add(piece)
                }
                segmentStart = index + 1
            }
            index++
        }

        if (segmentStart <= count) {
            val tail = raw.substring(segmentStart, count).trim()
            if (tail.isNotEmpty()) {
                entries.add(tail)
            }
        }
        return entries
    }

    private fun isCookieBoundary(raw: String, afterCommaIndex: Int): Boolean {
        var cursor = afterCommaIndex
        val count = raw.length
        while (cursor < count && (raw[cursor] == ' ' || raw[cursor] == '\t')) {
            cursor++
        }
        val tokenStart = cursor
        while (cursor < count) {
            val ch = raw[cursor]
            if (ch == '=') {
                if (cursor <= tokenStart) return false
                val token = raw.substring(tokenStart, cursor).lowercase()
                return token !in cookieAttributeNames
            }
            if (!isCookieNameChar(ch)) {
                return false
            }
            cursor++
        }
        return false
    }

    private fun isCookieNameChar(ch: Char): Boolean {
        val value = ch.code
        if (value <= 0x20 || value >= 0x7F) return false
        return when (ch) {
            '(', ')', '<', '>', '@', ',', ';', ':', '\\', '"', '/', '[', ']', '?', '=', '{', '}' -> false
            else -> true
        }
    }

    private fun isExpiredCookieEntry(segments: List<String>): Boolean {
        for (segment in segments.drop(1)) {
            val eqIdx = segment.indexOf('=')
            if (eqIdx < 0) continue
            val attrName = segment.substring(0, eqIdx).trim().lowercase()
            val attrVal = segment.substring(eqIdx + 1).trimQuoteAndSpace()
            if (attrName == "max-age") {
                val seconds = attrVal.toLongOrNull()
                if (seconds != null && seconds <= 0L) return true
            }
            if (attrName == "expires" && (attrVal.contains("1970") || attrVal.contains("1969"))) {
                return true
            }
        }
        return false
    }

    /**
     * 从原始 Cookie 字符串、`Cookie:` / `Set-Cookie:` 响应头或单个值中提取目标 Cookie。
     *
     * @param allowBareValue 是否允许无 `=` 的纯单值回退；解析 HTTP `Set-Cookie` 或跨字段提取 `csrftoken` 时
     * 必须传 `false`，仅直接单字段手工输入允许传 `true`。任何不匹配的 `other=val` 键值对均绝不返回。
     */
    fun cleanCookieValue(raw: String, key: String, allowBareValue: Boolean = true): String? {
        val normalizedNewlines = raw
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .trim()
        if (normalizedNewlines.isEmpty()) return null

        var hadCookieHeaderPrefix = false
        val cookieEntries = mutableListOf<String>()
        for (rawLine in normalizedNewlines.split('\n')) {
            var line = rawLine.trim()
            if (line.isEmpty()) continue
            for (prefix in listOf("set-cookie:", "cookie:")) {
                if (line.lowercase().startsWith(prefix)) {
                    hadCookieHeaderPrefix = true
                    line = line.drop(prefix.length).trim()
                }
            }
            if (line.isNotEmpty()) {
                cookieEntries.addAll(splitSetCookieHeader(line))
            }
        }
        if (cookieEntries.isEmpty()) return null

        val targetKeys = if (key.equals("sessionid", ignoreCase = true)) {
            listOf(key.lowercase(), "sid")
        } else {
            listOf(key.lowercase())
        }

        val entrySegments = cookieEntries.map { entry ->
            entry.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        }

        for (candidateKey in targetKeys) {
            for (segments in entrySegments) {
                if (isExpiredCookieEntry(segments)) continue
                for (segment in segments) {
                    val eqIdx = segment.indexOf('=')
                    if (eqIdx < 0) continue
                    val lowerName = segment.substring(0, eqIdx).trim().lowercase()
                    if (lowerName in cookieAttributeNames) continue
                    if (lowerName == candidateKey) {
                        val value = segment.substring(eqIdx + 1).trimQuoteAndSpace()
                        if (value.isEmpty() || value.equals("deleted", ignoreCase = true)) {
                            continue
                        }
                        return value
                    }
                }
            }
        }

        if (!allowBareValue) return null

        val allSegments = entrySegments.flatten()
        if (hadCookieHeaderPrefix || cookieEntries.size != 1 || allSegments.size != 1) {
            return null
        }
        val only = allSegments.first()
        if (only.contains('=')) return null

        val cleaned = only.trimQuoteAndSpace()
        if (cleaned.isEmpty() ||
            cleaned.equals("deleted", ignoreCase = true) ||
            cleaned.lowercase() in cookieAttributeNames
        ) {
            return null
        }
        return cleaned
    }

    /** 清洗站点/域名输入，返回 `(host, scheme)`；无显式合法协议时 `scheme` 为 `null`。 */
    fun cleanHost(raw: String): Pair<String, String?> {
        val trimmed = raw.trimQuoteAndSpace()
        if (trimmed.isEmpty()) return "" to null

        var detectedScheme: String? = null
        var remainder = trimmed

        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx >= 0) {
            val candidateScheme = trimmed.substring(0, schemeIdx).trim().lowercase()
            if (candidateScheme.isNotEmpty() &&
                candidateScheme.all { it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '-' || it == '.' }
            ) {
                detectedScheme = candidateScheme
            }
            remainder = trimmed.substring(schemeIdx + 3)
        }

        val cutIdx = remainder.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (cutIdx >= 0) {
            remainder = remainder.substring(0, cutIdx)
        }
        val atIdx = remainder.lastIndexOf('@')
        if (atIdx >= 0) {
            remainder = remainder.substring(atIdx + 1)
        }

        val cleanedHost = remainder.trimQuoteAndSpace().lowercase()
        return cleanedHost to detectedScheme
    }

    /** 脱敏诊断文本片段：折叠空白、替换潜在凭据与 Cookie 值、并限制最大字符数。 */
    fun sanitizeDiagnosticSnippet(raw: String, maxLength: Int = 200): String? {
        val collapsed = raw
            .replace("\r\n", " ")
            .replace("\n", " ")
            .replace("\r", " ")
            .replace("\t", " ")
            .trim()
            .split(whitespaceRun)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (collapsed.isEmpty()) return null

        var sanitized = bearerRedactRegex.replace(collapsed, "Bearer [REDACTED]")
        sanitized = urlSecretRedactRegex.replace(sanitized) { m -> "${m.groupValues[1]}${m.groupValues[2]}=[REDACTED]" }
        sanitized = kvSecretRedactRegex.replace(sanitized) { m -> "${m.groupValues[1]}=[REDACTED]" }
        sanitized = jsonSecretRedactRegex.replace(sanitized) { m -> "\"${m.groupValues[1]}\":\"[REDACTED]\"" }

        val trimmed = sanitized.trim()
        if (trimmed.isEmpty()) return null
        val safeMax = maxOf(16, maxLength)
        return if (trimmed.length <= safeMax) {
            trimmed
        } else {
            trimmed.take(safeMax - 1) + "…"
        }
    }

    /** 脱敏 URL 中的敏感查询参数（如 `token` / `sessionid` / `csrftoken` / `auth`），保留常规排障路径与参数。 */
    fun sanitizeDiagnosticURL(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        return urlSecretRedactRegex.replace(trimmed) { m -> "${m.groupValues[1]}${m.groupValues[2]}=[REDACTED]" }
    }
}
