package com.kids.panplayer.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.kids.panplayer.R
import com.kids.panplayer.data.Prefs
import com.kids.panplayer.util.dp

/**
 * 遥控器专用的数字密码键盘。
 *
 * 两种输入方式都支持：
 * 1. 方向键在九宫格里选数字、确认键按下（老人 / 老遥控器也能用）；
 * 2. 遥控器上有数字键的，直接按 1 2 3 4 就输完了，不用挪焦点。
 *
 * @param checkPin true = 校验密码；false = 只收集 4 位数字（比如设置新密码）
 * @param onDone   校验通过（或收集完成）后回调，参数是输入的 4 位数字
 */
class PinDialog(
    private val context: Context,
    private val title: String,
    private val checkPin: Boolean = true,
    private val onCancel: (() -> Unit)? = null,
    private val onDone: (String) -> Unit
) {

    private var input = ""
    private val dotLabel = TextView(context)
    private var dialog: AlertDialog? = null

    fun show() {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(context.dp(28), context.dp(22), context.dp(28), context.dp(18))
        }

        val titleView = TextView(context).apply {
            text = title
            textSize = 19f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        root.addView(titleView)

        dotLabel.apply {
            textSize = 28f
            setTextColor(ContextCompat.getColor(context, R.color.accent))
            gravity = Gravity.CENTER
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = context.dp(12)
            lp.bottomMargin = context.dp(8)
            layoutParams = lp
        }
        root.addView(dotLabel)

        // 提示家长：遥控器上带数字键的话可以直接按
        val hint = TextView(context).apply {
            text = "遥控器数字键可直接输入"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.text_tertiary))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = context.dp(10)
            layoutParams = lp
        }
        root.addView(hint)
        render()

        val rows = arrayOf(
            arrayOf("1", "2", "3"),
            arrayOf("4", "5", "6"),
            arrayOf("7", "8", "9"),
            arrayOf("删除", "0", "确定")
        )
        for (row in rows) {
            val rowView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for (label in row) rowView.addView(makeKey(label))
            root.addView(rowView)
        }

        val created = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(true)
            .create()
        created.setOnCancelListener { onCancel?.invoke() }
        created.show()
        dialog = created
        // 深色圆角面板，跟页面风格一致
        created.window?.setBackgroundDrawableResource(R.drawable.bg_dialog)
        titleView.setTextColor(ContextCompat.getColor(context, R.color.text_primary))

        // 遥控器数字键直接输入：焦点停在哪个键上都能按，不用来回挪
        created.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val digit = when {
                keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
                    keyCode - KeyEvent.KEYCODE_0
                keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 ->
                    keyCode - KeyEvent.KEYCODE_NUMPAD_0
                else -> -1
            }
            when {
                digit in 0..9 -> {
                    pushDigit(digit.toString())
                    true
                }
                keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL -> {
                    backspace()
                    true
                }
                keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    verify()
                    true
                }
                else -> false
            }
        }

        // 默认焦点落在 "1"，方向键直接可用（提示行是第 2 个孩子，键盘从第 3 个开始）
        (root.getChildAt(3) as? LinearLayout)?.getChildAt(0)?.requestFocus()
    }

    private fun makeKey(label: String): View {
        val key = TextView(context).apply {
            text = label
            textSize = if (label.length > 1) 15f else 21f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColorStateList(context, R.color.key_text))
            background = ContextCompat.getDrawable(context, R.drawable.bg_key)
            isFocusable = true
            isClickable = true
        }
        val lp = LinearLayout.LayoutParams(context.dp(80), context.dp(56))
        lp.setMargins(context.dp(6), context.dp(5), context.dp(6), context.dp(5))
        key.layoutParams = lp
        key.setOnClickListener {
            when (label) {
                "删除" -> backspace()
                "确定" -> verify()
                else -> pushDigit(label)
            }
        }
        return key
    }

    /** 所有输入都走这里：屏幕键盘和遥控器数字键是同一条路 */
    private fun pushDigit(d: String) {
        if (input.length >= 4) return
        input += d
        render()
        if (input.length == 4) verify()
    }

    private fun backspace() {
        if (input.isNotEmpty()) input = input.substring(0, input.length - 1)
        render()
    }

    private fun render() {
        val sb = StringBuilder()
        for (i in 0 until 4) {
            sb.append(if (i < input.length) "●" else "○")
            if (i < 3) sb.append(' ')
        }
        dotLabel.text = sb.toString()
    }

    private fun verify() {
        if (input.length < 4) return
        if (checkPin) {
            if (input == Prefs.get(context).pin) {
                dialog?.dismiss()
                onDone(input)
            } else {
                input = ""
                render()
            }
        } else {
            dialog?.dismiss()
            onDone(input)
        }
    }
}