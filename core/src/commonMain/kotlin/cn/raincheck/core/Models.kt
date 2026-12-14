package cn.raincheck.core

import kotlinx.serialization.Serializable

/** 雨课堂校区/站点。host 不带 scheme，可带端口号。 */
@Serializable
data class Edition(
    val id: String,
    val label: String,
    val host: String,
    val scheme: String = "https",
) {
    val baseUrl: String get() = "$scheme://$host"

    val shortLabel: String
        get() = when (id.lowercase()) {
            "www" -> "雨课堂"
            "pro" -> "雨课堂 Pro"
            "tsinghua" -> "荷塘雨课堂"
            "changjiang" -> "长江雨课堂"
            "huanghe" -> "黄河雨课堂"
            "xuetangx" -> "学堂在线"
            "mock" -> "本地演练"
            else -> {
                val parenIdx = label.indexOf('（')
                if (parenIdx > 0) {
                    label.substring(0, parenIdx).trim().ifEmpty { label }
                } else {
                    label
                }
            }
        }

    companion object {
        val WWW = Edition("www", "雨课堂", "www.yuketang.cn")
        val PRO = Edition("pro", "雨课堂 Pro（荷塘/专业版）", "pro.yuketang.cn")
        val TSINGHUA = Edition("tsinghua", "荷塘雨课堂", "pro.yuketang.cn")
        val CHANGJIANG = Edition("changjiang", "长江雨课堂", "changjiang.yuketang.cn")
        val HUANGHE = Edition("huanghe", "黄河雨课堂", "huanghe.yuketang.cn")
        val XUETANGX = Edition("xuetangx", "学堂在线", "www.xuetangx.com")
        val MOCK = Edition("mock", "本地演练环境", "127.0.0.1:8787", "http")

        val presets: List<Edition> = listOf(WWW, PRO, TSINGHUA, CHANGJIANG, HUANGHE, XUETANGX, MOCK)

        fun fromHost(host: String, scheme: String? = null): Edition {
            val normalizedHost = host.trim()
            val effectiveScheme = scheme?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val matched = presets.firstOrNull { it.host.equals(normalizedHost, ignoreCase = true) }
            if (matched != null) {
                return if (effectiveScheme != null && !effectiveScheme.equals(matched.scheme, ignoreCase = true)) {
                    matched.copy(scheme = effectiveScheme)
                } else {
                    matched
                }
            }
            return Edition(
                id = normalizedHost,
                label = normalizedHost,
                host = normalizedHost,
                scheme = effectiveScheme ?: "https",
            )
        }
    }
}

/**
 * 一个账号。
 *
 * 会话有两种独立载体，任选其一可用即可：
 *  - [bearer]：App / 桌面端 `Authorization: Bearer <token>`
 *  - [sessionId] + [csrfToken]：网页端 Cookie
 */
@Serializable
data class Account(
    val id: String,
    val label: String,
    val host: String = "www.yuketang.cn",
    val scheme: String = "https",
    val bearer: String? = null,
    val sessionId: String? = null,
    val csrfToken: String? = null,
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
    val lastOkAt: Long? = null,
    val lastRenewedAt: Long? = null,
    val credentialExpiresAt: Long? = null,
    val lastRenewalError: String? = null,
    val userId: String? = null,
    val note: String = "",
) {
    val edition: Edition get() = Edition.fromHost(host, scheme)

    val hasCredential: Boolean
        get() = !bearer.isNullOrBlank() || !sessionId.isNullOrBlank()

    /** 最近一次确认凭据有效的时刻（取 `lastRenewedAt` 与 `lastOkAt` 的较大值）。 */
    val effectiveLastAliveAt: Long?
        get() = when {
            lastRenewedAt != null && lastOkAt != null -> maxOf(lastRenewedAt, lastOkAt)
            else -> lastRenewedAt ?: lastOkAt
        }

    /** 最近一次续期/校验是否明确判定凭据失效，需要重新登录。 */
    val isAuthInvalidated: Boolean
        get() = !lastRenewalError.isNullOrBlank()

    val authKindLabel: String
        get() {
            val hasBearer = !bearer.isNullOrBlank()
            val hasSession = !sessionId.isNullOrBlank()
            return when {
                hasBearer && hasSession -> "Bearer + Cookie"
                hasBearer -> "Bearer Token"
                hasSession -> "Cookie 会话"
                else -> "未配置"
            }
        }

    /** 返回脱敏后的凭据展示串；短凭据全量遮蔽，避免前缀泄露过多熵。 */
    fun maskedCredential(): String {
        val raw = bearer?.takeIf { it.isNotBlank() } ?: sessionId.orEmpty()
        if (raw.isEmpty()) return "未配置"
        return when {
            raw.length <= 12 -> "****"
            raw.length <= 20 -> raw.take(2) + "…" + raw.takeLast(2)
            else -> raw.take(4) + "…" + raw.takeLast(3)
        }
    }

    companion object {
        /** 判断标签是否为空或自动生成的占位名（校验通过时可安全升级为服务端真实用户名）。 */
        fun isPlaceholderLabel(label: String): Boolean {
            val trimmed = label.trim()
            return trimmed.isEmpty() ||
                trimmed.startsWith("雨课堂用户(") ||
                trimmed.startsWith("账号 ")
        }
    }
}

/** 二维码类型。 */
@Serializable
enum class TicketKind {
    /** 老师端动态签到码：带 c/t/s 参数，几秒一轮换。 */
    DYNAMIC_CHECKIN,

    /** 静态签到码 / 课堂链接 / 课堂号：只带 lessonId。 */
    LESSON_ONLY,

    /** 登录二维码（pre-info 返回的 qrContent 或微信 qrconnect）。 */
    LOGIN,

    /** 无法识别的文本。 */
    UNKNOWN;

    val displayTitle: String
        get() = when (this) {
            DYNAMIC_CHECKIN -> "动态签到码"
            LESSON_ONLY -> "课堂签到"
            LOGIN -> "登录二维码"
            UNKNOWN -> "未识别内容"
        }
}

/** 解析后的二维码。 */
@Serializable
data class QrTicket(
    val raw: String,
    val kind: TicketKind,
    val url: String? = null,
    val host: String? = null,
    val params: Map<String, String> = emptyMap(),
    val lessonId: String? = null,
    val classroomId: String? = null,
    val checkinId: String? = null,
) {
    val dynamicCode: String? get() = params["c"]
    val timestamp: String? get() = params["t"]
    val signature: String? get() = params["s"]
    val version: String? get() = params["v"]

    /** 解析动态码时间戳 `t`（自动兼容 10 位秒级与 13 位毫秒级时间戳）。 */
    val issuedAtEpochSeconds: Double?
        get() {
            val rawTimestamp = timestamp?.trim() ?: return null
            val numeric = rawTimestamp.toDoubleOrNull() ?: return null
            if (!numeric.isFinite() || numeric <= 0.0) return null
            return if (numeric > 10_000_000_000.0) numeric / 1000.0 else numeric
        }

    /** 生成给 UI 看的一行摘要。 */
    fun summary(): String = when (kind) {
        TicketKind.DYNAMIC_CHECKIN -> "动态码 c=${dynamicCode.orEmpty().take(8)}… t=$timestamp"
        TicketKind.LESSON_ONLY -> "课堂 lessonId=${lessonId ?: "?"}"
        TicketKind.LOGIN -> "登录二维码"
        TicketKind.UNKNOWN -> "未识别: ${raw.take(40)}"
    }
}

/**
 * 账号存储抽象（Android 用 Keystore 加密存储、iOS 用 Keychain、CLI 用原子锁保护的 JSON 文件）。
 *
 * **线程安全契约**：[SignInEngine.signInAll] 可能在多协程环境下触发会话回填（尽管引擎内部已串行化
 * `onAccountUpdated`），UI 或 CLI 也可能并发读写；生产实现应保证 [load] / [save] / [upsert] / [remove]
 * 具备原子性与互斥保护，避免读-改-写丢更新或损坏落盘文件。
 */
interface AccountRepository {
    fun load(): List<Account>
    fun save(accounts: List<Account>)

    fun upsert(account: Account) {
        val list = load().toMutableList()
        val index = list.indexOfFirst { it.id == account.id }
        if (index >= 0) list[index] = account else list.add(account)
        save(list)
    }

    fun remove(id: String) {
        save(load().filterNot { it.id == id })
    }
}

/** 仅用于单测或纯内存演练的账号仓库。 */
class InMemoryAccountRepository(initial: List<Account> = emptyList()) : AccountRepository {
    private var accounts: List<Account> = initial.toList()
    override fun load(): List<Account> = accounts
    override fun save(accounts: List<Account>) {
        this.accounts = accounts.toList()
    }
}

/** 平台时间（毫秒），避免引入 kotlinx-datetime。 */
expect fun nowMillis(): Long

/** 生成账号 id。 */
expect fun randomId(): String
