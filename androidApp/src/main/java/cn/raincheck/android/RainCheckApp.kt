package cn.raincheck.android

import android.app.Application
import android.util.Log
import cn.raincheck.android.data.AccountStoring
import cn.raincheck.android.data.AutoRenewalScheduling
import cn.raincheck.android.data.AutoRenewalSettingsStoring
import cn.raincheck.android.data.DisclaimerConsent
import cn.raincheck.android.data.EncryptedAccountStore
import cn.raincheck.android.data.FallbackProfile
import cn.raincheck.android.data.FileCheckInHistoryStore
import cn.raincheck.android.data.SharedPreferencesAutoRenewalSettingsStore
import cn.raincheck.android.service.AndroidCredentialRenewalScheduler
import cn.raincheck.core.CheckInHistoryStoring
import cn.raincheck.core.PhoneLoginClient
import cn.raincheck.core.ProtocolProfile
import cn.raincheck.core.RainCheckApi
import cn.raincheck.core.SignInEngine

/**
 * 进程级单例容器：协议配置、HTTP 客户端、手机号验证码登录客户端、Keystore 加密账号仓库与持久化签到历史仓库。
 *
 * 网络客户端随进程存活，Activity 配置变更或切后台时不关闭，
 * 配合 `ViewModel` + `viewModelScope` 保证签到协程稳定执行完并实时回填会话。
 */
class RainCheckApp : Application() {

    private lateinit var consent: DisclaimerConsent
    internal val hasAcceptedDisclaimer get() = consent.accepted
    internal val disclaimerLines get() = consent.lines

    lateinit var profile: ProtocolProfile
        private set
    lateinit var api: RainCheckApi
        private set
    lateinit var phoneLoginClient: PhoneLoginClient
        private set
    lateinit var accountStore: AccountStoring
        private set
    lateinit var historyStore: CheckInHistoryStoring
        private set
    lateinit var autoRenewalSettingsStore: AutoRenewalSettingsStoring
        private set
    lateinit var autoRenewalScheduler: AutoRenewalScheduling
        private set

    /** assets 里的协议配置解析失败、退回内置完整配置时为 true。 */
    var usedFallbackProfile: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        instanceRef = this
        consent = DisclaimerConsent.load(this)
        if (hasAcceptedDisclaimer) {
            startServices()
        } else {
            // 升级前可能已安排后台任务。取消任务但保留用户原来的续期偏好。
            AndroidCredentialRenewalScheduler(this).cancel()
        }
    }

    internal fun acceptDisclaimer() {
        if (hasAcceptedDisclaimer) return
        consent.accept()
        if (hasAcceptedDisclaimer) startServices()
    }

    private fun startServices() {
        accountStore = EncryptedAccountStore(this)
        historyStore = FileCheckInHistoryStore(this)
        autoRenewalSettingsStore = SharedPreferencesAutoRenewalSettingsStore(this)
        autoRenewalScheduler = AndroidCredentialRenewalScheduler(this)
        profile = loadProfile()
        api = RainCheckApi(profile)
        phoneLoginClient = PhoneLoginClient(api)
        autoRenewalScheduler.syncSchedule(autoRenewalSettingsStore.load())
        Log.i(
            TAG,
            "profile=${profile.name} editions=${profile.editions.size} endpoints=${profile.endpoints.size} " +
                "strategies=${profile.strategies.size} fallback=$usedFallbackProfile",
        )
    }

    /** 构造绑定当前进程账号池回填回调的签到引擎（严格保留原有 enabled 状态）。 */
    fun engineWith(log: (String) -> Unit = {}): SignInEngine = SignInEngine(
        api = api,
        profile = profile,
        onAccountUpdated = { updated -> accountStore.updateSessionPreservingEnabled(updated) },
        log = log,
    )

    private fun loadProfile(): ProtocolProfile {
        val parsed = runCatching {
            assets.open(ASSET_PROFILE).bufferedReader().use { it.readText() }
        }.mapCatching { ProtocolProfile.parse(it) }
        return parsed.getOrElse { error ->
            Log.w(TAG, "读取 assets/$ASSET_PROFILE 失败，退回内置完整配置", error)
            usedFallbackProfile = true
            FallbackProfile.build()
        }
    }

    companion object {
        private const val TAG = "RainCheckApp"
        private const val ASSET_PROFILE = "protocol_profile.json"

        private var instanceRef: RainCheckApp? = null

        fun get(): RainCheckApp = requireNotNull(instanceRef) { "RainCheckApp 尚未初始化" }

        fun getOrNull(): RainCheckApp? = instanceRef
    }
}
