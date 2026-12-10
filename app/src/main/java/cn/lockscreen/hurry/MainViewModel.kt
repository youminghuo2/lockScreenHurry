package cn.lockscreen.hurry

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.lockscreen.hurry.data.AppSettings
import cn.lockscreen.hurry.data.SecurityStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class SettingsUiState(val settings: AppSettings? = null, val error: String? = null)

/** 页面只订阅设置，PIN 输入不放入 ViewModel 或可恢复状态。 */
class MainViewModel(private val store: SecurityStore) : ViewModel() {
    private val mutable = MutableStateFlow(SettingsUiState())
    val state = mutable.asStateFlow()
    private var observation: Job? = null

    init { reload() }

    /** 首次打开或读取失败后重新订阅设置，每次只保留一个订阅。 */
    fun reload() {
        observation?.cancel()
        mutable.value = SettingsUiState()
        observation = viewModelScope.launch {
            try { store.settings.collect { mutable.value = SettingsUiState(it) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { mutable.value = SettingsUiState(error = "安全设置暂不可用。请保留应用数据，重新打开后再试。") }
        }
    }
}
