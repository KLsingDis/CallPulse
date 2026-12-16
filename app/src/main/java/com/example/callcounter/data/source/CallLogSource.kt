package com.example.callcounter.data.source

import android.Manifest
import android.content.Context
import android.database.Cursor
import android.provider.CallLog
import androidx.annotation.RequiresPermission
import com.example.callcounter.data.model.CallLogItem

/** 通话记录数据源，隔离 ContentResolver，便于在测试中替换。 */
interface CallLogSource {

    @RequiresPermission(Manifest.permission.READ_CALL_LOG)
    fun loadSince(startMillis: Long): List<CallLogItem>
}

/** 基于系统 CallLog Provider 的实现。号码只在内存中参与过滤，不落盘。 */
class ContentResolverCallLogSource(private val context: Context) : CallLogSource {

    @RequiresPermission(Manifest.permission.READ_CALL_LOG)
    override fun loadSince(startMillis: Long): List<CallLogItem> {
        val result = mutableListOf<CallLogItem>()
        val cursor: Cursor = context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(
                CallLog.Calls.NUMBER,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            ),
            "${CallLog.Calls.DATE} >= ?",
            arrayOf(startMillis.toString()),
            "${CallLog.Calls.DATE} ASC"
        ) ?: throw IllegalStateException("Call log provider returned no cursor")

        cursor.use {
            val numberIndex = it.getColumnIndex(CallLog.Calls.NUMBER)
            val typeIndex = it.getColumnIndex(CallLog.Calls.TYPE)
            val dateIndex = it.getColumnIndex(CallLog.Calls.DATE)
            val durationIndex = it.getColumnIndex(CallLog.Calls.DURATION)

            while (it.moveToNext()) {
                val number = if (numberIndex >= 0) it.getString(numberIndex) ?: "" else ""
                val type = if (typeIndex >= 0) it.getInt(typeIndex) else 0
                val date = if (dateIndex >= 0) it.getLong(dateIndex) else 0L
                val duration = if (durationIndex >= 0) it.getLong(durationIndex) else 0L
                result.add(CallLogItem(number, type, date, duration))
            }
        }
        return result
    }
}
