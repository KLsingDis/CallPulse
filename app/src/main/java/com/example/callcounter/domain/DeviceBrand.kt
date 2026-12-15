package com.example.callcounter.domain

/** 国内主流手机厂商识别：用于引导页给出对应机型的自启动/省电设置入口。 */
enum class DeviceBrand {
    XIAOMI,
    HUAWEI,
    HONOR,
    OPPO,
    VIVO,
    MEIZU,
    SAMSUNG,
    GENERIC;

    companion object {
        fun detect(manufacturer: String?, brand: String?): DeviceBrand {
            val raw = listOfNotNull(manufacturer, brand).joinToString(" ").lowercase()
            return when {
                containsAny(raw, "xiaomi", "redmi", "poco", "blackshark", "black shark", "miui", "hyperos") ->
                    XIAOMI
                containsAny(raw, "honor", "hihonor") -> HONOR
                containsAny(raw, "huawei", "harmony") -> HUAWEI
                containsAny(raw, "oneplus", "oppo", "realme", "oplus", "coloros") -> OPPO
                containsAny(raw, "vivo", "iqoo", "origin") -> VIVO
                containsAny(raw, "meizu", "flyme") -> MEIZU
                containsAny(raw, "samsung") -> SAMSUNG
                else -> GENERIC
            }
        }

        private fun containsAny(raw: String, vararg keys: String): Boolean =
            keys.any { raw.contains(it) }
    }
}
