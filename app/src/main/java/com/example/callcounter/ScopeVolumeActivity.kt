package com.example.callcounter

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.callcounter.data.model.ScopeOverview
import com.example.callcounter.databinding.ActivityScopeVolumeBinding
import com.example.callcounter.databinding.ItemScopeMemberBinding
import com.example.callcounter.di.AppContainer
import com.example.callcounter.domain.ScopeCardKind
import com.example.callcounter.domain.ScopeNotice
import com.example.callcounter.domain.ScopeVolumePolicy
import com.example.callcounter.ui.main.MainUiState
import com.example.callcounter.ui.main.MainViewModel
import com.example.callcounter.ui.main.ScopeOverviewUiState
import com.example.callcounter.util.PrefsHelper
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 二级「门店 / 小组电话量明细」：只展示服务端下发的范围与聚合，不自己算口径。
 */
class ScopeVolumeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityScopeVolumeBinding
    private lateinit var prefs: PrefsHelper

    private val container: AppContainer by lazy { (application as CallPulseApp).container }

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory(
            repository = container.statsRepository,
            settingsStore = container.settingsStore,
            overviewRepository = container.scopeOverviewRepository
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityScopeVolumeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = PrefsHelper(this)
        setSupportActionBar(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.btnDetailRefresh.setOnClickListener { viewModel.refreshScopeOverview(force = true) }
        binding.btnDetailRetry.setOnClickListener { viewModel.refreshScopeOverview(force = true) }
        binding.btnDetailRebind.setOnClickListener {
            startActivity(Intent(this, SetupGuideActivity::class.java))
        }
        binding.btnDetailBackHome.setOnClickListener { finish() }
        observeState()
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) {
            viewModel.refreshScopeOverview()
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
            }
        }
    }

    private fun render(state: MainUiState) {
        renderOverview(state.scopeOverview)
    }

    private fun renderOverview(ov: ScopeOverviewUiState) {
        val data = ov.data
        val role = data?.role?.takeIf { it.isNotBlank() } ?: prefs.boundRole
        val kind = ScopeVolumePolicy.cardKind(role)
        val titleRes = when (kind) {
            ScopeCardKind.TEAM -> R.string.scope_detail_title_team
            ScopeCardKind.STORE -> R.string.scope_detail_title_store
            ScopeCardKind.NONE -> R.string.scope_detail_title
        }
        supportActionBar?.title = getString(titleRes)

        binding.progressDetail.isVisible = false
        binding.layoutDetailSummary.isVisible = false
        binding.layoutDetailMembers.isVisible = false
        binding.layoutDetailState.isVisible = false
        binding.btnDetailRetry.isVisible = false
        binding.btnDetailRebind.isVisible = false
        binding.btnDetailBackHome.isVisible = false
        binding.tvDetailSubtitle.isVisible = false

        val showForbidden = kind == ScopeCardKind.NONE && !ov.visible && !ov.loading && data == null
        if (showForbidden) {
            binding.layoutDetailState.isVisible = true
            binding.tvDetailStateTitle.setText(R.string.scope_forbidden_title)
            binding.tvDetailStateDesc.setText(
                if (role == "sales") {
                    R.string.scope_forbidden_personal
                } else {
                    R.string.scope_forbidden_desc
                }
            )
            binding.layoutDetailStateActions.isVisible = true
            binding.btnDetailBackHome.isVisible = true
            return
        }

        val scopeLabel = when {
            kind == ScopeCardKind.TEAM -> getString(R.string.scope_card_team_label)
            !data?.scopeLabel.isNullOrBlank() -> data!!.scopeLabel
            else -> prefs.boundStoreName
        }

        if (data == null) {
            binding.tvDetailSubtitle.isVisible = true
            binding.tvDetailSubtitle.text = scopeLabel
            binding.layoutDetailState.isVisible = true
            binding.layoutDetailStateActions.isVisible = true
            if (ov.loading) {
                binding.progressDetail.isVisible = true
                binding.tvDetailStateTitle.setText(R.string.scope_detail_loading)
                binding.tvDetailStateDesc.text = ""
                binding.layoutDetailStateActions.isVisible = false
            } else {
                binding.tvDetailStateTitle.setText(R.string.scope_detail_error_title)
                binding.tvDetailStateDesc.text = if (
                    ov.errorCode.isBlank() || ov.errorCode == "NETWORK_ERROR"
                ) {
                    getString(R.string.scope_error_desc)
                } else {
                    ov.error.ifBlank { getString(R.string.scope_error_desc) }
                }
                binding.btnDetailRetry.isVisible = true
                binding.btnDetailRebind.isVisible = true
            }
            return
        }

        binding.tvDetailSubtitle.isVisible = true
        binding.tvDetailSubtitle.text = getString(R.string.scope_detail_subtitle, scopeLabel, data.date)

        if (ScopeVolumePolicy.isNoStoreDegrade(role, data.scopeKind)) {
            binding.layoutDetailState.isVisible = true
            binding.tvDetailStateTitle.setText(R.string.scope_no_store_title)
            binding.tvDetailStateDesc.setText(R.string.scope_no_store_desc)
            binding.layoutDetailStateActions.isVisible = true
            binding.btnDetailRetry.isVisible = true
            binding.btnDetailRetry.setText(R.string.scope_action_refresh)
            return
        }

        binding.btnDetailRetry.setText(R.string.scope_action_retry)
        binding.progressDetail.isVisible = ov.loading
        binding.layoutDetailSummary.isVisible = true
        binding.tvDetailTotal.text = data.totalCallOutgoing.toString()
        binding.tvDetailIncoming.text = data.totalCallIncoming.toString()
        binding.tvDetailReported.text = getString(
            R.string.scope_reported_value,
            data.reportedTotal,
            data.staffTotal
        )
        binding.tvDetailShares.text = getString(R.string.scope_shares_value, data.totalAuntShare)
        val updated = formatClock(data.fetchedAtMillis)
        binding.tvDetailUpdated.text = getString(R.string.scope_updated_at, updated)
        val noticeText = buildNoticeText(data, ov.stale, updated)
        binding.tvDetailNotice.isVisible = noticeText.isNotBlank()
        binding.tvDetailNotice.text = noticeText

        if (data.members.isNotEmpty()) {
            binding.layoutDetailMembers.isVisible = true
            binding.tvDetailMembersTitle.text = getString(
                R.string.scope_detail_members_title,
                data.members.size
            )
            renderMembers(data)
        }
    }

    private fun buildNoticeText(data: ScopeOverview, stale: Boolean, updated: String): String {
        val lines = mutableListOf<String>()
        if (stale) lines.add(getString(R.string.scope_offline_banner, updated))
        val notice = ScopeVolumePolicy.noticeOf(data.noticeCode)
        if (notice == ScopeNotice.NO_TEAM_MEMBERS) {
            lines.add(getString(R.string.scope_no_team_desc))
        }
        when {
            data.reportedTotal == 0 && data.staffTotal > 0 -> {
                lines.add(getString(R.string.scope_missing_line_empty, data.staffTotal))
            }
            data.missingTotal > 0 && data.missingNames.isNotEmpty() -> {
                val preview = ScopeVolumePolicy.namePreview(data.missingNames, 3)
                val names = if (data.missingNames.size > 3) {
                    preview + getString(R.string.scope_missing_etc)
                } else {
                    preview
                }
                lines.add(getString(R.string.scope_missing_line, data.missingTotal, names))
            }
        }
        return lines.joinToString("\n")
    }

    private fun renderMembers(data: ScopeOverview) {
        val container = binding.layoutMemberRows
        container.removeAllViews()
        data.members.forEachIndexed { index, member ->
            val row = ItemScopeMemberBinding.inflate(layoutInflater, container, false)
            val name = if (member.isMe) {
                getString(R.string.scope_member_me_name, member.displayName)
            } else {
                member.displayName
            }
            row.tvMemberName.text = name
            row.tvMemberShare.text = getString(
                R.string.scope_member_share_value,
                member.auntShareCount
            )
            if (member.reported) {
                val updated = member.updatedAt.ifBlank { "—" }
                row.tvMemberSub.text = getString(
                    R.string.scope_member_updated,
                    member.callIncoming,
                    updated
                )
                row.tvMemberCall.text = getString(
                    R.string.scope_member_call_value,
                    member.callOutgoing
                )
                row.tvMemberCall.setTextColor(getColor(R.color.on_surface))
                row.tvMemberStatus.isVisible = false
            } else {
                row.tvMemberSub.setText(R.string.scope_member_unreported_hint)
                row.tvMemberName.setTextColor(getColor(R.color.on_surface_variant))
                row.tvMemberCall.setText(R.string.scope_member_unreported)
                row.tvMemberCall.setTextColor(getColor(R.color.secondary))
                row.tvMemberStatus.setText(R.string.scope_member_unreported_status)
                row.tvMemberStatus.isVisible = true
            }
            container.addView(row.root)
            if (index < data.members.lastIndex) {
                val divider = View(this).apply {
                    setBackgroundColor(getColor(R.color.detail_divider))
                }
                container.addView(divider, LinearLayout.LayoutParams(-1, 1))
            }
        }
    }

    private fun formatClock(millis: Long): String {
        if (millis <= 0L) return "—"
        return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
    }
}
