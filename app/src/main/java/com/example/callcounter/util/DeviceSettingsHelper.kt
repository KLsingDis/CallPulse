package com.example.callcounter.util

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.callcounter.R
import com.example.callcounter.domain.DeviceBrand
import com.example.callcounter.work.ReportScheduler

/**
 * 国内主流 ROM 的设置页适配：自启动、后台运行/省电策略、精确闹钟、通知权限。
 * 所有厂商 Intent 按优先级尝试，失败自动回退到应用详情页，保证任何机型都能引导用户。
 */
object DeviceSettingsHelper {

    fun currentBrand(): DeviceBrand = DeviceBrand.detect(Build.MANUFACTURER, Build.BRAND)

    fun autostartGuideRes(brand: DeviceBrand = currentBrand()): Int = when (brand) {
        DeviceBrand.XIAOMI -> R.string.setup_autostart_guide_xiaomi
        DeviceBrand.HUAWEI -> R.string.setup_autostart_guide_huawei
        DeviceBrand.HONOR -> R.string.setup_autostart_guide_honor
        DeviceBrand.OPPO -> R.string.setup_autostart_guide_oppo
        DeviceBrand.VIVO -> R.string.setup_autostart_guide_vivo
        DeviceBrand.MEIZU -> R.string.setup_autostart_guide_meizu
        DeviceBrand.SAMSUNG -> R.string.setup_autostart_guide_samsung
        DeviceBrand.GENERIC -> R.string.setup_autostart_guide_generic
    }

    fun appDetailsIntent(context: Context): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}")
    )

    fun notificationSettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_APP_NOTIFICATION_SETTINGS
    ).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

    fun areNotificationsEnabled(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun hasNotificationRuntimePermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return true
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun openAutostartSettings(context: Context): Boolean =
        openFirst(context, autostartIntents(context))

    fun openBatterySettings(context: Context): Boolean =
        openFirst(context, batteryOptimizationIntents(context))

    fun openExactAlarmSettings(context: Context): Boolean = openFirst(
        context,
        listOf(ReportScheduler.exactAlarmSettingsIntent(context), appDetailsIntent(context))
    )

    fun openNotificationSettings(context: Context): Boolean = openFirst(
        context,
        listOf(notificationSettingsIntent(context), appDetailsIntent(context))
    )

    fun autostartIntents(context: Context): List<Intent> {
        val brand = currentBrand()
        val list = mutableListOf<Intent>()
        when (brand) {
            DeviceBrand.XIAOMI -> list += listOf(
                component("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
                component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                    .withAppExtras(context)
            )
            DeviceBrand.HUAWEI -> list += listOf(
                component(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                ),
                component(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
                ),
                component(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.optimize.process.ProtectActivity"
                )
            )
            DeviceBrand.HONOR -> list += listOf(
                component(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                ),
                component(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"
                ),
                component(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.optimize.process.ProtectActivity"
                )
            )
            DeviceBrand.OPPO -> list += listOf(
                component(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                ),
                component(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.startupapp.StartupAppListActivity"
                ),
                component(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.startup.StartupAppListActivity"
                ),
                component(
                    "com.oppo.safe",
                    "com.oppo.safe.permission.startup.StartupAppListActivity"
                ),
                component(
                    "com.oneplus.security",
                    "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"
                )
            )
            DeviceBrand.VIVO -> list += listOf(
                component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                component(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
                ),
                component(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.PurviewTabActivity"
                )
            )
            DeviceBrand.MEIZU -> list += listOf(
                component("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"),
                component("com.meizu.safe", "com.meizu.safe.security.SafeMainActivity")
            )
            DeviceBrand.SAMSUNG -> list += listOf(
                component("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                component("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.battery.BatteryActivity")
            )
            DeviceBrand.GENERIC -> Unit
        }
        list += appDetailsIntent(context)
        return list
    }

    fun batteryOptimizationIntents(context: Context): List<Intent> {
        val brand = currentBrand()
        val list = mutableListOf<Intent>()
        when (brand) {
            DeviceBrand.XIAOMI -> list += listOf(
                component("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                    .withAppExtras(context),
                component("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
            )
            DeviceBrand.HUAWEI -> list += listOf(
                component(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.optimize.process.ProtectActivity"
                ),
                component(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
                )
            )
            DeviceBrand.HONOR -> list += listOf(
                component(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.optimize.process.ProtectActivity"
                ),
                component(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                )
            )
            DeviceBrand.OPPO -> list += listOf(
                component(
                    "com.coloros.oppoguardelf",
                    "com.coloros.powermgr.battermanager.BatteryManagerActivity"
                ),
                component(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.startup.StartupAppListActivity"
                ),
                component(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                ),
                component("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
            )
            DeviceBrand.VIVO -> list += listOf(
                component("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                component("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
            )
            DeviceBrand.MEIZU -> list += listOf(
                component("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity")
            )
            DeviceBrand.SAMSUNG -> list += listOf(
                component("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                component("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.battery.BatteryActivity")
            )
            DeviceBrand.GENERIC -> Unit
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            list += Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}")
            )
        }
        list += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        list += appDetailsIntent(context)
        return list
    }

    private fun component(packageName: String, className: String): Intent =
        Intent().setComponent(ComponentName(packageName, className))

    private fun Intent.withAppExtras(context: Context): Intent {
        val label = context.applicationInfo.loadLabel(context.packageManager).toString()
        putExtra("package_name", context.packageName)
        putExtra("package_label", label)
        return this
    }

    private fun openFirst(context: Context, intents: List<Intent>): Boolean {
        for (intent in intents) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: SecurityException) {
                continue
            } catch (_: RuntimeException) {
                continue
            }
        }
        return false
    }
}
