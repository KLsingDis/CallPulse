package com.example.callcounter.work

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.callcounter.CallPulseApp
import com.example.callcounter.R
import com.example.callcounter.data.model.CallStats
import com.example.callcounter.data.model.ReportPayload
import com.example.callcounter.domain.CallLogRules
import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.domain.StatsViewMode
import com.example.callcounter.net.ReportClient
import com.example.callcounter.net.SendResult
import com.example.callcounter.util.PrefsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class ReportWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_NAME = "callpulse_daily_report"
        const val TAG = "callpulse_report"
        private const val KEY_MANUAL = "manual"
        private const val KEY_SLOT = "slot"
        private val runLock = Mutex()

        fun enqueueNow(context: Context) {
            enqueue(context, manual = true, slot = "")
        }

        /**
         * 自动上报。
         *
         * `slot` 参与唯一工作名（2026-12-01 修）：原来 `UNIQUE_NAME` 是固定值 +
         * `ExistingWorkPolicy.REPLACE`，两个时隙前后脚触发时，后一个会**取消掉**
         * 还没跑完的前一个，导致 10:30 的数据直接丢失。
         */
        fun enqueueAutomatic(context: Context, slot: String) {
            enqueue(context, manual = false, slot = slot)
        }

        private fun enqueue(context: Context, manual: Boolean, slot: String) {
            val request = OneTimeWorkRequestBuilder<ReportWorker>()
                .setInputData(workDataOf(KEY_MANUAL to manual, KEY_SLOT to slot))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    30,
                    TimeUnit.SECONDS
                )
                .addTag(TAG)
                .build()
            val name = if (slot.isBlank()) UNIQUE_NAME else "$UNIQUE_NAME:$slot"
            WorkManager.getInstance(context).enqueueUniqueWork(
                name,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runLock.withLock { runReport() }
    }

    private suspend fun runReport(): Result {
        val context = applicationContext
        val prefs = PrefsHelper(context)
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        val slot = inputData.getString(KEY_SLOT).orEmpty()

        if (!manual && !prefs.reportEnabled) {
            return Result.success()
        }
        if (prefs.personName.isBlank()) {
            setStatus(prefs, context.getString(R.string.report_need_config))
            return Result.failure()
        }
        val botMode = prefs.reportMode == PrefsHelper.MODE_BOT
        if (botMode && prefs.botWebhookUrl.isBlank()) {
            setStatus(prefs, context.getString(R.string.report_need_config_bot))
            return Result.failure()
        }
        if (!botMode && (prefs.serverUrl.isBlank() || prefs.reportToken.isBlank())) {
            setStatus(prefs, context.getString(R.string.report_need_config_server))
            return Result.failure()
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED
        ) {
            setStatus(prefs, context.getString(R.string.report_status_no_permission))
            return Result.failure()
        }

        val stats = loadTodayStats(context, prefs)
        val now = Date()
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        // 工作时段：只在「仅统计工作时段」开启时随包上报，服务端据此解释这批数字
        val onlyWorkHours = prefs.onlyWorkHours
        val (windowStartMin, windowEndMin) =
            ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
        val payload = ReportPayload(
            person = prefs.personName.trim(),
            date = date,
            outgoing = stats.outgoing,
            incoming = stats.incoming,
            deviceId = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ANDROID_ID
            ) ?: "",
            appVersion = appVersion(context),
            reportedAt = SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                Locale.US
            ).format(now),
            slot = slot,
            windowStart = if (onlyWorkHours) ReportSlots.format(windowStartMin) else "",
            windowEnd = if (onlyWorkHours) ReportSlots.format(windowEndMin) else ""
        )

        // 先把离线积压的旧日期补发，再发今天。今天的记录不重复补发。
        // 旧记录失败不能阻塞今天的上报，因此失败时保留在队列里继续尝试。
        val queued = prefs.takePending(3).filter { it.date != date }
        for (item in queued) {
            val queuedResult = sendPayload(prefs, item)
            if (queuedResult.success) {
                prefs.removePending(item)
            }
        }

        val result = sendPayload(prefs, payload)
        if (result.success) {
            prefs.removePending(payload)
            prefs.lastReportTime = System.currentTimeMillis()
            val pending = prefs.pendingCount()
            val suffix = if (pending > 0) {
                context.getString(R.string.report_status_pending_suffix, pending)
            } else {
                ""
            }
            setStatus(
                prefs,
                context.getString(
                    R.string.report_status_success,
                    payload.date,
                    payload.outgoing
                ) + suffix
            )
            return Result.success()
        }

        prefs.enqueuePending(payload)
        prefs.lastReportTime = System.currentTimeMillis()
        setStatus(
            prefs,
            context.getString(R.string.report_status_failed_queued, result.message)
        )
        return retryOrFail()
    }

    private suspend fun loadTodayStats(context: Context, prefs: PrefsHelper): CallStats =
        runCatching {
            val container = (context.applicationContext as CallPulseApp).container
            val settings = container.settingsStore.settings
            // 时间窗：只在「仅统计工作时段」开启时生效，关掉即退化为全天口径
            val window = if (prefs.onlyWorkHours) {
                ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
            } else {
                null
            }
            container.statsRepository.loadReport(
                mode = StatsViewMode.DAY,
                rules = CallLogRules(
                    dedupMinutes = settings.dedupMinutes,
                    filterShortNumbers = settings.filterShortNumbers,
                    windowStartMinuteOfDay = window?.first,
                    windowEndMinuteOfDay = window?.second
                )
            ).summary
        }.getOrElse { CallStats() }

    private fun retryOrFail(): Result {
        return if (runAttemptCount < 3) Result.retry() else Result.failure()
    }

    private fun sendPayload(prefs: PrefsHelper, payload: ReportPayload): SendResult {
        return if (prefs.reportMode == PrefsHelper.MODE_BOT) {
            ReportClient.sendToBot(prefs.botWebhookUrl, payload)
        } else {
            ReportClient.send(prefs.serverUrl, prefs.reportToken, payload)
        }
    }

    private fun setStatus(prefs: PrefsHelper, status: String) {
        prefs.lastReportStatus = status
    }

    private fun appVersion(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }
    }
}
