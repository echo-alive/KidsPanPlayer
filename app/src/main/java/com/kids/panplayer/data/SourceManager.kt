package com.kids.panplayer.data

import android.content.Context

/** 数据源单例。换账号后调 reset() 让它重建。 */
object SourceManager {

    @Volatile
    private var cached: PanSource? = null

    @Volatile
    private var stamp: String = ""

    fun get(context: Context): PanSource {
        val prefs = Prefs.get(context)
        val key = prefs.bduss + "|" + prefs.bdstoken
        val current = cached
        if (current != null && stamp == key) return current

        synchronized(SourceManager::class.java) {
            val again = cached
            if (again != null && stamp == key) return again
            val created: PanSource = CookieSource(context.applicationContext)
            cached = created
            stamp = key
            return created
        }
    }

    fun reset() {
        cached = null
        stamp = ""
    }
}