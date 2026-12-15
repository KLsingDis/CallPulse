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
import com.example.callcounter.domain.TodayOnlyPolicy
import com.example.callcounter.net.ReportClient
import com.example.callcounter.net.SendResult
import com.example.callcounter.util.PrefsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class ReportWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_NAME = "callpulse_daily_report"
        const val PERIODIC_PREFIX = "callpulse_periodic"
        const val TAG = "callpulse_report"

        /** 仅一次性任务使用的 tag，供首页观察上报进度时排除长期 ENQUEUED 的周期任务。 */
        const val TAG_ONESHOT = "callpulse_report_oneshot"
        const val KEY_MANUAL = "manual"
        const val KEY_SLOT = "slot"
        private val runLock = Mutex()

        fun enqueueNow(context: Context) {
            enqueue(context, manual = true, slot = "")
        }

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
                .addTag(TAG_ONESHOT)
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
        val requestedSlot = inputData.getString(KEY_SLOT).orEmpty()

        if (!manual && !prefs.reportEnabled) {
            return Result.success()
        }
        val today = dayString()
        val removedOld = prefs.purgePendingExcept(today)
        if (runAttemptCount > 0 && removedOld > 0) {
            // 重试跨过零点：旧日期数据直接丢弃，只在当天继续。
            return Result.success()
        }
        val phone = prefs.boundPhone.trim()
        if (phone.isEmpty()) {
            setStatus(prefs, context.getString(R.string.report_status_unbound))
            return Result.failure()
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED
        ) {
            setStatus(prefs, context.getString(R.string.report_status_no_permission))
            return Result.failure()
        }
        val nowMinute = Calendar.getInstance().let {
            it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
        }
        val slot = if (requestedSlot.isNotEmpty()) {
            requestedSlot
        } else if (manual) {
            TodayOnlyPolicy.slotForManualReport(
                ReportScheduler.activeSlots(prefs),
                nowMinute
            )?.label.orEmpty()
        } else {
            ""
        }
        if (!manual && slot.isNotEmpty() && prefs.isSlotDoneToday(slot, today)) {
            setStatus(prefs, context.getString(R.string.report_status_slot_done, slot))
            return Result.success()
        }

        val stats = loadTodayStats(context, prefs)
        val now = Date()
        val onlyWorkHours = prefs.onlyWorkHours
        val (windowStartMin, windowEndMin) =
            ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
        val payload = ReportPayload(
            person = phone,
            date = today,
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

        val result = ReportClient.sendTodayReport(phone, payload)
        if (result.success) {
            val slotElapsed = ReportSlots.parseOne(slot)?.minuteOfDay?.let {
                it <= nowMinute
            } == true
            if (slot.isNotEmpty() && (!manual || slotElapsed)) {
                prefs.markSlotSuccess(slot, today)
            }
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

        if (isNonRetryable(result)) {
            prefs.removePending(payload)
            prefs.lastReportTime = System.currentTimeMillis()
            setStatus(prefs, context.getString(R.string.report_status_failed, result.message))
            return Result.failure()
        }

        prefs.enqueuePending(payload)
        prefs.lastReportTime = System.currentTimeMillis()
        setStatus(
            prefs,
            context.getString(R.string.report_status_failed_queued, result.message)
        )
        return retryOrFail()
    }

    private fun isNonRetryable(result: SendResult): Boolean = result.code in setOf(
        "DATE_NOT_TODAY",
        "SLOT_INVALID",
        "PHONE_UNBOUND",
        "ACCOUNT_DISABLED",
        "PHONE_INVALID",
        "CONFIG_MISSING"
    )

    private suspend fun loadTodayStats(context: Context, prefs: PrefsHelper): CallStats =
        runCatching {
            val container = (context.applicationContext as CallPulseApp).container
            val settings = container.settingsStore.settings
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

    private fun setStatus(prefs: PrefsHelper, status: String) {
        prefs.lastReportStatus = status
    }

    private fun dayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun appVersion(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }
    }
}
