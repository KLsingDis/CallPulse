package com.example.callcounter.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.callcounter.util.PrefsHelper
import com.example.callcounter.work.ReportScheduler
import com.example.callcounter.work.ReportWorker

class ReportAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        // 先排明天的闹钟，避免任务执行失败导致后续日期不再触发。
        ReportScheduler.schedule(context)
        if (!PrefsHelper(context).reportEnabled) return
        ReportWorker.enqueueAutomatic(context)
    }
}
