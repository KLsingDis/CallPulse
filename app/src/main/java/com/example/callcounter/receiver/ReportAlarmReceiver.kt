package com.example.callcounter.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.callcounter.util.PrefsHelper
import com.example.callcounter.work.ReportScheduler
import com.example.callcounter.work.ReportWorker

/**
 * 上报闹钟接收器（2026-12-01 多时隙改造）。
 *
 * 两个容易踩的点：
 *
 * 1. **先排闹钟再上报**：任务执行失败不能让后续日期不再触发，所以顺序不能反。
 * 2. **重排时要保留「今天还没到的其他时隙」**：`ReportScheduler.schedule()`
 *    会先 cancel 再按「下一个触发时刻」重排全部时隙。10:30 触发时，18:30 会被重排到
 *    今天 18:30（因为还没到），这是对的；但如果实现成「只排当前时隙」，18:30 就丢了。
 */
class ReportAlarmReceiver : BroadcastReceiver() {

    companion object {
        /** 闹钟 Intent 里携带的时隙标签（"10:30"）。 */
        const val EXTRA_SLOT = "slot"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val slot = intent?.getStringExtra(EXTRA_SLOT).orEmpty()

        // 先排下一次：即使下面上报失败，明天/今天的后续时隙仍会触发
        ReportScheduler.schedule(context)

        if (!PrefsHelper(context).reportEnabled) return
        ReportWorker.enqueueAutomatic(context, slot)
    }
}
