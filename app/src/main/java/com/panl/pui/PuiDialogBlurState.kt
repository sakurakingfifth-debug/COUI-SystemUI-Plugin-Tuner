package com.panl.pui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 弹窗是否打开。PUI 的做法不是给弹窗窗口加模糊，
 * 而是把**页面内容**整体推进景深 —— 由根布局读这个状态决定模糊进度。
 */
object PuiDialogBlurState {
    var open by mutableStateOf(false)
        internal set
}
