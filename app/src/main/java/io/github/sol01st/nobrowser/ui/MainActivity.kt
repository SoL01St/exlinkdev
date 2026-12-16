package io.github.sol01st.nobrowser.ui

import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import io.github.sol01st.nobrowser.core.LangState
import io.github.sol01st.nobrowser.data.ThemePrefs
import io.github.sol01st.nobrowser.data.UiPrefs

/**
 * 主界面。自身不导出（`exported=false`），只允许应用内部启动：
 * - 桌面图标 → `.Launcher` alias → [EntryActivity]
 * - LSPosed「模块设置 / 打开」→ [EntryActivity]
 */
open class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val mode = ThemePrefs.load(this)
        ThemeState.mode = mode
        // 语言也要在第一帧之前同步读：子页面首帧拿到默认中文会闪一下
        LangState.load(this)
        // 冷启动第一帧的窗口底色跟上当前主题，避免深色模式闪白
        val dark = when (mode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM ->
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        window.setBackgroundDrawable(ColorDrawable(if (dark) 0xFF242424.toInt() else 0xFFF7F7F7.toInt()))
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            NxbTheme {
                AppRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 设置页那个开关只是把值存下来，真正落到任务上得在这里做：
        // 冷启动、从后台回来都要重新声明一次，否则任务一变「隐藏」就失效了。
        applyHideRecents()
    }

    /** 只能改本应用自己的任务；改别人的需要系统权限，也没这个必要。 */
    private fun applyHideRecents() {
        val hide = UiPrefs.hideRecents(this)
        val job = Runnable {
            runCatching {
                getSystemService(android.app.ActivityManager::class.java)
                    ?.appTasks
                    ?.forEach { it.setExcludeFromRecents(hide) }
            }
        }
        job.run()
        // onCreate 时任务可能还没建好，补一次
        window.decorView.postDelayed(job, 400L)
    }
}
