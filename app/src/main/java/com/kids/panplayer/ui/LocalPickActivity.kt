package com.kids.panplayer.ui

import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.kids.panplayer.R
import com.kids.panplayer.data.LocalFiles
import com.kids.panplayer.databinding.ActivityLocalPickBinding
import com.kids.panplayer.util.ThemeKit
import com.kids.panplayer.util.focusAllClickable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.toast
import java.io.File

/**
 * 自己做的目录选择器。
 *
 * 为什么不只用系统的：电视 / 盒子上 DocumentsUI 经常压根没有，或者打开后
 * 看不到 U 盘。这里直接按文件路径列目录，遥控器选择，选完存成 path 模式，
 * 后续所有读取都走 File 而不是 SAF。
 */
class LocalPickActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLocalPickBinding
    private var current: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeKit.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityLocalPickBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.focusAllClickable()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnUp.setOnClickListener { goUp() }
        binding.btnUse.setOnClickListener { useCurrent() }

        val start = if (LocalFiles.isPathMode(this)) {
            File(LocalFiles.pathRoot(this))
        } else {
            LocalFiles.usbVolumes().firstOrNull()?.let { File(it) }
                ?: File("/storage/emulated/0")
        }
        if (start.exists() && start.isDirectory) {
            open(start)
        } else {
            open(File("/storage"))
        }
    }

    override fun onBackPressed() {
        val up = current?.parentFile
        if (up != null && up.exists()) {
            open(up)
        } else {
            finish()
        }
    }

    private fun goUp() {
        val up = current?.parentFile
        if (up == null || !up.exists()) {
            toast("已经是顶层了")
            return
        }
        open(up)
    }

    private fun useCurrent() {
        val dir = current ?: return
        if (!dir.canRead()) {
            toast("这个目录读不了，换一个试试")
            return
        }
        LocalFiles.savePathRoot(this, dir.absolutePath)
        toast("已选：" + dir.absolutePath)
        setResult(RESULT_OK)
        finish()
    }

    private fun open(dir: File) {
        current = dir
        binding.tvPath.text = dir.absolutePath
        binding.listDirs.removeAllViews()

        val subs = dir.listFiles()
            ?.filter { it.isDirectory && it.canRead() }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()

        if (subs.isEmpty()) {
            binding.listDirs.addView(tip("这里没有子文件夹，可以直接用这个目录"))
            binding.btnUse.post { binding.btnUse.requestFocus() }
            return
        }

        var first: View? = null
        subs.take(120).forEach { f ->
            val row = rowOf(f)
            binding.listDirs.addView(row)
            if (first == null) first = row
        }
        val target = first ?: binding.btnUse
        target.post { target.requestFocus() }
    }

    private fun rowOf(dir: File): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = "📁  " + dir.name
            textSize = 16f
            setTextColor(androidx.core.content.ContextCompat.getColor(this@LocalPickActivity, R.color.text_primary))
            gravity = Gravity.CENTER_VERTICAL
            background = androidx.core.content.ContextCompat.getDrawable(
                this@LocalPickActivity, R.drawable.bg_row
            )
            setPadding(
                (16 * density).toInt(), (14 * density).toInt(),
                (16 * density).toInt(), (14 * density).toInt()
            )
            isFocusable = true
            isClickable = true
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.bottomMargin = (8 * density).toInt()
            layoutParams = lp
            focusFx()
            setOnClickListener { open(dir) }
        }
    }

    private fun tip(msg: String): TextView {
        val density = resources.displayMetrics.density
        return TextView(this).apply {
            text = msg
            textSize = 14f
            setTextColor(androidx.core.content.ContextCompat.getColor(this@LocalPickActivity, R.color.text_secondary))
            setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
        }
    }
}
