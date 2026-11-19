package com.example.callcounter

import android.Manifest
import android.content.Intent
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
import com.example.callcounter.data.model.CallDayStats
import com.example.callcounter.data.prefs.UserSettings
import com.example.callcounter.databinding.ActivityMainBinding
import com.example.callcounter.di.AppContainer
import com.example.callcounter.domain.StatsViewMode
import com.example.callcounter.ui.main.MainUiEvent
import com.example.callcounter.ui.main.MainUiState
import com.example.callcounter.ui.main.MainViewModel
import com.example.callcounter.util.NotificationHelper
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * 纯视图层：只做三件事——把用户操作转成 ViewModel 调用、把 state 映射到控件、处理 Android 权限与通知。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var notificationHelper: NotificationHelper

    private val container: AppContainer by lazy { (application as CallPulseApp).container }

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.factory(
            repository = container.statsRepository,
            settingsStore = container.settingsStore
        )
    }

    private var lastRenderedDaily: List<CallDayStats> = emptyList()
    private var permissionDenied = false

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

        notificationHelper = NotificationHelper(this)

        initViews()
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
        }
        binding.btnRefresh.setOnClickListener { refreshStats() }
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
        addCell(row, day.date, Gravity.START)
        addCell(row, day.total.toString(), Gravity.CENTER)
        addCell(row, day.incoming.toString(), Gravity.CENTER)
        addCell(row, day.outgoing.toString(), Gravity.CENTER)
        return row
    }

    private fun addCell(row: LinearLayout, value: String, gravity: Int) {
        val cell = TextView(this).apply {
            text = value
            this.gravity = gravity
            setTextAppearance(R.style.TextAppearance_CallCounter_BodyMedium)
        }
        row.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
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
