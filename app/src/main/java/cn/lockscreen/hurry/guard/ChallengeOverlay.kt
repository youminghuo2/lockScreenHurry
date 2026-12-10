package cn.lockscreen.hurry.guard

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import cn.lockscreen.hurry.data.SecurityStore
import cn.lockscreen.hurry.ui.GuardChallengeScreen
import cn.lockscreen.hurry.ui.NightGuardTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** 为原生 Compose 确认层提供独立生命周期，移除窗口即结束动画与订阅。 */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedController.savedStateRegistry
    init {
        savedController.performAttach()
        savedController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }
    fun destroy() { lifecycleRegistry.currentState = Lifecycle.State.DESTROYED }
}

/** 系统解锁后展示确认层；倒计时属于服务，不受窗口关闭或重建影响。 */
class ChallengeOverlay(
    private val context: Context,
    private val store: SecurityStore,
    private val onVerificationLeft: () -> Unit,
) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    val isShowing: Boolean get() = view?.isAttachedToWindow == true
    private val theme = store.settings.map { it.themeDark }.catch {
        if (it is CancellationException) throw it
        emit(null)
    }

    fun show(): Boolean {
        if (view != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        val lifecycleOwner = OverlayOwner()
        var receivedFocus = false
        val compose = ComposeView(context).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            viewTreeObserver.addOnWindowFocusChangeListener { focused ->
                if (focused) receivedFocus = true
                else if (receivedFocus) onVerificationLeft()
            }
            setContent {
                val state by GuardRuntime.state.collectAsState()
                val dark by theme.collectAsState(initial = null)
                NightGuardTheme(dark ?: isSystemInDarkTheme()) {
                    GuardChallengeScreen(state, GuardRuntime::onInputStarted, GuardRuntime::confirm)
                }
            }
        }
        return try {
            windows.addView(compose, WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.OPAQUE,
            ).apply { gravity = Gravity.TOP or Gravity.START })
            owner = lifecycleOwner
            view = compose
            true
        } catch (_: RuntimeException) {
            compose.disposeComposition()
            lifecycleOwner.destroy()
            false
        }
    }

    fun hide() {
        view?.let {
            try { windows.removeViewImmediate(it) }
            catch (_: IllegalArgumentException) { /* 系统可能已移除窗口，仍须结束 Compose 生命周期。 */ }
            finally { it.disposeComposition() }
        }
        view = null
        owner?.destroy()
        owner = null
    }
}
