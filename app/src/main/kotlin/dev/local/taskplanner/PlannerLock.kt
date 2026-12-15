package dev.local.taskplanner

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class PlannerLock(private val activity: MainActivity) {
    private val prefs = activity.getSharedPreferences("planner-sync", Context.MODE_PRIVATE)
    private val manager = activity.getSystemService(KeyguardManager::class.java)
    var enabled by mutableStateOf(prefs.getBoolean("device-lock", false))
        private set
    var locked by mutableStateOf(enabled)
        private set
    private var checking = false
    private var action: (() -> Unit)? = null
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finish(it.resultCode == android.app.Activity.RESULT_OK)
    }
    private fun finish(ok: Boolean) {
        checking = false
        val next = action
        action = null
        if (ok) next?.invoke()
    }
    fun protect() {
        if (enabled) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    fun stop() {
        if (enabled && !checking) locked = true
    }
    fun unlock() = authenticate { locked = false }
    fun toggle() = authenticate {
        enabled = !enabled
        prefs.edit().putBoolean("device-lock", enabled).apply()
        kotlin.concurrent.thread { runCatching { PlannerWidget.refresh(activity.applicationContext) } }
        protect()
    }
    @Suppress("DEPRECATION")
    private fun authenticate(success: () -> Unit) {
        if (checking) return
        if (!manager.isDeviceSecure) {
            Toast.makeText(activity,"请先在系统设置中启用锁屏密码",Toast.LENGTH_LONG).show()
            return
        }
        checking = true
        action = success
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val methods = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
                BiometricPrompt.Builder(activity).setTitle("验证身份 · 任务系统").setAllowedAuthenticators(methods)
                    .build().authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = finish(true)
                        override fun onAuthenticationError(code: Int, message: CharSequence) = finish(false)
                    })
            } else {
                launcher.launch(requireNotNull(manager.createConfirmDeviceCredentialIntent("任务系统", "请验证身份")))
            }
        } catch (_: Exception) {
            finish(false)
            Toast.makeText(activity,"未能启动身份验证，请检查系统锁屏设置",Toast.LENGTH_LONG).show()
        }
    }
}
