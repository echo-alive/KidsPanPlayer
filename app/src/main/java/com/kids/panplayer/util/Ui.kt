package com.kids.panplayer.util

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.widget.Toast
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import java.util.Locale

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

/**
 * 自绘圆角封面。老电视 / Android 5.0 上 clipToOutline 的 outline 裁剪经常失效，
 * 封面会露成直角；这里直接把位图包成圆角 Drawable，不依赖 View 的 outline。
 */
fun Context.roundedCover(bmp: Bitmap, radiusDp: Int = 12) =
    RoundedBitmapDrawableFactory.create(resources, bmp).apply {
        cornerRadius = radiusDp * resources.displayMetrics.density
    }

/**
 * 遥控器焦点处理。
 *
 * 这里刻意不做缩放：一放大，视图就会画到自己的矩形外面，
 * 只要上层有一层 clipChildren=true（RecyclerView、ScrollView 里很常见），
 * 焦点描边就会被切掉一截，看起来像"边框被裁了"。
 * 焦点改由「背景提亮 + 描边 + 左侧竖条」表达，稳定不越界。
 */
fun View.focusFx(): View {
    unclipAncestors()
    // 这里刻意什么都不做：焦点外观全部交给 drawable 的 focused 状态
    // （背景提亮 + 描边 + 左侧竖条）。一旦加 scale 动画，视图会画到自己
    // 矩形之外，父容器只要 clip 一次，边框就会缺一段。
    return this
}

/** 关掉若干层父容器的裁剪，给焦点描边留出溢出空间 */
fun View.unclipAncestors(depth: Int = 4) {
    var parent: android.view.ViewParent? = this.parent
    var level = 0
    while (parent is android.view.ViewGroup && level < depth) {
        parent.clipChildren = false
        parent.clipToPadding = false
        parent = parent.parent
        level++
    }
}

/**
 * 焦点兜底：按顺序挑第一个"看得见、也真的能拿到焦点"的控件。
 * 遥控器最难受的就是进页面没有落点——方向键按了没反应，
 * 所以每个页面建完都要调一次，别假设某个控件一定可见。
 */
fun focusFirst(vararg targets: View?): Boolean {
    for (t in targets) {
        if (t == null || !t.isShown) continue
        if (t.requestFocus()) return true
    }
    return false
}

/**
 * 遥控器要求：凡是能点的，都必须能被选中。
 *
 * 布局里不少元素只写了 clickable="true" 没写 focusable ——
 * 手指点得到，遥控器却怎么按都跳不过去。这里一次性补齐。
 *
 * 注意时序：本方法只看「此刻 isClickable」。若某个自定义 View 是在
 * 之后才 setOnClickListener（那时它才被置成 clickable），要在监听器
 * 绑定完成后再调一次本方法，才能兜住漏网的那一个。
 */
fun View.focusAllClickable() {
    ensureFocusable()
    if (this is android.view.ViewGroup) {
        for (i in 0 until childCount) getChildAt(i).focusAllClickable()
    }
}

/**
 * 单个控件的焦点兜底：看得见、可点、已启用，但还不可聚焦时，
 * 补成可聚焦（含触屏模式）。动态生成的条目、适配器 onBind 里直接调。
 */
fun View.ensureFocusable() {
    // GONE 的视图不参与导航，也补焦点，避免无效抢占落点
    if (visibility == android.view.View.GONE) return
    if (isClickable && isEnabled && !isFocusable) {
        isFocusable = true
        isFocusableInTouchMode = true
    }
}

fun formatClock(ms: Long): String {
    if (ms <= 0) return "00:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        String.format(Locale.CHINA, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.CHINA, "%02d:%02d", m, s)
    }
}

fun formatSize(bytes: Long): String {
    if (bytes <= 0) return ""
    val mb = bytes / 1024.0 / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1 -> String.format(Locale.CHINA, "%.1fG", gb)
        mb >= 1 -> String.format(Locale.CHINA, "%.0fM", mb)
        else -> String.format(Locale.CHINA, "%.0fK", bytes / 1024.0)
    }
}

fun Context.toast(msg: String) {
    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

/**
 * 只在文字真的变了才写。
 *
 * TextView.setText 即使是同一个字符串也会走一遍 requestLayout，
 * 而播放页下面压着 SurfaceView，窗口频繁重新布局在老电视盒子上会闪一下。
 */
fun android.widget.TextView.setTextIfChanged(value: String) {
    if (text?.toString() != value) text = value
}