package cn.raincheck.android.data

import android.content.Context
import cn.raincheck.core.RenewalPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 凭据自动续期用户偏好（本地持久化）。 */
data class AutoRenewalSettings(
    val enabled: Boolean = true,
    val intervalHours: Int = DEFAULT_INTERVAL_HOURS,
    val lastRunAt: Long? = null,
) {
    val intervalMs: Long
        get() = intervalHours.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS).toLong() * 3_600_000L

    fun toPolicy(includeDisabled: Boolean = false): RenewalPolicy = RenewalPolicy(
        enabled = enabled,
        intervalMs = intervalMs,
        includeDisabled = includeDisabled,
    )

    companion object {
        const val MIN_INTERVAL_HOURS: Int = 1
        const val DEFAULT_INTERVAL_HOURS: Int = 6
        const val MAX_INTERVAL_HOURS: Int = 168
    }
}

/** 自动续期设置仓库抽象（生产使用 SharedPreferences，单测使用内存实现）。 */
interface AutoRenewalSettingsStoring {
    val settingsFlow: StateFlow<AutoRenewalSettings>
    fun load(): AutoRenewalSettings
    fun setEnabled(enabled: Boolean): AutoRenewalSettings
    fun setIntervalHours(hours: Int): AutoRenewalSettings
    fun recordLastRunAt(timestampMs: Long): AutoRenewalSettings
}

/** 后台周期续期调度抽象（生产走 Android JobScheduler，单测走空实现/桩实现）。 */
fun interface AutoRenewalScheduling {
    fun syncSchedule(settings: AutoRenewalSettings)
}

object NoOpAutoRenewalScheduler : AutoRenewalScheduling {
    override fun syncSchedule(settings: AutoRenewalSettings) = Unit
}

class InMemoryAutoRenewalSettingsStore(
    initial: AutoRenewalSettings = AutoRenewalSettings(),
) : AutoRenewalSettingsStoring {
    private val lock = Any()
    private val _settings = MutableStateFlow(initial)
    override val settingsFlow: StateFlow<AutoRenewalSettings> = _settings.asStateFlow()

    override fun load(): AutoRenewalSettings = synchronized(lock) { _settings.value }

    override fun setEnabled(enabled: Boolean): AutoRenewalSettings = synchronized(lock) {
        val next = _settings.value.copy(enabled = enabled)
        _settings.value = next
        next
    }

    override fun setIntervalHours(hours: Int): AutoRenewalSettings = synchronized(lock) {
        val clamped = hours.coerceIn(AutoRenewalSettings.MIN_INTERVAL_HOURS, AutoRenewalSettings.MAX_INTERVAL_HOURS)
        val next = _settings.value.copy(intervalHours = clamped)
        _settings.value = next
        next
    }

    override fun recordLastRunAt(timestampMs: Long): AutoRenewalSettings = synchronized(lock) {
        val current = _settings.value
        val nextTs = maxOf(timestampMs, current.lastRunAt ?: 0L)
        val next = current.copy(lastRunAt = nextTs)
        _settings.value = next
        next
    }
}

class SharedPreferencesAutoRenewalSettingsStore(context: Context) : AutoRenewalSettingsStoring {
    private val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val _settings = MutableStateFlow(readLocked())
    override val settingsFlow: StateFlow<AutoRenewalSettings> = _settings.asStateFlow()

    override fun load(): AutoRenewalSettings = synchronized(lock) {
        val loaded = readLocked()
        _settings.value = loaded
        loaded
    }

    override fun setEnabled(enabled: Boolean): AutoRenewalSettings = synchronized(lock) {
        val next = _settings.value.copy(enabled = enabled)
        writeLocked(next)
        _settings.value = next
        next
    }

    override fun setIntervalHours(hours: Int): AutoRenewalSettings = synchronized(lock) {
        val clamped = hours.coerceIn(AutoRenewalSettings.MIN_INTERVAL_HOURS, AutoRenewalSettings.MAX_INTERVAL_HOURS)
        val next = _settings.value.copy(intervalHours = clamped)
        writeLocked(next)
        _settings.value = next
        next
    }

    override fun recordLastRunAt(timestampMs: Long): AutoRenewalSettings = synchronized(lock) {
        val current = _settings.value
        val nextTs = maxOf(timestampMs, current.lastRunAt ?: 0L)
        val next = current.copy(lastRunAt = nextTs)
        writeLocked(next)
        _settings.value = next
        next
    }

    private fun readLocked(): AutoRenewalSettings {
        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        val intervalHours = prefs.getInt(KEY_INTERVAL_HOURS, AutoRenewalSettings.DEFAULT_INTERVAL_HOURS)
            .coerceIn(AutoRenewalSettings.MIN_INTERVAL_HOURS, AutoRenewalSettings.MAX_INTERVAL_HOURS)
        val rawLastRun = prefs.getLong(KEY_LAST_RUN_AT, -1L)
        return AutoRenewalSettings(
            enabled = enabled,
            intervalHours = intervalHours,
            lastRunAt = rawLastRun.takeIf { it > 0L },
        )
    }

    private fun writeLocked(settings: AutoRenewalSettings) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putInt(KEY_INTERVAL_HOURS, settings.intervalHours)
            .putLong(KEY_LAST_RUN_AT, settings.lastRunAt ?: -1L)
            .apply()
    }

    companion object {
        private const val PREF_NAME = "raincheck.auto_renewal"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_INTERVAL_HOURS = "interval_hours"
        private const val KEY_LAST_RUN_AT = "last_run_at"
    }
}
