package com.example.callcounter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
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
import com.example.callcounter.data.model.CallDayStats
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.databinding.ActivityMainBinding
import com.example.callcounter.databinding.ItemPeriodDetailRowBinding
import com.example.callcounter.di.AppContainer
import com.example.callcounter.domain.SetupGuideMode
import com.example.callcounter.domain.SetupGuidePolicy
import com.example.callcounter.domain.SetupState
import com.example.callcounter.domain.StatsViewMode
import com.example.callcounter.domain.TodayOnlyPolicy
import com.example.callcounter.ui.main.MainUiEvent
import com.example.callcounter.ui.main.MainUiState
import com.example.callcounter.ui.main.MainViewModel
import com.example.callcounter.util.NotificationHelper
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
 * 视图层：把用户操作转成 ViewModel 调用、把 state 映射到控件、处理 Android 权限与通知。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var notificationHelper: NotificationHelper
    private lateinit var prefs: PrefsHelper

    private val container: AppContainer by lazy { (application as CallPulseApp).container }

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory(
            repository = container.statsRepository,
            settingsStore = container.settingsStore
        )
    }

    private var lastRenderedDaily: List<CallDayStats> = emptyList()
    private var permissionDenied = false
    private var lastAutoSyncAttemptMs = 0L

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.READ_CALL_LOG] == true) {
            permissionDenied = false
            requestNotificationPermissionIfNeeded()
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

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 拒绝后不打断用户，达到目标时再引导去设置 */ }

    private val settingsStore
        get() = container.settingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PrefsHelper(this)
        notificationHelper = NotificationHelper(this)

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
                startActivity(Intent(this, SetupGuideActivity::class.java))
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
        binding.toolbar.setNavigationOnClickListener {
            binding.scrollView.smoothScrollTo(0, 0)
        }
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_settings -> {
                    binding.scrollView.smoothScrollTo(0, binding.settingsCard.root.top)
                    true
                }
                R.id.action_guide -> {
                    startActivity(Intent(this, SetupGuideActivity::class.java))
                    true
                }
                else -> false
            }
        }

        binding.viewModeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            viewModel.selectMode(
                when (checkedId) {
                    binding.btnWeekView.id -> StatsViewMode.WEEK
                    binding.btnMonthView.id -> StatsViewMode.MONTH
                    else -> StatsViewMode.DAY
                }
            )
        }

        binding.settingsCard.btnSave.setOnClickListener {
            viewModel.saveSettings(
                rawTarget = binding.settingsCard.etTarget.text.toString(),
                rawDedupMinutes = binding.settingsCard.etDedup.text.toString(),
                filterShortNumbers = binding.settingsCard.switchFilterShort.isChecked
            )
        }
        binding.btnRefresh.setOnClickListener { refreshStats() }
        binding.reportCard.btnSetup.setOnClickListener {
            startActivity(Intent(this, SetupGuideActivity::class.java))
        }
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
                launch { viewModel.settings.collect(::renderSettings) }
                launch { viewModel.events.collect(::handleEvent) }
            }
        }
    }

    private fun render(state: MainUiState) {
        binding.tvTotalCount.text = state.summary.total.toString()
        binding.tvIncomingCount.text = state.summary.incoming.toString()
        binding.tvOutgoingCount.text = state.summary.outgoing.toString()
        binding.btnRefresh.isEnabled = !state.loading

        syncModeSelection(state.mode)

        val isDayMode = state.mode == StatsViewMode.DAY
        if (isDayMode) {
            binding.tvPeriodTitle.setText(R.string.today_total)
            binding.progressTarget.isVisible = true
            binding.tvTargetInfo.isVisible = true
            binding.progressTarget.progress = state.progressPercent
            binding.tvTargetInfo.text = getString(
                R.string.target_progress,
                state.summary.total,
                state.settings.targetCount
            )
        } else {
            binding.tvPeriodTitle.setText(
                if (state.mode == StatsViewMode.WEEK) R.string.week_total else R.string.month_total
            )
            binding.progressTarget.isVisible = false
            binding.tvTargetInfo.isVisible = false
        }

        binding.tvStatus.text = statusText(state)
        renderPeriodDetails(state)
    }

    private fun renderSettings(settings: UserSettings) {
        val target = settings.targetCount.toString()
        if (binding.settingsCard.etTarget.text?.toString() != target) {
            binding.settingsCard.etTarget.setText(target)
        }
        val dedup = settings.dedupMinutes.toString()
        if (binding.settingsCard.etDedup.text?.toString() != dedup) {
            binding.settingsCard.etDedup.setText(dedup)
        }
        binding.settingsCard.switchFilterShort.isChecked = settings.filterShortNumbers
    }

    private fun handleEvent(event: MainUiEvent) {
        when (event) {
            is MainUiEvent.TargetReached -> {
                if (!notificationHelper.sendTargetReachedNotification(event.total)) {
                    showNotificationSettingsDialog()
                }
            }
            MainUiEvent.SettingsSaved ->
                Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
        }
    }

    private fun syncModeSelection(mode: StatsViewMode) {
        val checkedId = when (mode) {
            StatsViewMode.DAY -> binding.btnDayView.id
            StatsViewMode.WEEK -> binding.btnWeekView.id
            StatsViewMode.MONTH -> binding.btnMonthView.id
        }
        if (binding.viewModeGroup.checkedButtonId != checkedId) {
            binding.viewModeGroup.check(checkedId)
        }
    }

    private fun statusText(state: MainUiState): String = when {
        permissionDenied -> getString(R.string.permission_denied)
        !hasCallLogPermission() -> getString(R.string.permission_required)
        state.updatedDate.isEmpty() -> getString(R.string.waiting_permission)
        state.mode == StatsViewMode.DAY -> getString(R.string.updated_today, state.updatedDate)
        state.mode == StatsViewMode.WEEK -> getString(R.string.updated_week)
        else -> getString(R.string.updated_month)
    }

    private fun renderPeriodDetails(state: MainUiState) {
        val showDetails = state.mode != StatsViewMode.DAY
        binding.periodDetails.root.isVisible = showDetails
        if (!showDetails) {
            lastRenderedDaily = emptyList()
            return
        }
        binding.periodDetails.tvDetailTotalSum.text = state.summary.total.toString()
        binding.periodDetails.tvDetailIncomingSum.text = state.summary.incoming.toString()
        binding.periodDetails.tvDetailOutgoingSum.text = state.summary.outgoing.toString()
        if (state.daily == lastRenderedDaily) return
        lastRenderedDaily = state.daily

        val rows = binding.periodDetails.periodDetailsRows
        rows.removeAllViews()
        state.daily.forEachIndexed { index, day ->
            val row = ItemPeriodDetailRowBinding.inflate(layoutInflater, rows, false)
            row.tvDate.text = day.date
            row.tvTotal.text = day.total.toString()
            row.tvIncoming.text = day.incoming.toString()
            row.tvOutgoing.text = day.outgoing.toString()
            rows.addView(row.root)
            if (index < state.daily.lastIndex) {
                val divider = View(this).apply {
                    setBackgroundColor(getColor(R.color.detail_divider))
                }
                rows.addView(divider, LinearLayout.LayoutParams(-1, 1))
            }
        }
    }

    private fun updateReportCard() {
        val bound = prefs.boundPhone.isNotBlank()
        binding.reportCard.tvReportAccount.text = if (bound) {
            val name = prefs.boundDisplayName.ifBlank { prefs.boundUsername }
            val store = prefs.boundStoreName
            if (store.isBlank()) {
                getString(R.string.report_account_bound_short, name, prefs.boundPhone)
            } else {
                getString(R.string.report_account_bound, name, store, prefs.boundPhone)
            }
        } else {
            getString(R.string.report_status_unbound)
        }
        binding.reportCard.btnSetup.setText(
            if (bound) R.string.report_setup_action else R.string.report_setup_start
        )

        val base = if (prefs.reportEnabled) {
            val slots = ReportScheduler.activeSlots(prefs)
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

    private fun checkPermissions() {
        if (hasCallLogPermission()) {
            requestNotificationPermissionIfNeeded()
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

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (hasNotificationPermission() || settingsStore.notificationPermissionAsked) return
        settingsStore.notificationPermissionAsked = true
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun showNotificationSettingsDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.notification_rationale_title)
            .setMessage(R.string.notification_settings_message)
            .setPositiveButton(R.string.go_to_settings) { _, _ ->
                startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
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

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
}
