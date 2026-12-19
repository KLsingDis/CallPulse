package com.example.callcounter.work

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.receiver.ReportAlarmReceiver
import com.example.callcounter.util.PrefsHelper
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * 上报调度：
 * - L1 主引擎：每个节点一个 24h PeriodicWorkRequest（系统持久化，跨重启/更新存活）；
 * - L2 准时加速：有精确闹钟权限时用 setExactAndAllowWhileIdle，无权限降级为 setAndAllowWhileIdle；
 * - L3 系统事件重排由 BootReceiver 触发，前台缺失节点自愈由 MainActivity 触发。
 */
object ReportScheduler {

    private const val REQUEST_BASE = 4300
    private const val LEGACY_FALLBACK_NAME = "callpulse_daily_fallback"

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
        cancelAlarms(alarmManager, context)
        cancelPeriodicWorks(context, prefs, slots.map { it.label }.toSet())

        slots.forEach { slot ->
            enqueuePeriodicWork(context, slot)
            scheduleAlarm(context, alarmManager, slot)
        }

        prefs.scheduledSlots = ReportSlots.serialize(slots)
    }

    private fun scheduleAlarm(context: Context, alarmManager: AlarmManager, slot: ReportSlots.Slot) {
        val triggerAt = nextTriggerMillis(slot.minuteOfDay)
        val pendingIntent = pendingIntent(context, slot.minuteOfDay, slot.label)
        try {
            if (isExactAlarmAllowed(context)) {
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

    private fun enqueuePeriodicWork(context: Context, slot: ReportSlots.Slot) {
        val delay = (nextTriggerMillis(slot.minuteOfDay) - System.currentTimeMillis())
            .coerceAtLeast(60_000L)
        val request = PeriodicWorkRequestBuilder<ReportWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(
                workDataOf(
                    ReportWorker.KEY_MANUAL to false,
                    ReportWorker.KEY_SLOT to slot.label
                )
            )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
            .addTag(ReportWorker.TAG)
            .build()
        // Why CANCEL_AND_REENQUEUE instead of UPDATE:
        // WorkManager 2.9 UPDATE keeps the old WorkSpec lastEnqueueTime/periodCount
        // while taking the newly computed initialDelay. That makes the next run
        // "oldEnqueueTime + newDelay", which can already be in the past (fires
        // immediately with a future slot label) and later anchors the period to
        // the first (early) run time. Re-enqueue resets lastEnqueueTime so the
        // period is always calculated from now to the next slot.
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            periodicWorkName(slot.label),
            ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
            request
        )
    }

    fun periodicWorkName(slot: String): String = "${ReportWorker.PERIODIC_PREFIX}:$slot"

    /** 当前生效的时隙：服务端下发配置解析 + 裁剪到工作时段内。 */
    fun activeSlots(prefs: PrefsHelper): List<ReportSlots.Slot> {
        val parsed = ReportSlots.parse(prefs.reportTimes)
        val (start, end) = ReportSlots.parseWindow(prefs.workStart, prefs.workEnd)
        val clamped = ReportSlots.clampToWindow(parsed, start, end)
        return clamped.ifEmpty { ReportSlots.parse(ReportSlots.DEFAULT_SLOTS) }
    }

    fun cancel(context: Context) {
        val prefs = PrefsHelper(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        cancelAlarms(alarmManager, context)
        cancelPeriodicWorks(context, prefs, emptySet())
        prefs.scheduledSlots = ""
    }

    private fun allKnownSlots(prefs: PrefsHelper): List<ReportSlots.Slot> =
        (
            ReportSlots.parse(prefs.reportTimes) +
                ReportSlots.parse(prefs.scheduledSlots) +
                ReportSlots.parse(ReportSlots.DEFAULT_SLOTS)
            ).distinctBy { it.label }

    private fun cancelAlarms(alarmManager: AlarmManager, context: Context) {
        val prefs = PrefsHelper(context)
        allKnownSlots(prefs).forEach { slot ->
            alarmManager.cancel(pendingIntent(context, slot.minuteOfDay, slot.label))
        }
    }

    private fun cancelPeriodicWorks(
        context: Context,
        prefs: PrefsHelper,
        keepLabels: Set<String>
    ) {
        val manager = WorkManager.getInstance(context)
        val labels = allKnownSlots(prefs).map { it.label }
            .filter { it !in keepLabels }
            .distinct()
        labels.forEach { label ->
            manager.cancelUniqueWork(periodicWorkName(label))
            manager.cancelUniqueWork("${ReportWorker.UNIQUE_NAME}:$label")
        }
        manager.cancelUniqueWork(LEGACY_FALLBACK_NAME)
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
}
