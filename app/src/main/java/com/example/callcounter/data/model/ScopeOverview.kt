package com.example.callcounter.data.model

/** 设备态角色电话量概览（店长看本店 / 主管看自己+直属小组）。 */
data class ScopeOverview(
    val date: String,
    val role: String,
    val roleLabel: String,
    val scopeKind: String,
    val scopeLabel: String,
    val memberCount: Int,
    val noticeCode: String,
    val totalCallOutgoing: Int,
    val totalCallIncoming: Int,
    val totalAuntShare: Int = 0,
    val staffTotal: Int,
    val reportedTotal: Int,
    val missingTotal: Int,
    val missingNames: List<String>,
    val members: List<ScopeOverviewMember>,
    val serverTime: String,
    val fetchedAtMillis: Long = 0L
)

data class ScopeOverviewMember(
    val displayName: String,
    val isMe: Boolean,
    val callOutgoing: Int,
    val callIncoming: Int,
    val reported: Boolean,
    val updatedAt: String,
    val auntShareCount: Int = 0
)
