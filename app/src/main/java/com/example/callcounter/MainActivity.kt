package com.example.callcounter

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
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
import com.example.callcounter.domain.ReportConfig
import com.example.callcounter.domain.ReportConfigError
import com.example.callcounter.domain.ReportConfigValidator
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
                    binding.scrollView.smoothScrollTo(0, binding.settingsCard.root.top)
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

        binding.settingsCard.btnSave.setOnClickListener {
            viewModel.saveSettings(
                rawTarget = binding.settingsCard.etTarget.text.toString(),
                rawDedupMinutes = binding.settingsCard.etDedup.text.toString(),
                filterShortNumbers = binding.settingsCard.switchFilterShort.isChecked
            )
            saveUploadSettings()
        }
        binding.btnRefresh.setOnClickListener { refreshStats() }
        binding.reportCard.btnUploadNow.setOnClickListener { uploadNow() }
        binding.reportCard.switchUseBot.setOnCheckedChangeListener { _, _ ->
            updateReportModeVisibility()
        }
    }

    private fun loadUploadSettings() {
        binding.reportCard.switchUpload.isChecked = prefs.reportEnabled
        binding.reportCard.switchUseBot.isChecked = prefs.reportMode == PrefsHelper.MODE_BOT
        binding.reportCard.etPersonName.setText(prefs.personName)
        binding.reportCard.etServerUrl.setText(prefs.serverUrl)
        binding.reportCard.etReportToken.setText(prefs.reportToken)
        binding.reportCard.etBotWebhook.setText(prefs.botWebhookUrl)
        // 2026-12-01：工作时段与上报节点（门店可自定义）
        binding.reportCard.etReportTimes.setText(prefs.reportTimes)
        binding.reportCard.etWorkStart.setText(prefs.workStart)
        binding.reportCard.etWorkEnd.setText(prefs.workEnd)
        binding.reportCard.switchOnlyWorkHours.isChecked = prefs.onlyWorkHours
        updateReportModeVisibility()
        updateUploadStatus()
    }

    private fun updateReportModeVisibility() {
        val botMode = binding.reportCard.switchUseBot.isChecked
        binding.reportCard.layoutServerFields.isVisible = !botMode
        binding.reportCard.layoutBotFields.isVisible = botMode
    }

    private fun observeUploadWork() {
        WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(ReportWorker.UNIQUE_NAME)
            .observe(this) { infos ->
                val info = infos?.lastOrNull() ?: return@observe
                when (info.state) {
                    WorkInfo.State.ENQUEUED,
                    WorkInfo.State.RUNNING ->
                        binding.reportCard.tvUploadStatus.setText(R.string.report_uploading)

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

    private fun readReportConfig(): ReportConfig = ReportConfig.fromInput(
        person = binding.reportCard.etPersonName.text?.toString().orEmpty(),
        botMode = binding.reportCard.switchUseBot.isChecked,
        webhookUrl = binding.reportCard.etBotWebhook.text?.toString().orEmpty(),
        serverUrl = binding.reportCard.etServerUrl.text?.toString().orEmpty(),
        token = binding.reportCard.etReportToken.text?.toString().orEmpty()
    )

    private fun isDebuggable(): Boolean =
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun ReportConfigError.messageRes(): Int = when (this) {
        ReportConfigError.PERSON_REQUIRED -> R.string.report_need_config
        ReportConfigError.WEBHOOK_REQUIRED -> R.string.report_need_config_bot
        ReportConfigError.SERVER_CONFIG_REQUIRED -> R.string.report_need_config_server
        ReportConfigError.URL_INVALID -> R.string.report_url_invalid
        ReportConfigError.HTTPS_REQUIRED -> R.string.report_https_required
    }

    private fun saveUploadSettings() {
        val config = readReportConfig()
        val enabled = binding.reportCard.switchUpload.isChecked

        // 2026-12-01：工作时段与上报节点。解析失败用默认值兜底，不让保存失败——
        // 时段是设置项不是操作，用户打到一半（"10:"）不该被弹错误框拦住。
        val rawTimes = binding.reportCard.etReportTimes.text?.toString()?.trim().orEmpty()
        val parsedSlots = ReportSlots.parse(rawTimes)
        if (rawTimes.isNotEmpty() && parsedSlots.isEmpty()) {
            Toast.makeText(this, R.string.report_slot_invalid, Toast.LENGTH_LONG).show()
            return
        }
        val (windowStart, windowEnd) = ReportSlots.parseWindow(
            binding.reportCard.etWorkStart.text?.toString().orEmpty(),
            binding.reportCard.etWorkEnd.text?.toString().orEmpty()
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

        prefs.personName = config.person
        prefs.serverUrl = config.serverUrl
        prefs.reportToken = config.token
        prefs.botWebhookUrl = config.webhookUrl
        prefs.reportMode = if (config.botMode) PrefsHelper.MODE_BOT else PrefsHelper.MODE_SERVER
        prefs.reportTimes = ReportSlots.serialize(
            effectiveSlots.ifEmpty { ReportSlots.parse(ReportSlots.DEFAULT_SLOTS) }
        )
        prefs.workStart = ReportSlots.format(windowStart)
        prefs.workEnd = ReportSlots.format(windowEnd)
        prefs.onlyWorkHours = binding.reportCard.switchOnlyWorkHours.isChecked

        if (!enabled) {
            prefs.reportEnabled = false
            ReportScheduler.cancel(this)
            updateUploadStatus()
            return
        }

        val error = ReportConfigValidator.validate(config, isDebuggable())
        if (error != null) {
            disableUpload(error.messageRes())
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
        binding.reportCard.switchUpload.isChecked = false
        ReportScheduler.cancel(this)
        updateUploadStatus()
        Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show()
    }

    private fun uploadNow() {
        val config = readReportConfig()
        val error = ReportConfigValidator.validate(config, isDebuggable())
        if (error != null) {
            Toast.makeText(this, error.messageRes(), Toast.LENGTH_LONG).show()
            return
        }

        prefs.personName = config.person
        prefs.serverUrl = config.serverUrl
        prefs.reportToken = config.token
        prefs.botWebhookUrl = config.webhookUrl
        prefs.reportMode = if (config.botMode) PrefsHelper.MODE_BOT else PrefsHelper.MODE_SERVER
        ReportWorker.enqueueNow(this)
        binding.reportCard.tvUploadStatus.setText(R.string.report_uploading)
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
        binding.reportCard.tvUploadStatus.text = if (last.isBlank()) {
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
