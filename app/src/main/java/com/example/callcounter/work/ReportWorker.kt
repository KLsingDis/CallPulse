package com.example.callcounter.work

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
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
import com.example.callcounter.domain.ReportRunPolicy
import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.domain.StatsViewMode
import com.example.callcounter.domain.TodayOnlyPolicy
import com.example.callcounter.net.ReportClient
import com.example.callcounter.net.SendResult
import com.example.callcounter.util.DeviceIdentity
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
            return Result.success()
        }
        val phone = prefs.boundPhone.trim()
        if (phone.isEmpty() || prefs.deviceToken.isBlank()) {
            setStatus(prefs, context.getString(R.string.report_status_unbound), "PHONE_UNBOUND")
            return Result.failure()
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED
        ) {
            setStatus(prefs, context.getString(R.string.report_status_no_permission), "NO_PERMISSION")
            return Result.failure()
        }

        // 每天首次执行拉取一次 SaaS 配置；手动「重新上报」强制刷新以同步最新统计口径。
        val refreshed = refreshConfigIfNeeded(prefs, today, force = manual)
        if (refreshed) {
            ReportScheduler.schedule(context)
        }

        val nowMinute = Calendar.getInstance().let {
            it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
        }
        val activeSlots = ReportScheduler.activeSlots(prefs)
        val effectiveRequested = ReportRunPolicy.eligibleRequestedSlot(
            requestedSlot = requestedSlot,
            activeSlots = activeSlots,
            nowMinute = nowMinute
        )
        val slot = if (effectiveRequested.isNotEmpty()) {
            effectiveRequested
        } else if (manual) {
            TodayOnlyPolicy.slotForManualReport(activeSlots, nowMinute)?.label.orEmpty()
        } else {
            val done = activeSlots
                .filter { prefs.isSlotDoneToday(it.label, today) }
                .map { it.label }
                .toSet()
            TodayOnlyPolicy.latestMissingSlot(activeSlots, nowMinute, done).orEmpty()
        }
        if (!manual && slot.isNotEmpty() && prefs.isSlotDoneToday(slot, today)) {
            return Result.success()
        }
        if (slot.isEmpty()) {
            if (manual) {
                setStatus(
                    prefs,
                    context.getString(R.string.report_status_waiting_slot),
                    "NO_DUE_SLOT"
                )
            }
            return Result.success()
        }

        val stats = try {
            loadTodayStats(context, prefs)
        } catch (error: SecurityException) {
            setStatus(prefs, context.getString(R.string.report_status_no_permission), "NO_PERMISSION")
            return Result.failure()
        } catch (error: Exception) {
            setStatus(prefs, context.getString(R.string.report_status_read_failed), "READ_FAILED")
            return retryOrFail()
        }

        val now = Date()
        val onlyWorkHours = prefs.onlyWorkHours
        val (windowStartMin, windowEndMin) =
            ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
        val payload = ReportPayload(
            person = phone,
            date = today,
            outgoing = stats.outgoing,
            incoming = stats.incoming,
            deviceId = deviceId(context),
            appVersion = appVersion(context),
            reportedAt = SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                Locale.US
            ).format(now),
            slot = slot,
            windowStart = if (onlyWorkHours) ReportSlots.format(windowStartMin) else "",
            windowEnd = if (onlyWorkHours) ReportSlots.format(windowEndMin) else ""
        )

        // 先把同一天之前失败入队、且不是当前 slot 的 payload 补发掉。
        val pending = ReportRunPolicy.pendingToResend(
            prefs.takePending(3, today),
            today,
            slot
        )
        for (item in pending) {
            val queuedResult = sendTodayReport(prefs, phone, item)
            if (queuedResult.success) {
                prefs.removePending(item)
                if (ReportRunPolicy.shouldMarkSlotSuccess(item.slot, nowMinute)) {
                    prefs.markSlotSuccess(item.slot, today)
                }
            } else if (ReportRunPolicy.isNonRetryable(queuedResult.code)) {
                prefs.removePending(item)
            }
        }

        val result = sendTodayReport(prefs, phone, payload)
        if (result.success) {
            if (ReportRunPolicy.shouldMarkSlotSuccess(slot, nowMinute)) {
                prefs.markSlotSuccess(slot, today)
            }
            prefs.removePending(payload)
            prefs.lastReportTime = System.currentTimeMillis()
            prefs.lastReportCode = "OK"
            val pendingCount = prefs.pendingCount()
            val suffix = if (pendingCount > 0) {
                context.getString(R.string.report_status_pending_suffix, pendingCount)
            } else {
                ""
            }
            setStatus(
                prefs,
                context.getString(
                    R.string.report_status_success,
                    payload.date,
                    payload.outgoing
                ) + suffix,
                "OK"
            )
            return Result.success()
        }

        if (result.code == "SLOT_INVALID") {
            // 配置可能刚被后台修改：强制刷新并重排下一次调度。
            refreshConfigIfNeeded(prefs, today, force = true)
            ReportScheduler.schedule(context)
            prefs.removePending(payload)
            setStatus(
                prefs,
                context.getString(R.string.report_status_config_refreshed),
                result.code
            )
            return retryOrFail()
        }

        if (ReportRunPolicy.isNonRetryable(result.code)) {
            prefs.removePending(payload)
            prefs.lastReportTime = System.currentTimeMillis()
            setStatus(
                prefs,
                context.getString(R.string.report_status_failed, result.message),
                result.code.ifBlank { "FAILED" }
            )
            return Result.failure()
        }

        prefs.enqueuePending(payload)
        prefs.lastReportTime = System.currentTimeMillis()
        setStatus(
            prefs,
            context.getString(R.string.report_status_failed_queued, result.message),
            result.code.ifBlank { "NETWORK_ERROR" }
        )
        return retryOrFail()
    }

    private fun sendTodayReport(
        prefs: PrefsHelper,
        phone: String,
        payload: ReportPayload
    ): SendResult = ReportClient.sendTodayReport(phone, payload, deviceToken = prefs.deviceToken)

    private fun refreshConfigIfNeeded(
        prefs: PrefsHelper,
        today: String,
        force: Boolean = false
    ): Boolean {
        if (!force && prefs.lastConfigRefreshDate == today) return false
        val token = prefs.deviceToken
        if (token.isBlank()) return false
        val result = ReportClient.fetchConfig(token)
        if (!result.success) return false
        prefs.applyUploadConfig(
            slots = result.slots,
            workStart = result.workStart,
            workEnd = result.workEnd,
            onlyWorkHours = result.onlyWorkHours
        )
        if (result.role.isNotBlank()) {
            prefs.boundRole = result.role
            prefs.boundRoleLabel = result.roleLabel
        }
        prefs.cachedAppUpdate = result.appUpdate
        prefs.lastConfigRefreshDate = today
        prefs.lastUpdateCheckAt = System.currentTimeMillis()
        return true
    }

    private suspend fun loadTodayStats(context: Context, prefs: PrefsHelper): CallStats {
        val container = (context.applicationContext as CallPulseApp).container
        val settings = container.settingsStore.settings
        val window = if (prefs.onlyWorkHours) {
            ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
        } else {
            null
        }
        return container.statsRepository.loadReport(
            mode = StatsViewMode.DAY,
            rules = CallLogRules(
                dedupMinutes = settings.dedupMinutes,
                filterShortNumbers = settings.filterShortNumbers,
                windowStartMinuteOfDay = window?.first,
                windowEndMinuteOfDay = window?.second
            )
        ).summary
    }

    private fun retryOrFail(): Result =
        if (ReportRunPolicy.shouldRetry(runAttemptCount)) Result.retry() else Result.failure()

    private fun setStatus(prefs: PrefsHelper, status: String, code: String) {
        prefs.lastReportStatus = status
        prefs.lastReportCode = code
    }

    private fun dayString(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun deviceId(context: Context): String = DeviceIdentity.resolve(context)

    private fun appVersion(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }
    }
}
