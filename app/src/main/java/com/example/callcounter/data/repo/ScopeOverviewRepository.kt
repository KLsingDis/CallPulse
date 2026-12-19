package com.example.callcounter.data.repo

import com.example.callcounter.data.model.ScopeOverview
import com.example.callcounter.domain.ScopeCardKind
import com.example.callcounter.domain.ScopeVolumePolicy
import com.example.callcounter.net.ReportClient
import com.example.callcounter.net.ScopeOverviewResult
import com.example.callcounter.util.PrefsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ScopeOverviewSnapshot(
    val overview: ScopeOverview,
    val fromCache: Boolean,
    val fetchedAtMillis: Long
)

data class ScopeOverviewOutcome(
    val success: Boolean,
    val message: String = "",
    val code: String = "",
    val role: String = "",
    val roleLabel: String = "",
    val snapshot: ScopeOverviewSnapshot? = null
)

/** 角色电话量概览数据源：负责读取今日缓存、调用设备态 /overview 并回写缓存。 */
interface ScopeOverviewRepository {
    fun isBound(): Boolean
    fun boundRole(): String
    fun loadCached(today: String): ScopeOverviewSnapshot?
    suspend fun fetch(today: String): ScopeOverviewOutcome
}

object NoOpScopeOverviewRepository : ScopeOverviewRepository {
    override fun isBound(): Boolean = false
    override fun boundRole(): String = ""
    override fun loadCached(today: String): ScopeOverviewSnapshot? = null
    override suspend fun fetch(today: String): ScopeOverviewOutcome =
        ScopeOverviewOutcome(false, "未配置概览数据源", "NOT_CONFIGURED")
}

class DefaultScopeOverviewRepository(
    private val prefs: PrefsHelper,
    private val fetchRemote: (String) -> ScopeOverviewResult = { token ->
        ReportClient.fetchScopeOverview(token)
    }
) : ScopeOverviewRepository {

    override fun isBound(): Boolean = prefs.hasDeviceBinding()

    override fun boundRole(): String = prefs.boundRole

    override fun loadCached(today: String): ScopeOverviewSnapshot? {
        if (!prefs.hasDeviceBinding()) return null
        if (ScopeVolumePolicy.cardKind(prefs.boundRole) == ScopeCardKind.NONE) return null
        if (prefs.overviewCacheDate != today) return null
        val raw = prefs.overviewCacheJson
        if (raw.isBlank()) return null
        val parsed = ReportClient.parseScopeOverviewResponse(200, raw)
        val overview = parsed.overview ?: return null
        return ScopeOverviewSnapshot(
            overview = overview.copy(fetchedAtMillis = prefs.overviewCacheFetchedAt),
            fromCache = true,
            fetchedAtMillis = prefs.overviewCacheFetchedAt
        )
    }

    override suspend fun fetch(today: String): ScopeOverviewOutcome {
        if (!prefs.hasDeviceBinding()) {
            return ScopeOverviewOutcome(
                success = false,
                message = "设备绑定已失效，请重新绑定",
                code = "DEVICE_TOKEN_MISSING",
                role = prefs.boundRole,
                roleLabel = prefs.boundRoleLabel
            )
        }
        val token = prefs.deviceToken
        val result = withContext(Dispatchers.IO) { fetchRemote(token) }
        if (!result.success || result.overview == null) {
            return ScopeOverviewOutcome(
                success = false,
                message = result.message.ifBlank { "加载失败" },
                code = result.code,
                role = prefs.boundRole,
                roleLabel = prefs.boundRoleLabel
            )
        }
        val overview = result.overview
        val now = System.currentTimeMillis()
        val effectiveRole = overview.role.ifBlank { prefs.boundRole }
        prefs.boundRole = effectiveRole
        if (overview.roleLabel.isNotBlank()) {
            prefs.boundRoleLabel = overview.roleLabel
        }
        if (ScopeVolumePolicy.cardKind(effectiveRole) != ScopeCardKind.NONE) {
            prefs.saveOverviewCache(
                date = overview.date.ifBlank { today },
                rawJson = result.rawResponse,
                fetchedAt = now
            )
        } else {
            prefs.clearOverviewCache()
        }
        return ScopeOverviewOutcome(
            success = true,
            role = effectiveRole,
            roleLabel = overview.roleLabel,
            snapshot = ScopeOverviewSnapshot(
                overview = overview.copy(fetchedAtMillis = now),
                fromCache = false,
                fetchedAtMillis = now
            )
        )
    }
}
