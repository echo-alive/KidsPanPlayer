package com.kids.panplayer.util

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 极简主线程卡死（ANR）看门狗，用于老电视盒子上定位"能看到画面但按键/返回都没反应"。
 *
 * 原理：主线程每隔 1.5s 刷新一次心跳时间戳；一个守护线程每隔 2s 检查一次，
 * 仅当 App 在前台、且心跳超过 5s 没更新（说明主线程被卡住、输入事件排不过来）时，
 * 把所有线程的堆栈和最后一次到达的按键写到缓存目录 anr_trace.txt。
 *
 * 后台/页面切换时主线程暂停心跳属正常，此时不检测、不误报；同一轮卡死只落盘一次，
 * 心跳恢复后重置，避免反复刷屏。定位完成后可整体移除本类。
 */
object Watchdog {

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 主线程最后一次处理消息的时间戳 */
    @Volatile
    private var beat = 0L

    /** 当前是否有页面在前台 */
    @Volatile
    var foreground = false

    /** 最后一次到达当前页面的按键（便于判断事件到底有没有派进 App） */
    @Volatile
    var lastKey = "none"

    /** 本轮卡死是否已经落过盘 */
    @Volatile
    private var dumped = false

    fun start(app: Application) {
        val heartbeat = Runnable { beat = System.currentTimeMillis() }
        mainHandler.post(heartbeat)
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                mainHandler.post(heartbeat)
                mainHandler.postDelayed(this, 1500)
            }
        }, 1500)

        Thread({
            while (true) {
                try {
                    Thread.sleep(2000)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!foreground) {
                    dumped = false
                    continue
                }
                val gap = System.currentTimeMillis() - beat
                if (gap > 5000) {
                    if (!dumped) {
                        dump(app, gap)
                        dumped = true
                    }
                } else {
                    dumped = false
                }
            }
        }, "anr-watchdog").apply { isDaemon = true }.start()
    }

    /** 页面分发按键时记录一下，卡死 trace 里能看到事件是否到达 */
    fun noteKey(event: KeyEvent) {
        if (event.action == KeyEvent.ACTION_DOWN) {
            lastKey = "keyCode=${event.keyCode} at " +
                SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        }
    }

    private fun dump(app: Application, gapMs: Long) {
        runCatching {
            val sb = StringBuilder()
            sb.append("=== ANR Watchdog ").append(Date()).append(" gap=")
                .append(gapMs).append("ms ===\n")
            sb.append("lastKey=").append(lastKey).append("\n\n")

            val stacks = Thread.getAllStackTraces()
            for ((thread, stack) in stacks) {
                sb.append("Thread \"").append(thread.name).append("\" : ")
                    .append(thread.state).append("\n")
                for (element in stack) {
                    sb.append("    at ").append(element).append("\n")
                }
                sb.append("\n")
            }

            val f = File(app.cacheDir, "anr_trace.txt")
            f.writeText(sb.toString())
        }
    }
}
