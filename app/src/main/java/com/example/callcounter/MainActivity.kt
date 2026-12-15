package com.example.callcounter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.callcounter.databinding.ActivityMainBinding
import com.example.callcounter.databinding.ItemUploadSlotBinding
import com.example.callcounter.di.AppContainer
import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.domain.SetupGuideMode
import com.example.callcounter.domain.SetupGuidePolicy
import com.example.callcounter.domain.SetupState
import com.example.callcounter.domain.TodayOnlyPolicy
import com.example.callcounter.ui.main.MainUiState
import com.example.callcounter.ui.main.MainViewModel
import com.example.callcounter.util.PrefsHelper
import com.example.callcounter.work.ReportScheduler
import com.example.callcounter.work.ReportWorker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 主页面：只聚焦「今日外呼 + 自动上报状态」，周/月本机统计在 LocalStatsActivity。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsHelper

    private val container: AppContainer by lazy { (application as CallPulseApp).container }

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory(
            repository = container.statsRepository,
            settingsStore = container.settingsStore
        )
    }

    private var permissionDenied = false
    private var lastAutoSyncAttemptMs = 0L

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.READ_CALL_LOG] == true) {
            permissionDenied = false
            refreshStats()
        } else {
            permissionDenied = true
            Toast.makeText(this, R.string.permission_required, Toast.LENGTH_LONG).show()
            binding.tvStatus.setText(R.string.permission_denied)
            if (settingsStore.callLogPermissionAsked &&
                !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG)
            ) {
                showPermissionSettingsDialog()
            }
        }
    }

    private val settingsStore
        get() = container.settingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PrefsHelper(this)
        initViews()
        observeUploadWork()
        observeViewModel()
        if (prefs.reportEnabled && prefs.boundPhone.isBlank()) {
            // 旧版本升级：旧的服务器/令牌配置不再可用，关闭旧排程并重新走手机号绑定。
            prefs.reportEnabled = false
            ReportScheduler.cancel(this)
        }
        val guideMode = handleSetupGuide()
        updateReportCard()
        if (guideMode == SetupGuideMode.NONE || guideMode == SetupGuideMode.UPDATE_SUMMARY) {
            checkPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStats()
        updateReportCard()
        if (prefs.reportEnabled && prefs.boundPhone.isNotBlank()) {
            ReportScheduler.schedule(this)
            maybeCatchUpToday()
        }
    }

    private fun handleSetupGuide(): SetupGuideMode {
        val mode = SetupGuidePolicy.modeFor(
            SetupState(
                lastSeenVersionCode = prefs.lastSeenVersionCode,
                currentVersionCode = BuildConfig.VERSION_CODE,
                bound = prefs.boundPhone.isNotBlank(),
                hasCallLogPermission = hasCallLogPermission(),
                scheduled = prefs.scheduledSlots.isNotBlank()
            )
        )
        when (mode) {
            SetupGuideMode.FULL_GUIDE,
            SetupGuideMode.UPDATE_NEEDS_ACTION ->
                startActivity(Intent(this, SetupGuideActivity::class.java))

            SetupGuideMode.UPDATE_SUMMARY -> {
                prefs.lastSeenVersionCode = BuildConfig.VERSION_CODE
                showUpdateSummaryDialog()
            }

            SetupGuideMode.NONE -> Unit
        }
        return mode
    }

    private fun showUpdateSummaryDialog() {
        val name = prefs.boundDisplayName.ifBlank { prefs.boundUsername }
        val slots = ReportScheduler.activeSlots(prefs).joinToString("、") { it.label }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.setup_update_title)
            .setMessage(getString(R.string.setup_update_summary_message, name, slots))
            .setPositiveButton(R.string.setup_open_guide) { _, _ ->
                openSetupGuide()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun maybeCatchUpToday() {
        if (!hasCallLogPermission()) return
        val now = System.currentTimeMillis()
        val cooldownMs = 30 * 60 * 1000L
        if (now - lastAutoSyncAttemptMs < cooldownMs) return
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        prefs.purgePendingExcept(today)
        val slots = ReportScheduler.activeSlots(prefs)
        val nowMinute = Calendar.getInstance().let {
            it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
        }
        val done = slots
            .filter { prefs.isSlotDoneToday(it.label, today) }
            .map { it.label }
            .toSet()
        val missing = TodayOnlyPolicy.latestMissingSlot(slots, nowMinute, done) ?: return
        lastAutoSyncAttemptMs = now
        ReportWorker.enqueueAutomatic(this, missing)
        binding.reportCard.tvUploadStatus.setText(R.string.report_uploading)
    }

    private fun initViews() {
        setSupportActionBar(binding.toolbar)
        binding.btnLocalStats.setOnClickListener {
            startActivity(Intent(this, LocalStatsActivity::class.java))
        }
        binding.reportCard.root.setOnClickListener { openSetupGuide() }
        binding.reportCard.btnSetup.setOnClickListener { openSetupGuide() }
    }

    private fun openSetupGuide() {
        startActivity(Intent(this, SetupGuideActivity::class.java))
    }

    private fun observeUploadWork() {
        WorkManager.getInstance(this)
            .getWorkInfosByTagLiveData(ReportWorker.TAG)
            .observe(this) { infos ->
                val running = infos?.any {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING
                } == true
                if (running) {
                    binding.reportCard.tvUploadStatus.setText(R.string.report_uploading)
                } else {
                    updateReportCard()
                }
            }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
            }
        }
    }

    private fun render(state: MainUiState) {
        binding.tvOutgoingCount.text = state.summary.outgoing.toString()
        binding.tvIncomingCount.text = state.summary.incoming.toString()
        binding.tvTotalCount.text = state.summary.total.toString()
        binding.tvStatus.text = statusText(state)
    }

    private fun statusText(state: MainUiState): String = when {
        permissionDenied -> getString(R.string.permission_denied)
        !hasCallLogPermission() -> getString(R.string.permission_required)
        state.updatedDate.isEmpty() -> getString(R.string.waiting_permission)
        else -> getString(R.string.updated_today, state.updatedDate)
    }

    private fun updateReportCard() {
        val bound = prefs.boundPhone.isNotBlank()
        val account = if (bound) {
            val name = prefs.boundDisplayName.ifBlank { prefs.boundUsername }
            val store = prefs.boundStoreName
            if (store.isBlank()) {
                getString(
                    R.string.report_account_bound_short,
                    name,
                    maskPhone(prefs.boundPhone)
                )
            } else {
                getString(
                    R.string.report_account_bound,
                    name,
                    store,
                    maskPhone(prefs.boundPhone)
                )
            }
        } else {
            getString(R.string.report_status_unbound)
        }
        binding.reportCard.tvReportAccount.text = account

        val slots = ReportScheduler.activeSlots(prefs)
        renderSlotTimeline(slots)

        val needsSetup = !bound || !prefs.reportEnabled || !hasCallLogPermission()
        binding.reportCard.btnSetup.isVisible = needsSetup
        binding.reportCard.btnSetup.setText(
            if (bound) R.string.report_setup_action else R.string.report_setup_start
        )

        val base = if (prefs.reportEnabled) {
            val labels = slots.joinToString("、") { it.label }
            getString(
                R.string.report_status_enabled,
                if (labels.isEmpty()) "—" else labels,
                slots.size
            )
        } else {
            getString(R.string.report_status_disabled)
        }
        val last = prefs.lastReportStatus
        binding.reportCard.tvUploadStatus.text = if (last.isBlank()) {
            base
        } else {
            base + "\n" + getString(R.string.report_status_last, last)
        }
    }

    private fun renderSlotTimeline(slots: List<ReportSlots.Slot>) {
        val container = binding.reportCard.slotTimeline
        container.removeAllViews()
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val nowMinute = Calendar.getInstance().let {
            it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
        }
        slots.forEachIndexed { index, slot ->
            val item = ItemUploadSlotBinding.inflate(layoutInflater, container, false)
            item.tvSlotTime.text = slot.label
            val done = prefs.isSlotDoneToday(slot.label, today)
            val (statusRes, bgRes, textRes) = when {
                done -> Triple(
                    R.string.slot_done,
                    R.color.incoming_chip_bg,
                    R.color.incoming_color
                )
                nowMinute >= slot.minuteOfDay -> Triple(
                    R.string.slot_late,
                    R.color.outgoing_chip_bg,
                    R.color.outgoing_color
                )
                else -> Triple(
                    R.string.slot_pending,
                    R.color.surface_container_high,
                    R.color.on_surface_variant
                )
            }
            item.tvSlotStatus.setText(statusRes)
            item.root.setCardBackgroundColor(getColor(bgRes))
            item.tvSlotTime.setTextColor(getColor(textRes))
            item.tvSlotStatus.setTextColor(getColor(textRes))
            if (index == slots.lastIndex) {
                (item.root.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                    params.marginEnd = 0
                    item.root.layoutParams = params
                }
            }
            container.addView(item.root)
        }
    }

    private fun maskPhone(phone: String): String =
        if (phone.length == 11) "${phone.take(3)}****${phone.takeLast(4)}" else phone

    private fun checkPermissions() {
        if (hasCallLogPermission()) {
            refreshStats()
            return
        }
        binding.tvStatus.setText(R.string.permission_required)
        when {
            settingsStore.callLogPermissionAsked &&
                !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG) -> {
                showPermissionSettingsDialog()
            }
            settingsStore.callLogPermissionAsked -> showPermissionRationaleDialog()
            else -> requestCallLogPermission()
        }
    }

    private fun requestCallLogPermission() {
        settingsStore.callLogPermissionAsked = true
        permissionsLauncher.launch(arrayOf(Manifest.permission.READ_CALL_LOG))
    }

    private fun showPermissionRationaleDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.permission_rationale_title)
            .setMessage(R.string.permission_rationale_message)
            .setPositiveButton(R.string.continue_label) { _, _ -> requestCallLogPermission() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showPermissionSettingsDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.permission_rationale_title)
            .setMessage(R.string.permission_settings_message)
            .setPositiveButton(R.string.go_to_settings) { _, _ ->
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun refreshStats() {
        permissionDenied = false
        if (!hasCallLogPermission()) {
            binding.tvStatus.setText(R.string.permission_required)
            return
        }
        viewModel.refresh()
    }

    private fun hasCallLogPermission(): Boolean = ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.READ_CALL_LOG
    ) == PackageManager.PERMISSION_GRANTED
}
