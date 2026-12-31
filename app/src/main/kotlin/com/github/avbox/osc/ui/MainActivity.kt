package com.github.avbox.osc.ui

import android.os.Build
import android.os.Bundle
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import com.github.avbox.osc.R
import com.github.avbox.osc.data.settings.ThemeSettingsStore
import com.github.avbox.osc.ui.base.BaseActivity
import com.github.avbox.osc.player.PlaybackService
import com.github.avbox.osc.ui.page.MainScreen
import com.github.avbox.osc.ui.settings.AppThemeHost
import com.github.avbox.osc.ui.theme.SystemDarkState
import com.github.avbox.osc.util.GuardExperiment
import com.github.avbox.osc.util.PermissionHelper

private const val PREWARM_ON_RESUME_DELAY_MS = 2000L

class MainActivity : BaseActivity() {

    override fun shouldRefreshAutoSize(): Boolean = true

    override fun hideSysBar() {
    }

    private fun applyStatusBarAppearance() {
        val light = !ThemeSettingsStore.current.isDark(SystemDarkState.isDark)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // guard 伪包名实验开关只从 intent 进：adb am start --ez/--ei 写 KV。
        // 必须在 super.onCreate() 之前 —— 它里面的 init() 会 setContent { MainScreen() }，
        // MainScreen 的 LaunchedEffect 触发 AppBootstrap.start()，再晚写就来不及了。
        // KV 在 App.attachBaseContext 里已装好，此刻可写。
        val extras = intent?.extras
        val applied = GuardExperiment.apply(
            enable = extras?.takeIf { it.containsKey(GuardExperiment.EXTRA_ENABLE) }
                ?.getBoolean(GuardExperiment.EXTRA_ENABLE),
            index = extras?.takeIf { it.containsKey(GuardExperiment.EXTRA_INDEX) }
                ?.getInt(GuardExperiment.EXTRA_INDEX),
        )
        super.onCreate(savedInstanceState)
        if (applied) {
            // 调试用提示，只在 adb am start 传了实验参数时出现，不进多语言
            android.widget.Toast.makeText(this, "guard 实验开关已写入，重启应用生效", android.widget.Toast.LENGTH_LONG).show() // i18n: keep
        }
    }

    override fun onResume() {
        super.onResume()
        applyStatusBarAppearance()
        PlaybackService.prewarm(this, PREWARM_ON_RESUME_DELAY_MS)
    }

    override fun init() {
        enableTransparentEdgeToEdge()
        applyStatusBarAppearance()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && !PermissionHelper.isStorageGranted(this)) {
            PermissionHelper.requestStorage(this) { _, _ -> }
        }
        PermissionHelper.requestNotificationIfNeeded(this)
        findViewById<ComposeView>(R.id.compose_view).setContent {
            AppThemeHost {
                MainScreen()
            }
        }
    }
}
