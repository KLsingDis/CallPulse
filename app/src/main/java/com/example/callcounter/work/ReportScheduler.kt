package com.example.callcounter.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.receiver.ReportAlarmReceiver
import com.example.callcounter.util.PrefsHelper
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * 上报闹钟调度（2026-12-01 改造：单时隙 → 多时隙）。
 *
 * 原来写死 `HOUR=18 / MINUTE=30 / REQUEST_CODE=4301`，只能一天报一次。
 * 门店要求 9:30–18:30 之间报 2 个节点且可自定义，所以：
 *
 * - 时隙来自 `PrefsHelper.reportTimes`（"10:30,18:30"），解析走 `ReportSlots`；
 * - **每个时隙一个独立 requestCode**（`BASE + minuteOfDay`）。这不是洁癖：
 *   `PendingIntent` 的识别键是 (requestCode, Intent)，requestCode 相同会**互相覆盖**，
 *   多个时隙最后只有最后一个能触发。
 * - `cancel()` 必须遍历全部时隙取消，否则关掉上报后残留闹钟仍会响。
 * - 兜底 WorkManager **只排一个**（排在当天最后一个时隙之后），
 *   每个时隙都排会重复上报。
 */
object ReportScheduler {

    private const val REQUEST_BASE = 4300
    private const val FALLBACK_NAME = "callpulse_daily_fallback"

    fun schedule(context: Context) {
        val prefs = PrefsHelper(context)
        if (!prefs.reportEnabled) {
            cancel(context)
            return
        }

        val slots = activeSlots(prefs)
        if (slots.isEmpty()) {
            cancel(context)
            return
        }

        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        // 先清掉旧的全部，避免改了时隙之后旧闹钟残留
        cancelAlarms(alarmManager, context)

        val exactAllowed = isExactAlarmAllowed(context)
        slots.forEach { slot ->
            val triggerAt = nextTriggerMillis(slot.minuteOfDay)
            val pendingIntent = pendingIntent(context, slot.minuteOfDay, slot.label)
            try {
                if (exactAllowed) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAt,
                        pendingIntent
                    )
                } else {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAt,
                        pendingIntent
                    )
                }
            } catch (_: SecurityException) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent
                )
            }
        }

        prefs.scheduledSlots = ReportSlots.serialize(slots)

        // 兜底：只排一个，排在最后一个时隙之后 10 分钟
        val lastSlot = slots.maxOf { it.minuteOfDay }
        scheduleFallback(context, nextTriggerMillis(lastSlot) + 10 * 60 * 1000L)
    }

    /** 当前生效的时隙：解析 + 裁剪到工作时段内。 */
    fun activeSlots(prefs: PrefsHelper): List<ReportSlots.Slot> {
        val parsed = ReportSlots.parse(prefs.reportTimes)
        val (start, end) = ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
        val clamped = ReportSlots.clampToWindow(parsed, start, end)
        // 全部被裁掉时退回默认，避免「一个闹钟都没有」的静默失效
        return clamped.ifEmpty { ReportSlots.parse(ReportSlots.DEFAULT_SLOTS) }
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        cancelAlarms(alarmManager, context)
        PrefsHelper(context).scheduledSlots = ""
        WorkManager.getInstance(context).cancelUniqueWork(FALLBACK_NAME)
    }

    /**
     * 遍历所有可能排过的时隙取消：
     * 当前配置 + 上次实际排程 + 默认配置，避免改节点后旧自定义闹钟残留。
     */
    private fun cancelAlarms(alarmManager: AlarmManager, context: Context) {
        val prefs = PrefsHelper(context)
        val labels = (
            ReportSlots.parse(prefs.reportTimes) +
                ReportSlots.parse(prefs.scheduledSlots) +
                ReportSlots.parse(ReportSlots.DEFAULT_SLOTS)
            )
            .map { it.minuteOfDay }
            .distinct()
        labels.forEach { minute ->
            alarmManager.cancel(pendingIntent(context, minute, ReportSlots.format(minute)))
        }
    }

    fun isExactAlarmAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    fun exactAlarmSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            )
        }
    }

    /** 下一个该时隙的触发时刻；今天已过则排到明天。 */
    fun nextTriggerMillis(minuteOfDay: Int, now: Calendar = Calendar.getInstance()): Long {
        val target = Calendar.getInstance().apply {
            timeInMillis = now.timeInMillis
            set(Calendar.HOUR_OF_DAY, minuteOfDay / 60)
            set(Calendar.MINUTE, minuteOfDay % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (!target.after(now)) {
            target.add(Calendar.DAY_OF_MONTH, 1)
        }
        return target.timeInMillis
    }

    /**
     * requestCode 里带 minuteOfDay：这是多时隙能共存的关键。
     * Intent 也带上 slot，供 Receiver 传给 Worker 做幂等与留痕。
     */
    private fun pendingIntent(context: Context, minuteOfDay: Int, label: String): PendingIntent {
        val intent = Intent(context, ReportAlarmReceiver::class.java).apply {
            action = "${context.packageName}.REPORT_SLOT"
            putExtra(ReportAlarmReceiver.EXTRA_SLOT, label)
        }
        return PendingIntent.getBroadcast(
            context,
            REQUEST_BASE + minuteOfDay,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun scheduleFallback(context: Context, triggerAt: Long) {
        val delay = (triggerAt - System.currentTimeMillis()).coerceAtLeast(60_000L)
        val request = PeriodicWorkRequestBuilder<ReportWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .addTag(ReportWorker.TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            FALLBACK_NAME,
            ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            request
        )
    }
}
