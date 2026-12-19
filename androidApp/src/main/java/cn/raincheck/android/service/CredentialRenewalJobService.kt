package cn.raincheck.android.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import cn.raincheck.android.RainCheckApp
import cn.raincheck.android.data.AutoRenewalScheduling
import cn.raincheck.android.data.AutoRenewalSettings
import cn.raincheck.core.CredentialRenewalService
import cn.raincheck.core.nowMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 基于系统原生 [JobScheduler] 的后台凭据自动续期调度器（零第三方依赖，仅在联网时唤醒）。
 */
class AndroidCredentialRenewalScheduler(context: Context) : AutoRenewalScheduling {
    private val appContext = context.applicationContext

    fun cancel() {
        appContext.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
    }

    override fun syncSchedule(settings: AutoRenewalSettings) {
        if (!settings.enabled) {
            cancel()
            Log.i(TAG, "已关闭并取消后台凭据自动续期任务")
            return
        }
        val scheduler = appContext.getSystemService(JobScheduler::class.java) ?: return

        // JobInfo 最小周期为 15 分钟；为避免错过窗口，后台巡检周期取保活间隔的一半并限幅在 [30m, 12h]
        val minPeriod = JobInfo.getMinPeriodMillis().coerceAtLeast(30L * 60L * 1_000L)
        val periodMs = (settings.intervalMs / 2L).coerceIn(minPeriod, 12L * 60L * 60L * 1_000L)

        val builder = JobInfo.Builder(
            JOB_ID,
            ComponentName(appContext, CredentialRenewalJobService::class.java),
        )
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setRequiresBatteryNotLow(true)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val flexMs = (periodMs / 4L).coerceAtLeast(JobInfo.getMinFlexMillis())
            builder.setPeriodic(periodMs, flexMs)
        } else {
            builder.setPeriodic(periodMs)
        }

        val result = runCatching { scheduler.schedule(builder.build()) }.getOrDefault(JobScheduler.RESULT_FAILURE)
        Log.i(TAG, "后台凭据自动续期任务调度 result=$result periodMs=$periodMs intervalHours=${settings.intervalHours}")
    }

    companion object {
        private const val TAG = "CredentialRenewalSched"
        const val JOB_ID: Int = 10_042
    }
}

/**
 * 后台低功耗登录凭据自动续期 [JobService]：
 * 调用共享 [CredentialRenewalService] 对到期/临期/超间隔的已启用账号执行 `GET /api/v3/user/basic-info` 保活与凭据回填。
 */
class CredentialRenewalJobService : JobService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val app = RainCheckApp.getOrNull() ?: return false
        if (!app.hasAcceptedDisclaimer) return false
        val settings = app.autoRenewalSettingsStore.load()
        if (!settings.enabled) {
            return false
        }

        val accounts = app.accountStore.load()
        if (accounts.none { it.enabled && it.hasCredential }) {
            return false
        }

        activeJob?.cancel()
        activeJob = serviceScope.launch {
            var shouldReschedule = false
            try {
                val service = CredentialRenewalService(
                    api = app.api,
                    onAccountUpdated = { refreshed, verifiedName, clearedStaleBearer ->
                        app.accountStore.updateSessionPreservingEnabled(
                            updated = refreshed,
                            verifiedName = verifiedName,
                            clearingStaleBearer = clearedStaleBearer,
                        )
                    },
                    onAccountAuthExpired = { accountId, errorMessage ->
                        app.accountStore.recordRenewalFailure(accountId, errorMessage)
                    },
                )
                val report = service.renewAll(
                    accounts = accounts,
                    policy = settings.toPolicy(includeDisabled = false),
                    force = false,
                )
                if (report.renewedCount > 0 || report.authExpiredCount > 0) {
                    app.autoRenewalSettingsStore.recordLastRunAt(nowMillis())
                }
                shouldReschedule = report.networkErrorCount > 0
                Log.i(
                    TAG,
                    "后台续期完成 renewed=${report.renewedCount} rotated=${report.rotatedCount} " +
                        "skipped=${report.skippedCount} expired=${report.authExpiredCount} err=${report.networkErrorCount}",
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "后台凭据自动续期异常", t)
                shouldReschedule = true
            } finally {
                jobFinished(params, shouldReschedule)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        activeJob?.cancel()
        activeJob = null
        return true
    }

    companion object {
        private const val TAG = "CredentialRenewalJob"
    }
}
