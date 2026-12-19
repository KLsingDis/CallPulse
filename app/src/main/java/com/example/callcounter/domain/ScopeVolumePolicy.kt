package com.example.callcounter.domain

/** 角色电话量泳道：只有店长（本店）与主管（小组）在首页展示汇总卡片。 */
enum class ScopeCardKind {
    NONE,
    STORE,
    TEAM
}

/** 服务端 scope.notice_code 的纯逻辑映射（本地化文案由 UI 层映射资源）。 */
enum class ScopeNotice {
    NONE,
    NO_STORE,
    NO_TEAM_MEMBERS
}

object ScopeVolumePolicy {
    const val ROLE_OPERATIONS = "operations"
    const val ROLE_SUPERVISOR = "supervisor"
    const val NOTICE_NO_STORE = "NO_STORE"
    const val NOTICE_NO_TEAM_MEMBERS = "NO_TEAM_MEMBERS"
    const val SCOPE_STORE = "store"
    const val SCOPE_TEAM = "team"
    const val SCOPE_SELF = "self"

    fun cardKind(role: String?): ScopeCardKind = when (role?.trim()) {
        ROLE_OPERATIONS -> ScopeCardKind.STORE
        ROLE_SUPERVISOR -> ScopeCardKind.TEAM
        else -> ScopeCardKind.NONE
    }

    fun noticeOf(code: String?): ScopeNotice = when (code?.trim()) {
        NOTICE_NO_STORE -> ScopeNotice.NO_STORE
        NOTICE_NO_TEAM_MEMBERS -> ScopeNotice.NO_TEAM_MEMBERS
        else -> ScopeNotice.NONE
    }

    /** 未上报姓名预览：最多取 max 个，超出部分由 UI 用「等」收尾。 */
    fun namePreview(names: List<String>, max: Int = 3): String {
        if (max <= 0) return ""
        return names.map { it.trim() }.filter { it.isNotEmpty() }.take(max).joinToString("、")
    }

    /** 店长但服务端降级为 self（未分配门店）：展示占位提示，不展示虚假数字。 */
    fun isNoStoreDegrade(role: String?, scopeKind: String?): Boolean =
        cardKind(role) == ScopeCardKind.STORE && scopeKind != SCOPE_STORE
}
