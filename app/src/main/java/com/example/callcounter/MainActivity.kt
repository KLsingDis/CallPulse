package com.example.callcounter

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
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
import com.example.callcounter.di.AppContainer
import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.domain.StatsViewMode
import com.example.callcounter.ui.main.MainUiEvent
import com.example.callcounter.ui.main.MainUiState
import com.example.callcounter.ui.main.MainViewModel
import com.example.callcounter.util.NotificationHelper
import com.example.callcounter.util.PrefsHelper
import com.example.callcounter.work.ReportScheduler
import com.example.callcounter.work.ReportWorker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * 纯视图层：只做三件事——把用户操作转成 ViewModel 调用、把 state 映射到控件、处理 Android 权限与通知。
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
        loadUploadSettings()
        observeUploadWork()
        observeViewModel()
        if (viewModel.onboardingSeen) {
            checkPermissions()
        } else {
            binding.root.post { showOnboarding(firstLaunch = true) }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStats()
        updateUploadStatus()
        // 2026-12-01 修：冷启动/升级后要重排闹钟。
        // 原实现只在「点保存」时调 schedule()，于是「装上 → 填好 → 忘了点保存」
        // 或「系统清理了闹钟」之后，就永远不再上报，且没有任何提示。
        // 每次回到前台重排一次是幂等的（schedule 内部先 cancel 再 set）。
        if (prefs.reportEnabled) {
            ReportScheduler.schedule(this)
            maybeAutoSyncOnResume()
        }
    }

    private fun maybeAutoSyncOnResume() {
        val person = prefs.personName.trim()
        if (person.isEmpty()) return
        val botMode = prefs.reportMode == PrefsHelper.MODE_BOT
        if (botMode && prefs.botWebhookUrl.isBlank()) return
        if (!botMode && (prefs.serverUrl.isBlank() || prefs.reportToken.isBlank())) return
        if (!hasCallLogPermission()) return

        val now = System.currentTimeMillis()
        val cooldownMs = 30 * 60 * 1000L
        if (now - prefs.lastReportTime < cooldownMs || now - lastAutoSyncAttemptMs < cooldownMs) {
            return
        }
        lastAutoSyncAttemptMs = now
        ReportWorker.enqueueNow(this)
    }

    private fun initViews() {
        setSupportActionBar(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener {
            binding.scrollView.smoothScrollTo(0, 0)
        }
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_settings -> {
                    binding.scrollView.smoothScrollTo(0, binding.cardSettings.top)
                    true
                }
                R.id.action_guide -> {
                    showOnboarding(firstLaunch = false)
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

        binding.btnSave.setOnClickListener {
            viewModel.saveSettings(
                rawTarget = binding.etTarget.text.toString(),
                rawDedupMinutes = binding.etDedup.text.toString(),
                filterShortNumbers = binding.switchFilterShort.isChecked
            )
            saveUploadSettings()
        }
        binding.btnRefresh.setOnClickListener { refreshStats() }
        binding.btnUploadNow.setOnClickListener { uploadNow() }
        binding.switchUseBot.setOnCheckedChangeListener { _, _ ->
            updateReportModeVisibility()
        }
    }

    private fun loadUploadSettings() {
        binding.switchUpload.isChecked = prefs.reportEnabled
        binding.switchUseBot.isChecked = prefs.reportMode == PrefsHelper.MODE_BOT
        binding.etPersonName.setText(prefs.personName)
        binding.etServerUrl.setText(prefs.serverUrl)
        binding.etReportToken.setText(prefs.reportToken)
        binding.etBotWebhook.setText(prefs.botWebhookUrl)
        // 2026-12-01：工作时段与上报节点（门店可自定义）
        binding.etReportTimes.setText(prefs.reportTimes)
        binding.etWorkStart.setText(prefs.workStart)
        binding.etWorkEnd.setText(prefs.workEnd)
        binding.switchOnlyWorkHours.isChecked = prefs.onlyWorkHours
        updateReportModeVisibility()
        updateUploadStatus()
    }

    private fun updateReportModeVisibility() {
        val botMode = binding.switchUseBot.isChecked
        binding.layoutServerFields.isVisible = !botMode
        binding.layoutBotFields.isVisible = botMode
    }

    private fun observeUploadWork() {
        WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(ReportWorker.UNIQUE_NAME)
            .observe(this) { infos ->
                val info = infos?.lastOrNull() ?: return@observe
                when (info.state) {
                    WorkInfo.State.ENQUEUED,
                    WorkInfo.State.RUNNING ->
                        binding.tvUploadStatus.setText(R.string.report_uploading)

                    WorkInfo.State.SUCCEEDED,
                    WorkInfo.State.FAILED ->
                        updateUploadStatus()

                    else -> Unit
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
        if (binding.etTarget.text?.toString() != target) {
            binding.etTarget.setText(target)
        }
        val dedup = settings.dedupMinutes.toString()
        if (binding.etDedup.text?.toString() != dedup) {
            binding.etDedup.setText(dedup)
        }
        binding.switchFilterShort.isChecked = settings.filterShortNumbers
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
        binding.layoutPeriodDetails.isVisible = showDetails
        if (!showDetails) {
            lastRenderedDaily = emptyList()
            return
        }
        binding.tvDetailTotalSum.text = state.summary.total.toString()
        binding.tvDetailIncomingSum.text = state.summary.incoming.toString()
        binding.tvDetailOutgoingSum.text = state.summary.outgoing.toString()
        if (state.daily == lastRenderedDaily) return
        lastRenderedDaily = state.daily

        binding.periodDetailsRows.removeAllViews()
        state.daily.forEachIndexed { index, day ->
            binding.periodDetailsRows.addView(createDetailRow(day))
            if (index < state.daily.lastIndex) {
                val divider = View(this).apply {
                    setBackgroundColor(getColor(R.color.detail_divider))
                }
                binding.periodDetailsRows.addView(divider, LinearLayout.LayoutParams(-1, 1))
            }
        }
    }

    private fun createDetailRow(day: CallDayStats): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(12, 14, 12, 14)
        }
        addCell(row, day.date, Gravity.START, weight = 1.4f, singleLine = true)
        addCell(row, day.total.toString(), Gravity.CENTER)
        addCell(row, day.incoming.toString(), Gravity.CENTER, colorRes = R.color.incoming_color)
        addCell(row, day.outgoing.toString(), Gravity.CENTER, colorRes = R.color.outgoing_color)
        return row
    }

    private fun addCell(
        row: LinearLayout,
        value: String,
        gravity: Int,
        weight: Float = 1f,
        colorRes: Int? = null,
        singleLine: Boolean = false
    ) {
        val cell = TextView(this).apply {
            text = value
            this.gravity = gravity
            setTextAppearance(R.style.TextAppearance_CallCounter_BodyMedium)
            if (colorRes != null) setTextColor(getColor(colorRes))
            maxLines = 1
            if (singleLine) {
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
        }
        row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight))
    }

    private fun saveUploadSettings() {
        val person = binding.etPersonName.text?.toString()?.trim().orEmpty()
        val botMode = binding.switchUseBot.isChecked
        val webhook = binding.etBotWebhook.text?.toString()?.trim().orEmpty()
        val server = binding.etServerUrl.text?.toString()?.trim()?.trimEnd('/').orEmpty()
        val token = binding.etReportToken.text?.toString()?.trim().orEmpty()
        val enabled = binding.switchUpload.isChecked

        // 2026-12-01：工作时段与上报节点。解析失败用默认值兜底，不让保存失败——
        // 时段是设置项不是操作，用户打到一半（"10:"）不该被弹错误框拦住。
        val rawTimes = binding.etReportTimes.text?.toString()?.trim().orEmpty()
        val parsedSlots = ReportSlots.parse(rawTimes)
        if (rawTimes.isNotEmpty() && parsedSlots.isEmpty()) {
            Toast.makeText(this, R.string.report_slot_invalid, Toast.LENGTH_LONG).show()
            return
        }
        val (windowStart, windowEnd) = ReportSlots.parseWindow(
            binding.etWorkStart.text?.toString().orEmpty(),
            binding.etWorkEnd.text?.toString().orEmpty()
        )
        val effectiveSlots = ReportSlots.clampToWindow(
            parsedSlots.ifEmpty { ReportSlots.parse(ReportSlots.DEFAULT_SLOTS) },
            windowStart,
            windowEnd
        )
        if (effectiveSlots.isEmpty()) {
            // 全部节点在工作时段外：提示但按默认值保存，避免「一个闹钟都不排」
            Toast.makeText(this, R.string.report_window_hint, Toast.LENGTH_LONG).show()
        }

        prefs.personName = person
        prefs.serverUrl = server
        prefs.reportToken = token
        prefs.botWebhookUrl = webhook
        prefs.reportMode = if (botMode) PrefsHelper.MODE_BOT else PrefsHelper.MODE_SERVER
        prefs.reportTimes = ReportSlots.serialize(
            effectiveSlots.ifEmpty { ReportSlots.parse(ReportSlots.DEFAULT_SLOTS) }
        )
        prefs.workStart = ReportSlots.format(windowStart)
        prefs.workEnd = ReportSlots.format(windowEnd)
        prefs.onlyWorkHours = binding.switchOnlyWorkHours.isChecked

        if (!enabled) {
            prefs.reportEnabled = false
            ReportScheduler.cancel(this)
            updateUploadStatus()
            return
        }

        if (person.isEmpty()) {
            disableUpload(R.string.report_need_config)
            return
        }
        val target = if (botMode) webhook else server
        if (botMode && webhook.isEmpty()) {
            disableUpload(R.string.report_need_config_bot)
            return
        }
        if (!botMode && (server.isEmpty() || token.isEmpty())) {
            disableUpload(R.string.report_need_config_server)
            return
        }
        if (!target.startsWith("https://") && !target.startsWith("http://")) {
            disableUpload(R.string.report_url_invalid)
            return
        }
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable && !target.startsWith("https://")) {
            disableUpload(R.string.report_https_required)
            return
        }

        prefs.reportEnabled = true
        ReportScheduler.schedule(this)
        updateUploadStatus()
        if (!ReportScheduler.isExactAlarmAllowed(this)) {
            showExactAlarmDialog()
        }
    }

    private fun disableUpload(messageRes: Int) {
        prefs.reportEnabled = false
        binding.switchUpload.isChecked = false
        ReportScheduler.cancel(this)
        updateUploadStatus()
        Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show()
    }

    private fun uploadNow() {
        val person = binding.etPersonName.text?.toString()?.trim().orEmpty()
        val botMode = binding.switchUseBot.isChecked
        val webhook = binding.etBotWebhook.text?.toString()?.trim().orEmpty()
        val server = binding.etServerUrl.text?.toString()?.trim()?.trimEnd('/').orEmpty()
        val token = binding.etReportToken.text?.toString()?.trim().orEmpty()

        if (person.isEmpty()) {
            Toast.makeText(this, R.string.report_need_config, Toast.LENGTH_LONG).show()
            return
        }
        if (botMode && webhook.isEmpty()) {
            Toast.makeText(this, R.string.report_need_config_bot, Toast.LENGTH_LONG).show()
            return
        }
        if (!botMode && (server.isEmpty() || token.isEmpty())) {
            Toast.makeText(this, R.string.report_need_config_server, Toast.LENGTH_LONG).show()
            return
        }
        val target = if (botMode) webhook else server
        if (!target.startsWith("https://") && !target.startsWith("http://")) {
            Toast.makeText(this, R.string.report_url_invalid, Toast.LENGTH_LONG).show()
            return
        }
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable && !target.startsWith("https://")) {
            Toast.makeText(this, R.string.report_https_required, Toast.LENGTH_LONG).show()
            return
        }

        prefs.personName = person
        prefs.serverUrl = server
        prefs.reportToken = token
        prefs.botWebhookUrl = webhook
        prefs.reportMode = if (botMode) PrefsHelper.MODE_BOT else PrefsHelper.MODE_SERVER
        ReportWorker.enqueueNow(this)
        binding.tvUploadStatus.setText(R.string.report_uploading)
    }

    private fun updateUploadStatus() {
        val base = if (prefs.reportEnabled) {
            // 按实际配置渲染节点列表，不再写死 18:30
            val slots = ReportScheduler.activeSlots(prefs)
            val labels: String = slots.joinToString("、") { it.label }
            getString(
                R.string.report_status_enabled,
                if (labels.isEmpty()) "—" else labels,
                slots.size
            )
        } else {
            getString(R.string.report_status_disabled)
        }
        val last = prefs.lastReportStatus
        binding.tvUploadStatus.text = if (last.isBlank()) {
            base
        } else {
            base + "\n" + getString(R.string.report_status_last, last)
        }
    }

    private fun showExactAlarmDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.report_exact_alarm_title)
            .setMessage(R.string.report_exact_alarm_message)
            .setPositiveButton(R.string.report_exact_alarm_go) { _, _ ->
                runCatching {
                    startActivity(ReportScheduler.exactAlarmSettingsIntent(this))
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showOnboarding(firstLaunch: Boolean) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.onboarding_title)
            .setMessage(R.string.onboarding_message)
            .setPositiveButton(R.string.onboarding_start) { _, _ ->
                if (firstLaunch) viewModel.markOnboardingSeen()
                checkPermissions()
            }
            .setNegativeButton(if (firstLaunch) R.string.onboarding_later else R.string.close) { _, _ ->
                if (firstLaunch) {
                    viewModel.markOnboardingSeen()
                    checkPermissions()
                }
            }
            .show()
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
