package com.example.callcounter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.callcounter.data.model.AppUpdateInfo
import com.example.callcounter.data.model.ScopeOverview
import com.example.callcounter.databinding.ActivityMainBinding
import com.example.callcounter.databinding.DialogAppUpdateProgressBinding
import com.example.callcounter.databinding.DialogTargetBinding
import com.example.callcounter.databinding.ItemUploadSlotBinding
import com.example.callcounter.databinding.ViewScopeVolumeCardBinding
import com.example.callcounter.di.AppContainer
import com.example.callcounter.domain.AppUpdateAction
import com.example.callcounter.domain.AppUpdatePolicy
import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.domain.ScopeCardKind
import com.example.callcounter.domain.ScopeNotice
import com.example.callcounter.domain.ScopeVolumePolicy
import com.example.callcounter.domain.SetupGuideMode
import com.example.callcounter.domain.SetupGuidePolicy
import com.example.callcounter.domain.SetupState
import com.example.callcounter.domain.StatsViewMode
import com.example.callcounter.domain.TodayOnlyPolicy
import com.example.callcounter.net.ApkDownloadResult
import com.example.callcounter.net.ApkDownloader
import com.example.callcounter.net.ReportClient
import com.example.callcounter.ui.celebration.CelebrationOverlay
import com.example.callcounter.ui.main.MainUiEvent
import com.example.callcounter.ui.main.MainUiState
import com.example.callcounter.ui.main.MainViewModel
import com.example.callcounter.ui.main.ScopeOverviewUiState
import com.example.callcounter.util.DeviceSettingsHelper
import com.example.callcounter.util.NotificationHelper
import com.example.callcounter.util.PrefsHelper
import com.example.callcounter.work.ReportScheduler
import com.example.callcounter.work.ReportWorker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
    private lateinit var notificationHelper: NotificationHelper
    private lateinit var celebrationOverlay: CelebrationOverlay

    private val container: AppContainer by lazy { (application as CallPulseApp).container }

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory(
            repository = container.statsRepository,
            settingsStore = container.settingsStore,
            overviewRepository = container.scopeOverviewRepository
        )
    }

    private var permissionDenied = false
    private var lastAutoSyncAttemptMs = 0L
    private var uploadRunning = false
    private var updateCheckRunning = false
    private var updateDialog: AlertDialog? = null
    private var pendingInstallApk: File? = null
    private var pendingUpdateInfo: AppUpdateInfo? = null
    private var awaitingInstallPermissionResult = false

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        awaitingInstallPermissionResult = false
        val apk = pendingInstallApk
        val info = pendingUpdateInfo
        if (apk != null && apk.exists() && canInstallUnknownApps()) {
            launchApkInstaller(apk)
        } else if (info != null) {
            showDownloadErrorDialog(
                info,
                getString(R.string.app_update_install_permission_message)
            )
        }
    }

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
        celebrationOverlay = CelebrationOverlay(this)
        initViews()
        observeUploadWork()
        observeViewModel()
        if (prefs.reportEnabled && !prefs.hasDeviceBinding()) {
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
        viewModel.refreshScopeOverview()
        if (prefs.reportEnabled && prefs.hasDeviceBinding()) {
            ReportScheduler.schedule(this)
            maybeCatchUpToday()
            checkAppUpdateIfNeeded()
        }
    }

    override fun onDestroy() {
        updateDialog?.dismiss()
        updateDialog = null
        celebrationOverlay.destroy()
        super.onDestroy()
    }

    private fun handleSetupGuide(): SetupGuideMode {
        val mode = SetupGuidePolicy.modeFor(
            SetupState(
                lastSeenVersionCode = prefs.lastSeenVersionCode,
                currentVersionCode = BuildConfig.VERSION_CODE,
                bound = prefs.hasDeviceBinding(),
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
        binding.btnEditTarget.setOnClickListener { showTargetDialog() }
        binding.reportCard.root.setOnClickListener { openSetupGuide() }
        binding.reportCard.btnSetup.setOnClickListener { openSetupGuide() }
        binding.reportCard.btnReupload.setOnClickListener { reuploadNow() }
        binding.scopeCard.btnScopeRefresh.setOnClickListener {
            viewModel.refreshScopeOverview(force = true)
        }
        binding.scopeCard.btnScopeRetry.setOnClickListener {
            viewModel.refreshScopeOverview(force = true)
        }
        binding.scopeCard.btnScopeRebind.setOnClickListener { openSetupGuide() }
        binding.scopeCard.btnScopeDetail.setOnClickListener {
            startActivity(Intent(this, ScopeVolumeActivity::class.java))
        }
    }

    private fun reuploadNow() {
        if (uploadRunning) return
        if (!prefs.hasDeviceBinding()) {
            binding.reportCard.tvUploadStatus.setText(R.string.report_status_unbound)
            return
        }
        if (!hasCallLogPermission()) {
            binding.reportCard.tvUploadStatus.setText(R.string.report_status_no_permission)
            return
        }
        refreshStats()
        uploadRunning = true
        binding.reportCard.btnReupload.isEnabled = false
        binding.reportCard.tvUploadStatus.setText(R.string.report_uploading)
        ReportWorker.enqueueNow(this)
    }

    private fun showTargetDialog() {
        val dialogBinding = DialogTargetBinding.inflate(layoutInflater)
        val current = viewModel.state.value.settings.targetCount
        dialogBinding.etTarget.setText(current.toString())
        dialogBinding.etTarget.setSelection(dialogBinding.etTarget.text?.length ?: 0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.target_hint)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.save) { _, _ ->
                viewModel.saveTarget(dialogBinding.etTarget.text?.toString() ?: "")
                Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openSetupGuide() {
        startActivity(Intent(this, SetupGuideActivity::class.java))
    }

    private fun observeUploadWork() {
        WorkManager.getInstance(this)
            .getWorkInfosByTagLiveData(ReportWorker.TAG_ONESHOT)
            .observe(this) { infos ->
                val running = infos?.any {
                    it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING
                } == true
                uploadRunning = running
                binding.reportCard.btnReupload.isEnabled = !running
                if (running) {
                    binding.reportCard.tvUploadStatus.setText(R.string.report_uploading)
                } else {
                    refreshStats()
                    updateReportCard()
                    maybeShowCachedAppUpdate()
                }
            }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
                launch { viewModel.events.collect(::handleEvent) }
            }
        }
    }

    private fun render(state: MainUiState) {
        binding.tvOutgoingCount.text = state.summary.outgoing.toString()
        binding.tvIncomingCount.text = state.summary.incoming.toString()
        binding.tvTotalCount.text = state.summary.total.toString()
        binding.tvStatus.text = statusText(state)
        renderScopeCard(state.scopeOverview)

        val isDayMode = state.mode == StatsViewMode.DAY
        binding.progressTarget.isVisible = isDayMode
        binding.tvTargetInfo.isVisible = isDayMode
        binding.btnEditTarget.isVisible = isDayMode
        if (isDayMode) {
            binding.progressTarget.setProgressCompat(state.progressPercent, true)
            binding.tvTargetInfo.text = getString(
                R.string.target_progress,
                state.summary.total,
                state.settings.targetCount
            )
        }
    }

    private fun handleEvent(event: MainUiEvent) {
        when (event) {
            is MainUiEvent.TargetReached -> {
                val notified = notificationHelper.sendTargetReachedNotification(event.total)
                celebrationOverlay.show(event.total) {
                    if (!notified) showNotificationSettingsDialog()
                }
            }
        }
    }

    private fun renderScopeCard(state: ScopeOverviewUiState) {
        val card = binding.scopeCard
        card.cardScopeVolume.isVisible = state.visible
        if (!state.visible) return

        val data = state.data
        val role = data?.role?.takeIf { it.isNotBlank() } ?: prefs.boundRole
        val kind = ScopeVolumePolicy.cardKind(role)
        card.ivScopeIcon.setImageResource(
            if (kind == ScopeCardKind.TEAM) R.drawable.ic_groups else R.drawable.ic_store
        )
        card.tvScopeTitle.setText(
            if (kind == ScopeCardKind.TEAM) {
                R.string.scope_card_team_title
            } else {
                R.string.scope_card_store_title
            }
        )
        val scopeLabel = when {
            kind == ScopeCardKind.TEAM -> getString(R.string.scope_card_team_label)
            !data?.scopeLabel.isNullOrBlank() -> data!!.scopeLabel
            else -> prefs.boundStoreName
        }
        card.tvScopeSubtitle.text = getString(R.string.scope_card_subtitle, scopeLabel)

        card.progressScope.isVisible = state.loading
        card.tvScopeStateTitle.isVisible = false
        card.tvScopeStateDesc.isVisible = false
        card.layoutScopeBody.isVisible = false
        card.layoutScopeActions.isVisible = false
        card.btnScopeRetry.isVisible = false
        card.btnScopeRebind.isVisible = false
        card.tvScopeMissing.isVisible = false
        card.btnScopeDetail.isVisible = false

        if (data != null) {
            renderScopeData(card, state, data, role)
            return
        }
        if (state.loading) {
            card.tvScopeStateTitle.setText(R.string.scope_loading)
            card.tvScopeStateTitle.isVisible = true
            return
        }
        card.progressScope.isVisible = false
        card.tvScopeStateTitle.setText(R.string.scope_error_title)
        card.tvScopeStateTitle.isVisible = true
        card.tvScopeStateDesc.text = if (
            state.errorCode.isBlank() || state.errorCode == "NETWORK_ERROR"
        ) {
            getString(R.string.scope_error_desc)
        } else {
            state.error.ifBlank { getString(R.string.scope_error_desc) }
        }
        card.tvScopeStateDesc.isVisible = true
        card.layoutScopeActions.isVisible = true
        card.btnScopeRetry.isVisible = true
        card.btnScopeRetry.setText(R.string.scope_action_retry)
        card.btnScopeRebind.isVisible = true
    }

    private fun renderScopeData(
        card: ViewScopeVolumeCardBinding,
        state: ScopeOverviewUiState,
        data: ScopeOverview,
        role: String
    ) {
        if (ScopeVolumePolicy.isNoStoreDegrade(role, data.scopeKind)) {
            card.progressScope.isVisible = false
            card.tvScopeStateTitle.setText(R.string.scope_no_store_title)
            card.tvScopeStateTitle.isVisible = true
            card.tvScopeStateDesc.setText(R.string.scope_no_store_desc)
            card.tvScopeStateDesc.isVisible = true
            card.layoutScopeActions.isVisible = true
            card.btnScopeRetry.isVisible = true
            card.btnScopeRetry.setText(R.string.scope_action_refresh)
            card.btnScopeRebind.isVisible = false
            return
        }
        card.layoutScopeBody.isVisible = true
        card.tvScopeTotal.text = data.totalCallOutgoing.toString()
        card.tvScopeIncoming.text = data.totalCallIncoming.toString()
        card.tvScopeReported.text = getString(
            R.string.scope_reported_value,
            data.reportedTotal,
            data.staffTotal
        )
        card.tvScopeShares.text = getString(R.string.scope_shares_value, data.totalAuntShare)
        val updated = formatClock(data.fetchedAtMillis)
        card.tvScopeUpdated.text = if (state.stale) {
            getString(R.string.scope_offline_banner, updated)
        } else {
            getString(R.string.scope_updated_at, updated)
        }

        val notice = ScopeVolumePolicy.noticeOf(data.noticeCode)
        val noticeText = when {
            notice == ScopeNotice.NO_TEAM_MEMBERS -> getString(R.string.scope_no_team_desc)
            data.reportedTotal == 0 && data.staffTotal > 0 ->
                getString(R.string.scope_missing_line_empty, data.staffTotal)
            data.missingTotal > 0 && data.missingNames.isNotEmpty() -> {
                val preview = ScopeVolumePolicy.namePreview(data.missingNames, 3)
                val names = if (data.missingNames.size > 3) {
                    preview + getString(R.string.scope_missing_etc)
                } else {
                    preview
                }
                getString(R.string.scope_missing_line, data.missingTotal, names)
            }
            else -> null
        }
        if (noticeText != null) {
            card.tvScopeMissing.text = noticeText
            card.tvScopeMissing.setTextColor(
                getColor(
                    if (notice == ScopeNotice.NO_TEAM_MEMBERS || state.stale) {
                        R.color.on_surface_variant
                    } else {
                        R.color.secondary
                    }
                )
            )
            card.tvScopeMissing.isVisible = true
        }
        card.btnScopeDetail.isVisible = true
    }

    private fun formatClock(millis: Long): String {
        if (millis <= 0L) return "—"
        return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))
    }

    private fun statusText(state: MainUiState): String = when {
        permissionDenied -> getString(R.string.permission_denied)
        !hasCallLogPermission() -> getString(R.string.permission_required)
        state.updatedDate.isEmpty() -> getString(R.string.waiting_permission)
        else -> getString(R.string.updated_today, state.updatedDate)
    }

    private fun updateReportCard() {
        val bound = prefs.hasDeviceBinding()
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
        binding.reportCard.btnReupload.isVisible = bound && hasCallLogPermission()
        binding.reportCard.btnReupload.isEnabled = !uploadRunning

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
        val code = prefs.lastReportCode
        binding.reportCard.tvUploadStatus.text = if (last.isBlank()) {
            base
        } else {
            val statusLine = if (code.isNotBlank() && code != "OK") {
                getString(R.string.report_status_last_with_code, last, code)
            } else {
                getString(R.string.report_status_last, last)
            }
            base + "\n" + statusLine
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
                if (!DeviceSettingsHelper.openNotificationSettings(this)) {
                    Toast.makeText(this, R.string.setup_open_failed, Toast.LENGTH_SHORT).show()
                }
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

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkAppUpdateIfNeeded() {
        val cached = prefs.cachedAppUpdate
        if (cached != null) {
            maybeShowAppUpdateDialog(cached)
        }
        if (updateCheckRunning || !prefs.hasDeviceBinding()) return
        val now = System.currentTimeMillis()
        val cooldownMs = 4 * 60 * 60 * 1000L
        if (now - prefs.lastUpdateCheckAt < cooldownMs) return
        val token = prefs.deviceToken
        if (token.isBlank()) return

        updateCheckRunning = true
        val prevOnlyWorkHours = prefs.onlyWorkHours
        val prevWorkStart = prefs.workStart
        val prevWorkEnd = prefs.workEnd
        val prevReportTimes = prefs.reportTimes

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ReportClient.fetchConfig(
                    deviceToken = token,
                    appVersion = BuildConfig.VERSION_NAME,
                    appVersionCode = BuildConfig.VERSION_CODE
                )
            }
            updateCheckRunning = false
            if (!result.success) return@launch

            prefs.lastUpdateCheckAt = System.currentTimeMillis()
            prefs.applyUploadConfig(
                slots = result.slots,
                workStart = result.workStart,
                workEnd = result.workEnd,
                onlyWorkHours = result.onlyWorkHours
            )
            if (result.role.isNotBlank()) {
                prefs.boundRole = result.role
                prefs.boundRoleLabel = result.roleLabel
            }
            prefs.cachedAppUpdate = result.appUpdate
            prefs.lastConfigRefreshDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

            val configChanged = prevOnlyWorkHours != prefs.onlyWorkHours ||
                prevWorkStart != prefs.workStart ||
                prevWorkEnd != prefs.workEnd ||
                prevReportTimes != prefs.reportTimes
            if (configChanged) {
                ReportScheduler.schedule(this@MainActivity)
                refreshStats()
                updateReportCard()
            }
            result.appUpdate?.let(::maybeShowAppUpdateDialog)
        }
    }

    private fun maybeShowCachedAppUpdate() {
        prefs.cachedAppUpdate?.let(::maybeShowAppUpdateDialog)
    }

    private fun maybeShowAppUpdateDialog(info: AppUpdateInfo) {
        if (isFinishing || isDestroyed || awaitingInstallPermissionResult) return
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val action = AppUpdatePolicy.evaluate(
            currentVersionCode = BuildConfig.VERSION_CODE,
            info = info,
            dismissedVersionCode = prefs.updateDismissedVersionCode,
            dismissedDate = prefs.updateDismissedDate,
            today = today
        )
        if (action == AppUpdateAction.NONE) return
        if (updateDialog?.isShowing == true) return

        val force = action == AppUpdateAction.FORCE
        val versionLabel = info.latestVersion.ifBlank { "v${info.latestVersionCode}" }
        val title = getString(
            if (force) R.string.app_update_force_title else R.string.app_update_title,
            versionLabel
        )
        val message = info.releaseNotes.ifBlank {
            getString(R.string.app_update_default_message)
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(!force)
            .setPositiveButton(R.string.app_update_action_now) { _, _ ->
                startInAppUpdateDownload(info)
            }
        if (!force) {
            builder.setNegativeButton(R.string.app_update_action_later) { _, _ ->
                prefs.updateDismissedVersionCode = info.latestVersionCode
                prefs.updateDismissedDate = today
            }
        }
        updateDialog = builder.create().also { dialog ->
            dialog.setOnDismissListener { updateDialog = null }
            dialog.show()
        }
    }

    private fun startInAppUpdateDownload(info: AppUpdateInfo) {
        if (!AppUpdatePolicy.isSafeDownloadUrl(info.downloadUrl)) {
            Toast.makeText(this, R.string.app_update_open_failed, Toast.LENGTH_LONG).show()
            return
        }
        pendingUpdateInfo = info
        val progressBinding = DialogAppUpdateProgressBinding.inflate(layoutInflater)
        progressBinding.progressUpdateDownload.isIndeterminate = false
        progressBinding.progressUpdateDownload.setProgressCompat(0, false)
        progressBinding.tvUpdateProgressPercent.text = getString(R.string.app_update_progress_percent, 0)

        val versionLabel = info.latestVersion.ifBlank { "v${info.latestVersionCode}" }
        val progressDialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.app_update_title, versionLabel))
            .setView(progressBinding.root)
            .setCancelable(false)
            .create()
        updateDialog?.dismiss()
        updateDialog = progressDialog
        progressDialog.setOnDismissListener {
            if (updateDialog === progressDialog) updateDialog = null
        }
        progressDialog.show()

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ApkDownloader.download(
                    context = applicationContext,
                    url = info.downloadUrl,
                    expectedSha256 = info.apkSha256,
                    onProgress = { percent ->
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed && progressDialog.isShowing) {
                                if (percent < 0) {
                                    progressBinding.progressUpdateDownload.isIndeterminate = true
                                    progressBinding.tvUpdateProgressPercent.text = ""
                                } else {
                                    progressBinding.progressUpdateDownload.isIndeterminate = false
                                    progressBinding.progressUpdateDownload.setProgressCompat(
                                        percent,
                                        true
                                    )
                                    progressBinding.tvUpdateProgressPercent.text = getString(
                                        R.string.app_update_progress_percent,
                                        percent
                                    )
                                }
                            }
                        }
                    }
                )
            }
            if (isFinishing || isDestroyed) return@launch
            progressDialog.dismiss()
            when (result) {
                is ApkDownloadResult.Success -> {
                    pendingInstallApk = result.apkFile
                    if (canInstallUnknownApps()) {
                        launchApkInstaller(result.apkFile)
                    } else {
                        showInstallPermissionDialog()
                    }
                }
                is ApkDownloadResult.Failure -> showDownloadErrorDialog(info, result.message)
            }
        }
    }

    private fun showDownloadErrorDialog(info: AppUpdateInfo, message: String) {
        if (isFinishing || isDestroyed) return
        val force = info.minVersionCode > 0 && BuildConfig.VERSION_CODE < info.minVersionCode
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.app_update_download_failed_title)
            .setMessage(message)
            .setCancelable(!force)
            .setPositiveButton(R.string.app_update_action_retry) { _, _ ->
                startInAppUpdateDownload(info)
            }
            .setNeutralButton(R.string.app_update_action_browser) { _, _ ->
                openUpdateDownload(info.downloadUrl)
            }
        if (!force) {
            builder.setNegativeButton(R.string.cancel, null)
        }
        updateDialog = builder.create().also { dialog ->
            dialog.setOnDismissListener { if (updateDialog === dialog) updateDialog = null }
            dialog.show()
        }
    }

    private fun showInstallPermissionDialog() {
        if (isFinishing || isDestroyed) return
        val info = pendingUpdateInfo
        val force = info != null &&
            info.minVersionCode > 0 &&
            BuildConfig.VERSION_CODE < info.minVersionCode
        updateDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.app_update_install_permission_title)
            .setMessage(R.string.app_update_install_permission_message)
            .setCancelable(!force)
            .setPositiveButton(R.string.app_update_install_permission_action) { _, _ ->
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                awaitingInstallPermissionResult = true
                runCatching { installPermissionLauncher.launch(intent) }.onFailure {
                    awaitingInstallPermissionResult = false
                    pendingUpdateInfo?.let { target -> openUpdateDownload(target.downloadUrl) }
                }
            }
            .setNegativeButton(R.string.app_update_action_browser) { _, _ ->
                pendingUpdateInfo?.let { target -> openUpdateDownload(target.downloadUrl) }
            }
            .create()
            .also { dialog ->
                dialog.setOnDismissListener { if (updateDialog === dialog) updateDialog = null }
                dialog.show()
            }
    }

    private fun canInstallUnknownApps(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()

    private fun launchApkInstaller(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            this,
            "$packageName.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }.onFailure {
            pendingUpdateInfo?.let { info -> openUpdateDownload(info.downloadUrl) }
                ?: Toast.makeText(this, R.string.app_update_open_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun openUpdateDownload(url: String) {
        if (!AppUpdatePolicy.isSafeDownloadUrl(url)) {
            Toast.makeText(this, R.string.app_update_open_failed, Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(this, R.string.app_update_open_failed, Toast.LENGTH_LONG).show()
        }
    }
}
