package com.kids.panplayer.util

import android.app.Activity
import com.kids.panplayer.R
import com.kids.panplayer.data.Prefs

/**
 * 主题切换。
 *
 * 四套皮肤只改主色和背景里的两团光，其它（卡片、文字灰阶）保持不变，
 * 这样切过去不会像换了个 App，只是气氛变了。
 * 必须在 super.onCreate 之前调用 setTheme，否则界面已经按旧主题建好了。
 */
object ThemeKit {

    private val styles = intArrayOf(
        R.style.Theme_KidsPan_Warm,
        R.style.Theme_KidsPan_Mint,
        R.style.Theme_KidsPan_Ocean,
        R.style.Theme_KidsPan_Candy
    )

    val names = arrayOf("暖夜", "薄荷", "海洋", "糖果")

    fun count(): Int = styles.size

    fun apply(activity: Activity) {
        val index = Prefs.get(activity).theme.coerceIn(0, styles.size - 1)
        activity.setTheme(styles[index])
    }
}
