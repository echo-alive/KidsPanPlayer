package com.kids.panplayer.data

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 观看时长与续播进度。
 *
 * 时长按天累加，只累计"真正在播"的毫秒数，暂停不计。
 */
object WatchLog {

    private const val P_WATCH = "watch_"
    private const val P_PROG = "prog_"
    private const val KEY_LOCK = "lock_until"

    private fun todayKey(): String =
        P_WATCH + SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())

    /** 今天已看多少毫秒 */
    fun playedTodayMs(context: Context): Long {
        val prefs = Prefs.get(context)
        return prefs.getLong(todayKey(), 0L)
    }

    fun playedTodayMinutes(context: Context): Int =
        (playedTodayMs(context) / 60000L).toInt()

    /** 累加时长，并顺手清掉过期的每日记录，避免无限增长 */
    fun addPlayed(context: Context, ms: Long) {
        if (ms <= 0) return
        val prefs = Prefs.get(context)
        val key = todayKey()
        prefs.putLong(key, prefs.getLong(key, 0L) + ms)
        prefs.allKeys()
            .filter { it.startsWith(P_WATCH) && it != key }
            .forEach { prefs.remove(it) }
    }

    // ---- 本轮观看（退出再进来不清零）----
    private const val KEY_ROUND_USED = "round_used"
    private const val KEY_ROUND_AT = "round_at"

    /**
     * 这一段"一口气看"已经用掉的毫秒数。
     *
     * 孩子不想看当前这集、退出换别的片子时，剩余时间必须接着算，
     * 否则退一次就白送一整轮额度。只有真的隔了一段时间（超过休息间隔）才重新开始。
     */
    fun roundUsedMs(context: Context, gapMinutes: Int): Long {
        val p = Prefs.get(context)
        val at = p.getLong(KEY_ROUND_AT, 0L)
        if (at <= 0L) return 0L
        val gap = gapMinutes.coerceAtLeast(1) * 60_000L
        if (System.currentTimeMillis() - at > gap) {
            resetRound(context)
            return 0L
        }
        return p.getLong(KEY_ROUND_USED, 0L)
    }

    /** 累加本轮的已用时长，并把"最后一次在播"的时间戳刷新 */
    fun addRound(context: Context, ms: Long) {
        if (ms <= 0) return
        val p = Prefs.get(context)
        p.putLong(KEY_ROUND_USED, p.getLong(KEY_ROUND_USED, 0L) + ms)
        p.putLong(KEY_ROUND_AT, System.currentTimeMillis())
    }

    /** 结束一轮（比如进冷却锁之后），下次重新计时 */
    fun resetRound(context: Context) {
        val p = Prefs.get(context)
        p.putLong(KEY_ROUND_USED, 0L)
        p.putLong(KEY_ROUND_AT, 0L)
    }

    // ---- 冷却锁 ----
    fun lockUntil(context: Context): Long = Prefs.get(context).getLong(KEY_LOCK, 0L)

    fun lockFor(context: Context, minutes: Int) {
        if (minutes <= 0) return
        Prefs.get(context).putLong(KEY_LOCK, System.currentTimeMillis() + minutes * 60_000L)
    }

    fun clearLock(context: Context) {
        Prefs.get(context).putLong(KEY_LOCK, 0L)
    }

    fun isLocked(context: Context): Boolean = lockUntil(context) > System.currentTimeMillis()

    // ---- 续播进度 ----
    fun progress(context: Context, path: String): Long =
        Prefs.get(context).getLong(P_PROG + hashOf(path), 0L)

    fun setProgress(context: Context, path: String, ms: Long) {
        Prefs.get(context).putLong(P_PROG + hashOf(path), if (ms < 3000L) 0L else ms)
    }

    fun clearAll(context: Context) {
        val prefs = Prefs.get(context)
        prefs.allKeys()
            .filter { it.startsWith(P_WATCH) || it.startsWith(P_PROG) }
            .forEach { prefs.remove(it) }
        prefs.putLong(KEY_LOCK, 0L)
    }

    private fun hashOf(s: String): String {
        var h = 0
        for (c in s) h = h * 31 + c.code
        return Integer.toHexString(h)
    }
}