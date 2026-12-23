package com.example.callcounter.domain

import com.example.callcounter.data.model.AppUpdateInfo

enum class AppUpdateAction {
    NONE,
    OPTIONAL,
    FORCE
}

/**
 * 纯逻辑更新决策：无 Android 依赖，便于 JVM 单测锁定边界条件。
 */
object AppUpdatePolicy {

    fun isSafeDownloadUrl(url: String): Boolean =
        url.trim().startsWith("https://", ignoreCase = true)

    fun evaluate(
        currentVersionCode: Int,
        info: AppUpdateInfo?,
        dismissedVersionCode: Int,
        dismissedDate: String,
        today: String
    ): AppUpdateAction {
        if (info == null || !isSafeDownloadUrl(info.downloadUrl)) {
            return AppUpdateAction.NONE
        }
        if (info.minVersionCode > 0 && currentVersionCode < info.minVersionCode) {
            return AppUpdateAction.FORCE
        }
        if (info.latestVersionCode > currentVersionCode) {
            val dismissedToday = dismissedVersionCode == info.latestVersionCode &&
                dismissedDate == today
            return if (dismissedToday) AppUpdateAction.NONE else AppUpdateAction.OPTIONAL
        }
        return AppUpdateAction.NONE
    }

    /** 首页轻提示条判定：即使当天已跳过弹窗，只要仍落后于最新版本就保留入口。 */
    fun hasAvailableUpdate(currentVersionCode: Int, info: AppUpdateInfo?): Boolean {
        if (info == null || !isSafeDownloadUrl(info.downloadUrl)) return false
        return (info.minVersionCode > 0 && currentVersionCode < info.minVersionCode) ||
            info.latestVersionCode > currentVersionCode
    }
}
