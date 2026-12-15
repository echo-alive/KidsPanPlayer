package com.kids.panplayer

import android.app.Application
import android.os.Build
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import java.security.SecureRandom

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.kids.panplayer.util.CrashGuard.install(this)
        enableTls12OnLegacy()
        com.kids.panplayer.util.Watchdog.start(this)
    }

    /**
     * Android 5.0 / 5.1（API 21/22）上部分 ROM 默认只开 TLS 1.0，
     * 现代网盘/直链早就只认 TLS 1.2，握手会直接失败。这里在老系统上
     * 显式把 TLS 1.2 加进默认的 HttpsURLConnection 配置。
     * 业务接口走 OkHttp（自带兼容配置），这里只兜底系统网络栈。
     */
    private fun enableTls12OnLegacy() {
        if (Build.VERSION.SDK_INT >= 23) return
        runCatching {
            val ctx = SSLContext.getInstance("TLSv1.2")
            ctx.init(null, null, SecureRandom())
            HttpsURLConnection.setDefaultSSLSocketFactory(ctx.socketFactory)
        }
    }

    companion object {
        lateinit var instance: App
            private set
    }
}