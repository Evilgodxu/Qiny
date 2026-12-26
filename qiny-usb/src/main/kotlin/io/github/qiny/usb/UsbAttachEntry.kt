package io.github.qiny.usb

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.util.Log
import androidx.core.content.IntentCompat

private const val LOG_TAG = "UsbAttachEntry"

/**
 * USB 音频设备接入入口（清单默认 `enabled=false`，由 [setUsbAttachEntryEnabled] 随独占开关启停）。
 *
 * 系统只在设备接入且组件启用时拉起本 Activity：这里把宿主 App 拉回前台并发送
 * [notifyUsbAttachConfirmed]，让 [UsbExclusiveOutput] 补发系统授权框（设备接入广播本身不弹框，避免重复授权弹窗）。
 *
 * 宿主无需直接使用本类；`UsbAudioOutput` 在开关启停时自动同步组件状态。
 */
class UsbAttachEntryActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val device = intent?.let {
            IntentCompat.getParcelableExtra(it, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        }
        // 再核一次音频接口，避免误触发
        if (device == null || !UsbExclusiveDac.isAudioDac(device)) {
            finish()
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        if (launch != null) startActivity(launch)
        // 选择框已带来授权，补一声通知接管；万一未授予，UsbExclusiveOutput 会补发授权框
        notifyUsbAttachConfirmed()
        finish()
    }
}

/** 让 USB 接入入口跟随独占开关启停；失败只留痕，不打断调用方 */
fun setUsbAttachEntryEnabled(context: Context, enabled: Boolean) {
    val appContext = context.applicationContext
    val component = ComponentName(appContext, UsbAttachEntryActivity::class.java)
    val state = if (enabled) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    } else {
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    }
    runCatching {
        if (appContext.packageManager.getComponentEnabledSetting(component) != state) {
            appContext.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
        }
    }.onFailure { Log.w(LOG_TAG, "同步 USB 接入入口的启用状态失败", it) }
}