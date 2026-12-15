package com.example.callcounter.domain

/**
 * 上报时隙解析（2026-12-01 店长需求：9:30–18:30 之间安排 N 个节点，可自定义）。
 *
 * 为什么单独成一个纯函数对象：
 * 「几个节点、每个几点」这件事会同时被设置页、闹钟调度、上报 payload 三方消费。
 * 任何一方各自 `split(",")` 都会漂移（例如有人允许空格、有人不允许）。
 * 这里收口成唯一解析入口，非法输入一律**静默丢弃**而不是抛异常——
 * 用户在输入框里打到一半（"10:"）不该让 App 崩。
 *
 * 时隙上限 6 个：再多的话闹钟互相挤、上报也失去「节点」的意义。
 */
object ReportSlots {

    const val MAX_SLOTS = 3
    const val DEFAULT_START = "09:30"
    const val DEFAULT_END = "18:30"
    const val DEFAULT_SLOTS = "11:00,15:00,18:00"

    /** 一个时隙：一天中的分钟数 + 展示用 HH:mm。 */
    data class Slot(val minuteOfDay: Int, val label: String)

    /** 解析 "10:30,18:30" → 有序去重的 Slot 列表；非法项丢弃。 */
    fun parse(raw: String): List<Slot> {
        val parsed = raw.split(',', '，', ';', ' ')
            .mapNotNull { parseOne(it) }
            .distinctBy { it.minuteOfDay }
            .sortedBy { it.minuteOfDay }
        return parsed.take(MAX_SLOTS)
    }

    /** 解析单个 "HH:MM"；非法返回 null。 */
    fun parseOne(raw: String): Slot? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val parts = text.split(':')
        if (parts.size != 2) return null
        val hour = parts[0].trim().toIntOrNull() ?: return null
        val minute = parts[1].trim().toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return Slot(hour * 60 + minute, format(hour * 60 + minute))
    }

    /** 分钟数 → "HH:mm"。 */
    fun format(minuteOfDay: Int): String {
        val safe = minuteOfDay.coerceIn(0, 23 * 60 + 59)
        return "%02d:%02d".format(safe / 60, safe % 60)
    }

    /**
     * 解析并校验工作时段；起点晚于终点时返回默认值。
     *
     * 为什么不报错：时段是「设置项」不是「操作」。用户把 18:30 改成 09:00 的中间态
     * 不该弹错误框，用默认值兜底、下一次保存时再纠正即可。
     */
    fun parseWindow(startRaw: String, endRaw: String): Pair<Int, Int> {
        val start = parseOne(startRaw)?.minuteOfDay ?: parseOne(DEFAULT_START)!!.minuteOfDay
        val end = parseOne(endRaw)?.minuteOfDay ?: parseOne(DEFAULT_END)!!.minuteOfDay
        if (start >= end) {
            return parseOne(DEFAULT_START)!!.minuteOfDay to
                parseOne(DEFAULT_END)!!.minuteOfDay
        }
        return start to end
    }

    /**
     * 把时隙裁剪到工作时段内。
     *
     * 门店会填「9:30–18:30 之间」，但如果某个节点填到 20:00，闹钟会在下班后触发、
     * 报出来的是「下班后的累计」，与工作时段口径不符。裁剪而不是拒绝：
     * 拒绝会让整个保存失败，用户不容易发现是哪一个出了问题。
     */
    fun clampToWindow(slots: List<Slot>, windowStart: Int, windowEnd: Int): List<Slot> =
        slots.filter { it.minuteOfDay in windowStart..windowEnd }

    /** 下一个该触发的时隙；没有则返回 null（今天已经全部过了）。 */
    fun nextAfter(slots: List<Slot>, nowMinuteOfDay: Int): Slot? =
        slots.firstOrNull { it.minuteOfDay > nowMinuteOfDay }

    /** 序列化为存盘格式 "10:30,18:30"。 */
    fun serialize(slots: List<Slot>): String = slots.joinToString(",") { it.label }
}
