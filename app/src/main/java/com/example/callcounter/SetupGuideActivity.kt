package com.example.callcounter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.example.callcounter.databinding.ActivitySetupGuideBinding
import com.example.callcounter.domain.PhoneNumber
import com.example.callcounter.net.ReportClient
import com.example.callcounter.util.DeviceSettingsHelper
import com.example.callcounter.util.PrefsHelper
import com.example.callcounter.work.ReportScheduler
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 安装/更新向导：手机号绑定账号、必需权限，可选精确闹钟/自启动/后台运行/通知权限。
 * 国内主流 ROM 的自启动/省电页由 DeviceSettingsHelper 按品牌适配并自动回退。
 */
class SetupGuideActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupGuideBinding
    private lateinit var prefs: PrefsHelper
    private var optionalInitialized = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.READ_CALL_LOG] != true &&
            prefs.callLogPermissionAsked &&
            !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG)
        ) {
            showPermissionSettingsDialog()
        }
        updateUi()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { updateUi() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySetupGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = PrefsHelper(this)

        val cachedPhone = prefs.boundPhone.ifBlank {
            prefs.personName.takeIf { PhoneNumber.isValid(it) }?.let(PhoneNumber::normalize).orEmpty()
        }
        binding.etPhone.setText(cachedPhone)

        binding.btnBind.setOnClickListener { bindPhone() }
        binding.btnCallLog.setOnClickListener { requestCallLogPermission() }
        binding.btnNotification.setOnClickListener { requestOrOpenNotification() }
        binding.btnExactAlarm.setOnClickListener {
            if (!DeviceSettingsHelper.openExactAlarmSettings(this)) showOpenFailed()
        }
        binding.btnAutostart.setOnClickListener {
            if (!DeviceSettingsHelper.openAutostartSettings(this)) showOpenFailed()
        }
        binding.btnBattery.setOnClickListener {
            if (!DeviceSettingsHelper.openBatterySettings(this)) showOpenFailed()
        }
        binding.layoutOptionalHeader.setOnClickListener {
            setOptionalExpanded(!binding.layoutOptional.isVisible)
        }
        binding.btnFinish.setOnClickListener { finishSetup() }
        binding.tvAutostartGuide.text = getString(DeviceSettingsHelper.autostartGuideRes())
        updateUi()
        if (!optionalInitialized) {
            optionalInitialized = true
            val needsAttention = !ReportScheduler.isExactAlarmAllowed(this) ||
                !DeviceSettingsHelper.isIgnoringBatteryOptimizations(this) ||
                !DeviceSettingsHelper.areNotificationsEnabled(this)
            setOptionalExpanded(needsAttention)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) updateUi()
    }

    private fun setOptionalExpanded(expand: Boolean) {
        binding.layoutOptional.isVisible = expand
        binding.tvOptionalToggle.setText(if (expand) R.string.setup_collapse else R.string.setup_expand)
    }

    private fun bindPhone() {
        val phone = PhoneNumber.normalize(binding.etPhone.text?.toString().orEmpty())
        val password = binding.etPassword.text?.toString().orEmpty()
        if (!PhoneNumber.isValid(phone)) {
            binding.tvSetupStatus.setText(R.string.setup_phone_invalid)
            return
        }
        if (password.isBlank()) {
            binding.tvSetupStatus.setText(R.string.setup_password_required)
            return
        }
        binding.btnBind.isEnabled = false
        binding.tvSetupStatus.setText(R.string.setup_binding)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ReportClient.bind(phone, password, deviceId(), appVersion())
            }
            binding.btnBind.isEnabled = true
            if (!result.success) {
                binding.tvSetupStatus.text = result.message.ifBlank {
                    getString(R.string.setup_bind_failed_default)
                }
                return@launch
            }
            prefs.resetUploadStateAfterBind()
            if (prefs.reportEnabled) {
                prefs.reportEnabled = false
                ReportScheduler.cancel(this@SetupGuideActivity)
            }
            prefs.boundPhone = phone
            prefs.boundUsername = result.username.ifBlank { phone }
            prefs.boundDisplayName = result.displayName.ifBlank { result.username }
            prefs.boundStoreName = result.storeName
            prefs.boundRole = result.role
            prefs.boundRoleLabel = result.roleLabel
            prefs.deviceToken = result.deviceToken
            binding.etPassword.setText("")
            prefs.applyUploadConfig(
                slots = result.slots,
                workStart = result.workStart,
                workEnd = result.workEnd,
                onlyWorkHours = result.onlyWorkHours
            )
            prefs.lastConfigRefreshDate =
                java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            binding.tvSetupStatus.setText(R.string.setup_bind_success)
            updateUi()
        }
    }

    private fun finishSetup() {
        if (!prefs.hasDeviceBinding()) {
            binding.tvSetupStatus.setText(R.string.setup_status_bind_first)
            return
        }
        if (!hasCallLogPermission()) {
            binding.tvSetupStatus.setText(R.string.setup_status_grant_call_log)
            return
        }
        prefs.reportEnabled = true
        prefs.lastSeenVersionCode = BuildConfig.VERSION_CODE
        ReportScheduler.schedule(this)
        Toast.makeText(this, R.string.setup_done_toast, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun updateUi() {
        val bound = prefs.hasDeviceBinding()
        val callLog = hasCallLogPermission()
        val exactAlarm = ReportScheduler.isExactAlarmAllowed(this)
        val notificationsEnabled = DeviceSettingsHelper.areNotificationsEnabled(this)
        val batteryUnrestricted = DeviceSettingsHelper.isIgnoringBatteryOptimizations(this)

        binding.tvAccount.text = if (bound) {
            val name = prefs.boundDisplayName.ifBlank { prefs.boundUsername }
            val store = prefs.boundStoreName
            if (store.isBlank()) {
                getString(R.string.report_account_bound_short, name, maskPhone(prefs.boundPhone))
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
        binding.btnBind.setText(if (bound) R.string.setup_rebind else R.string.setup_bind)

        binding.tvCallLogStatus.text = getString(
            if (callLog) R.string.setup_call_log_granted else R.string.setup_call_log
        )
        binding.btnCallLog.isVisible = !callLog

        binding.tvNotificationStatus.text = getString(
            if (notificationsEnabled) R.string.setup_notification_granted else R.string.setup_notification
        )
        binding.btnNotification.isVisible = !notificationsEnabled
        binding.btnNotification.setText(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !DeviceSettingsHelper.hasNotificationRuntimePermission(this) &&
                !prefs.notificationPermissionAsked
            ) {
                R.string.setup_grant
            } else {
                R.string.setup_open_settings
            }
        )

        binding.tvExactAlarmStatus.text = getString(
            if (exactAlarm) R.string.setup_exact_alarm_on else R.string.setup_exact_alarm
        )
        binding.btnExactAlarm.isVisible = !exactAlarm

        binding.tvBatteryStatus.text = getString(
            if (batteryUnrestricted) R.string.setup_battery_on else R.string.setup_battery
        )
        binding.btnBattery.isVisible = !batteryUnrestricted
        binding.tvAutostartGuide.text = getString(DeviceSettingsHelper.autostartGuideRes())

        binding.tvSetupStatus.text = when {
            !bound -> getString(R.string.setup_status_bind_first)
            !callLog -> getString(R.string.setup_status_grant_call_log)
            else -> {
                val labels = ReportScheduler.activeSlots(prefs).joinToString("、") { it.label }
                getString(R.string.setup_status_ready, labels)
            }
        }
        binding.btnFinish.isEnabled = bound && callLog
    }

    private fun requestCallLogPermission() {
        when {
            prefs.callLogPermissionAsked &&
                !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALL_LOG) -> {
                showPermissionSettingsDialog()
            }
            prefs.callLogPermissionAsked -> showPermissionRationaleDialog()
            else -> {
                prefs.callLogPermissionAsked = true
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALL_LOG))
            }
        }
    }

    private fun requestOrOpenNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !DeviceSettingsHelper.hasNotificationRuntimePermission(this) &&
            !prefs.notificationPermissionAsked
        ) {
            prefs.notificationPermissionAsked = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (!DeviceSettingsHelper.openNotificationSettings(this)) showOpenFailed()
    }

    private fun maskPhone(phone: String): String =
        if (phone.length == 11) "${phone.take(3)}****${phone.takeLast(4)}" else phone

    private fun showPermissionRationaleDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.permission_rationale_title)
            .setMessage(R.string.permission_rationale_message)
            .setPositiveButton(R.string.continue_label) { _, _ ->
                prefs.callLogPermissionAsked = true
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALL_LOG))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showPermissionSettingsDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.permission_rationale_title)
            .setMessage(R.string.permission_settings_message)
            .setPositiveButton(R.string.go_to_settings) { _, _ -> openAppDetails() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showOpenFailed() {
        Toast.makeText(this, R.string.setup_open_failed, Toast.LENGTH_SHORT).show()
    }

    private fun openAppDetails() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
    }

    private fun hasCallLogPermission(): Boolean = ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.READ_CALL_LOG
    ) == PackageManager.PERMISSION_GRANTED

    private fun deviceId(): String = Settings.Secure.getString(
        contentResolver,
        Settings.Secure.ANDROID_ID
    ) ?: ""

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }
}
