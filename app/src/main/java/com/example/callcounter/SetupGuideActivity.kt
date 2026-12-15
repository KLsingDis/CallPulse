package com.example.callcounter

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import com.example.callcounter.domain.ReportSlots
import com.example.callcounter.net.ReportClient
import com.example.callcounter.util.PrefsHelper
import com.example.callcounter.work.ReportScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 安装/更新引导：只输入手机号绑定账号，检查必需权限；精确闹钟/自启动折叠为可选。
 */
class SetupGuideActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupGuideBinding
    private lateinit var prefs: PrefsHelper

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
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
        binding.btnCallLog.setOnClickListener {
            prefs.callLogPermissionAsked = true
            permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALL_LOG))
        }
        binding.btnExactAlarm.setOnClickListener {
            runCatching { startActivity(ReportScheduler.exactAlarmSettingsIntent(this)) }
        }
        binding.btnBattery.setOnClickListener { openAppSettings() }
        binding.layoutOptionalHeader.setOnClickListener {
            val expand = !binding.layoutOptional.isVisible
            binding.layoutOptional.isVisible = expand
            binding.tvOptionalToggle.setText(if (expand) R.string.setup_collapse else R.string.setup_expand)
        }
        binding.btnFinish.setOnClickListener { finishSetup() }
        updateUi()
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) updateUi()
    }

    private fun bindPhone() {
        val phone = PhoneNumber.normalize(binding.etPhone.text?.toString().orEmpty())
        if (!PhoneNumber.isValid(phone)) {
            binding.tvSetupStatus.setText(R.string.setup_phone_invalid)
            return
        }
        binding.btnBind.isEnabled = false
        binding.tvSetupStatus.setText(R.string.setup_binding)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                ReportClient.bind(phone, deviceId(), appVersion())
            }
            binding.btnBind.isEnabled = true
            if (!result.success) {
                binding.tvSetupStatus.text = result.message.ifBlank {
                    getString(R.string.setup_bind_failed_default)
                }
                return@launch
            }
            prefs.boundPhone = phone
            prefs.boundUsername = result.username.ifBlank { phone }
            prefs.boundDisplayName = result.displayName.ifBlank { result.username }
            prefs.boundStoreName = result.storeName
            val slots = ReportSlots.parse(result.slots.joinToString(","))
                .ifEmpty { ReportSlots.parse(ReportSlots.DEFAULT_SLOTS) }
            prefs.reportTimes = ReportSlots.serialize(slots)
            prefs.workStart = result.workStart.ifBlank { ReportSlots.DEFAULT_START }
            prefs.workEnd = result.workEnd.ifBlank { ReportSlots.DEFAULT_END }
            prefs.onlyWorkHours = result.onlyWorkHours
            binding.tvSetupStatus.setText(R.string.setup_bind_success)
            updateUi()
        }
    }

    private fun finishSetup() {
        if (prefs.boundPhone.isBlank()) {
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
        val bound = prefs.boundPhone.isNotBlank()
        val callLog = hasCallLogPermission()
        val exactAlarm = ReportScheduler.isExactAlarmAllowed(this)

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

        binding.tvExactAlarmStatus.text = getString(
            if (exactAlarm) R.string.setup_exact_alarm_on else R.string.setup_exact_alarm
        )
        binding.btnExactAlarm.isVisible = !exactAlarm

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

    private fun maskPhone(phone: String): String =
        if (phone.length == 11) "${phone.take(3)}****${phone.takeLast(4)}" else phone

    private fun openAppSettings() {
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
