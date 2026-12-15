package com.kids.panplayer.util

import android.app.Application
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃兜底。
 *
 * 老电视盒子 ROM 杂、容错差，一旦某个控件/回调抛未捕获异常，页面可能白屏或
 * 整页点不动。这里在不改变系统默认崩溃行为的前提下，先把崩溃线程和堆栈落盘到
 * 缓存目录，方便复现后取回定位；写文件本身全程 try-catch，绝不能让兜底逻辑再抛。
 */
object CrashGuard {

    private const val FILE = "crash_trace.txt"

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                writeTrace(app, thread, throwable)
            }
            // 交回系统默认处理（弹出关闭/重启），不自己拉起页面，避免崩溃循环
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun writeTrace(app: Application, thread: Thread, t: Throwable) {
        val sb = StringBuilder()
        sb.append("=== Crash ").append(
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        ).append(" ===\n")
        sb.append("thread=").append(thread.name).append("\n")
        sb.append(t.javaClass.name).append(": ").append(t.message).append("\n")
        t.stackTrace.take(40).forEach { sb.append("    at ").append(it).append("\n") }
        t.cause?.let {
            sb.append("Caused by: ").append(it.javaClass.name).append(": ")
                .append(it.message).append("\n")
        }
        sb.append("\n")

        val f = File(app.cacheDir, FILE)
        // 只保留最近两次，避免文件无限变大
        val old = if (f.exists()) f.readText() else ""
        f.writeText(sb.toString() + old.take(6000))
    }
}
