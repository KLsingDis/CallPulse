package com.example.callcounter.ui.main

/** 一次性事件：不能放在 [MainUiState] 里，否则旋转屏幕会重复执行。 */
sealed interface MainUiEvent {
    data class TargetReached(val total: Int) : MainUiEvent
    data object SettingsSaved : MainUiEvent
}
