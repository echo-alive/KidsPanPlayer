package com.kids.panplayer.util

import android.media.MediaDataSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 把网盘直链包装成"可随机读"的数据源，专门喂给 MediaMetadataRetriever 抽封面。
 * 为什么不用 MMR 自带的网络栈：它只认最朴素的 HTTP，传不了 Cookie / Referer，
 * 遇到 https 直链或 302 跳转就废，电视系统上基本抽不出帧。这里自己按 Range
 * 分块拉数据，做到和读本地文件一样的效果。
 *
 * 注意：MediaDataSource 是 API 23 才有的类。本类只在 Build.VERSION.SDK_INT >= 23
 * 的分支里被加载，5.0/5.1 不会走到这里；注解只是让 lint 知道这是有意为之。
 */
@android.annotation.SuppressLint("NewApi")
class HttpMediaDataSource(
    private val url: String,
    private val headers: Map<String, String>,
    private val length: Long
) : MediaDataSource() {

    private var blockStart = -1L
    private var block: ByteArray? = null

    override fun getSize(): Long = length

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= length) return -1
        val want = minOf(size.toLong(), length - position).toInt()
        val start = position / BLOCK * BLOCK
        var data = block
        if (data == null || blockStart != start) {
            data = fetch(start)
            block = data
            blockStart = start
        }
        if (data.isEmpty()) return -1
        val from = (position - start).toInt()
        if (from >= data.size) return -1
        val n = minOf(want, data.size - from)
        System.arraycopy(data, from, buffer, offset, n)
        return n
    }

    override fun close() {
        block = null
        blockStart = -1L
    }

    private fun fetch(start: Long): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("Range", "bytes=$start-${start + BLOCK - 1}")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("http $code")
            // 206＝服务器按 Range 给了这一块；200 表示它无视 Range 要回整个文件，
            // 这时候绝不能 readBytes()，几百兆会直接把电视搞崩
            val partial = code == 206
            if (!partial && start > 0L) throw IOException("server ignores range")
            val out = ByteArrayOutputStream(BLOCK.toInt())
            val buf = ByteArray(64 * 1024)
            var left = BLOCK.toInt()
            conn.inputStream.use { input ->
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, left))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    left -= n
                }
            }
            out.toByteArray()
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    companion object {
        private const val BLOCK = 1024 * 1024L

        /** 先探一下文件总长，顺便验证直链还活着；拿不到长度就当失败 */
        fun open(url: String, headers: Map<String, String>): HttpMediaDataSource? = try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("Range", "bytes=0-0")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val len = try {
                val total = conn.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                when {
                    total != null && total > 0 -> total
                    conn.contentLength > 0 -> conn.contentLength.toLong()
                    else -> -1L
                }
            } finally {
                runCatching { conn.disconnect() }
            }
            if (len > 0) HttpMediaDataSource(url, headers, len) else null
        } catch (t: Throwable) {
            null
        }
    }
}
