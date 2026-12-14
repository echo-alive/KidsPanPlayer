package com.kids.panplayer.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.kids.panplayer.data.LocalFiles
import com.kids.panplayer.data.Prefs
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * 视频首帧封面。
 *
 * 做「海报墙」的封面用：拿本地文件 / SAF 文档 / 网盘直链抽一帧存到缓存目录，
 * 下次直接读图，不用再解码。抓不到就返回 null，界面自己退回落色块占位。
 *
 * 缓存键的注意点：网盘直链每次播放都会变（签名不一样），所以 Remote 的键用的是
 * 「文件路径」而不是直链。否则同一个文件每次都是新键，缓存永远命不中，
 * 每次进首页都得重新联网抽帧，缓存目录还会无限长大。
 */
object Thumb {

    /** 封面来源 */
    sealed class Source {
        /** U 盘 / 内置存储里的绝对路径 */
        data class Local(val path: String) : Source()

        /** 系统目录选择器给的 content:// 地址 */
        data class Doc(val uri: Uri) : Source()

        /**
         * 网盘直链，必须带 UA / Referer / Cookie。
         * [id] 是稳定标识（文件路径）：同一个文件换了几次直链，还是同一张封面。
         */
        data class Remote(
            val url: String,
            val headers: Map<String, String>,
            val id: String = url
        ) : Source()

        /** 本地海报图：直接读图片文件解码，不走抽帧 */
        data class LocalImage(val path: String) : Source()

        /** 网盘海报图：直链就是一张图片，直接下载解码 */
        data class RemoteImage(
            val url: String,
            val headers: Map<String, String>,
            val id: String
        ) : Source()
    }

    /** 目录海报的缓存键：同一个目录换几次直链都对应同一张图 */
    fun dirKey(dirPath: String): String = "dir:" + dirPath

    /** 退出播放器那一刻的截图键：按视频路径存，首页上次观看封面优先用它 */
    fun lastShotKey(path: String): String = "lastshot:" + path

    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    /** 首页和播放页会同时要图，按字节算，别让几张 1080p 的帧把内存顶爆 */
    private val mem = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val running = HashSet<String>()

    /** 同一个来源已经在抓了：后来的人排队等结果，不能直接丢掉（丢了界面就一直空着） */
    private val waiting = HashMap<String, MutableList<(Bitmap?) -> Unit>>()

    /** 同一个来源算出来的缓存键，用来做 tag 比对和缓存文件名 */
    fun keyOf(src: Source): String = when (src) {
        is Source.Local -> "f:" + src.path
        is Source.Doc -> "d:" + src.uri.toString()
        is Source.Remote -> "u:" + src.id
        is Source.LocalImage -> "lf:" + src.path
        is Source.RemoteImage -> "img:" + src.id
    }

    fun peek(key: String): Bitmap? = mem.get(key)

    /**
     * 只读已缓存的图（内存 → 磁盘），不联网、不抽帧。
     * 用来读目录海报这类「按固定键存好」的封面；缓存没有就回 null，界面自己兜底。
     */
    fun loadCached(ctx: Context, key: String, onDone: (Bitmap?) -> Unit) {
        mem.get(key)?.let { onDone(it); return }
        val app = ctx.applicationContext
        pool.execute {
            val bmp = readFromDisk(app, key)
            if (bmp != null) mem.put(key, bmp)
            main.post { runCatching { onDone(bmp) } }
        }
    }

    /**
     * 上次播放过的那个视频该用哪个来源抓封面。
     * 首页和播放页都靠它，保证两边算出来的缓存键完全一致。
     */
    fun sourceForLast(ctx: Context): Source? {
        val p = Prefs.get(ctx)
        val path = p.lastPath
        if (path.isBlank()) return null
        return when {
            p.lastLocal -> {
                // 路径能直接读最省事；电视上没给存储权限时读不了，改走 SAF
                val readable = path.startsWith("/") &&
                        runCatching { File(path).canRead() }.getOrDefault(false)
                if (readable) Source.Local(path)
                else LocalFiles.uriOf(ctx, path)?.let { Source.Doc(it) } ?: Source.Local(path)
            }
            p.lastQuark -> {
                if (p.lastDlink.isBlank()) return null
                val headers = HashMap<String, String>()
                headers["User-Agent"] = UA_QUARK
                headers["Referer"] = "https://pan.quark.cn/"
                if (p.quarkCookie.isNotBlank()) headers["Cookie"] = p.quarkCookie
                Source.Remote(p.lastDlink, headers, "quark:" + path)
            }
            p.lastDlink.isNotBlank() -> {
                val headers = HashMap<String, String>()
                headers["User-Agent"] = "pan.baidu.com"
                headers["Referer"] = "https://pan.baidu.com/disk/home"
                if (p.cookieRaw.isNotBlank()) headers["Cookie"] = p.cookieRaw
                Source.Remote(p.lastDlink, headers, "pan:" + path)
            }
            else -> null
        }
    }

    /**
     * 把已经拿到的画面直接存成封面（播放页抓帧用）。
     * 压缩和写盘都放后台：这是从 PixelCopy 回调里调过来的，在主线程压会卡一下画面。
     */
    fun store(ctx: Context, key: String, bmp: Bitmap) {
        val app = ctx.applicationContext
        pool.execute {
            runCatching {
                val small = shrink(bmp, 640)
                mem.put(key, small)
                save(app, key, small)
            }
        }
    }

    /**
     * [overrideKey] 自定义缓存键：目录海报这类要按「目录路径」存取的来源，
     * 直接用目录键，避免来源键和读取键对不上。
     */
    fun load(
        ctx: Context,
        src: Source,
        force: Boolean = false,
        overrideKey: String? = null,
        onDone: (Bitmap?) -> Unit
    ) {
        val app = ctx.applicationContext
        val key = overrideKey ?: keyOf(src)
        if (force) invalidate(app, key)
        mem.get(key)?.let {
            if (!force) {
                onDone(it)
                return
            }
        }

        synchronized(lock) {
            if (running.contains(key)) {
                // 已经在抓了：挂上去等同一个结果
                waiting.getOrPut(key) { mutableListOf() }.add(onDone)
                return
            }
            running.add(key)
        }

        pool.execute {
            val bmp = try {
                readFromDisk(app, key) ?: grab(app, src)?.also { save(app, key, it) }
            } catch (t: Throwable) {
                null
            }
            if (bmp != null) mem.put(key, bmp) else markFailed(app, key)

            val callbacks = synchronized(lock) {
                running.remove(key)
                val list = waiting.remove(key) ?: mutableListOf()
                list.add(onDone)
                list
            }
            main.post { callbacks.forEach { cb -> runCatching { cb(bmp) } } }
        }
    }

    /** 清掉某个键的内存图和磁盘缓存，强制下次重新抓取（刷新封面用） */
    fun invalidate(ctx: Context, key: String) {
        val app = ctx.applicationContext
        mem.remove(key)
        runCatching { fileOf(app, key).delete() }
        runCatching { failOf(app, key).delete() }
    }

    fun clear(ctx: Context) {
        mem.evictAll()
        synchronized(lock) {
            running.clear()
            waiting.clear()
        }
        runCatching { dir(ctx).deleteRecursively() }
    }

    // ---------------- 内部 ----------------

    private fun dir(ctx: Context): File =
        File(ctx.cacheDir, "thumbs").apply { if (!exists()) mkdirs() }

    private fun fileOf(ctx: Context, key: String): File = File(dir(ctx), md5(key) + ".jpg")

    private fun failOf(ctx: Context, key: String): File = File(dir(ctx), md5(key) + ".fail")

    private fun readFromDisk(ctx: Context, key: String): Bitmap? {
        val f = fileOf(ctx, key)
        if (!f.exists() || f.length() == 0L) return null
        return runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
    }

    private fun save(ctx: Context, key: String, bmp: Bitmap) {
        runCatching {
            FileOutputStream(fileOf(ctx, key)).use {
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, it)
            }
            failOf(ctx, key).delete()
        }
    }

    private fun markFailed(ctx: Context, key: String) {
        val f = failOf(ctx, key)
        // 失败标记保留 6 小时，过期再试一次（直链/文件可能会变）
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 6 * 3600_000L) return
        runCatching {
            f.delete()
            f.createNewFile()
        }
    }

    private fun recentlyFailed(ctx: Context, key: String): Boolean {
        val f = failOf(ctx, key)
        return f.exists() && System.currentTimeMillis() - f.lastModified() < 6 * 3600_000L
    }

    private fun grab(ctx: Context, src: Source): Bitmap? {
        if (recentlyFailed(ctx, keyOf(src))) return null
        val r = MediaMetadataRetriever()
        try {
            when (src) {
                is Source.Local -> {
                    // 个别电视直接给路径打不开（U 盘挂载路径权限特殊），换成 fd 再试
                    val ok = runCatching { r.setDataSource(src.path) }.isSuccess
                    if (!ok) FileInputStream(src.path).use { r.setDataSource(it.fd) }
                }
                is Source.Doc -> {
                    // 先走文件描述符：部分电视 ROM 的 ContentResolver + Uri 那条路会直接抛异常
                    val afd = runCatching {
                        ctx.contentResolver.openAssetFileDescriptor(src.uri, "r")
                    }.getOrNull()
                    if (afd != null) {
                        afd.use {
                            r.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                        }
                    } else {
                        r.setDataSource(ctx, src.uri)
                    }
                }
                is Source.Remote -> {
                    // 自建数据源能带上 Cookie/Referer，还能跟 302/https；
                    // 拿不到就退回 MMR 原生那套（成功率低，但聊胜于无）
                    var ok = false
                    if (Build.VERSION.SDK_INT >= 23) {
                        val mds = HttpMediaDataSource.open(src.url, src.headers)
                        if (mds != null) {
                            ok = runCatching { r.setDataSource(mds) }.isSuccess
                            if (!ok) runCatching { mds.close() }
                        }
                    }
                    if (!ok) r.setDataSource(src.url, HashMap(src.headers))
                }
                is Source.LocalImage -> {
                    // 海报是图片文件，直接解码，不需要抽帧
                    FileInputStream(src.path).use {
                        BitmapFactory.decodeFileDescriptor(it.fd)?.let { frame ->
                            return shrink(frame, 640)
                        }
                    }
                    return null
                }
                is Source.RemoteImage -> {
                    // 海报直链就是一张图，下载流直接解码
                    val conn = (URL(src.url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 15000
                        instanceFollowRedirects = true
                        src.headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    }
                    return try {
                        conn.inputStream.use { stream ->
                            BitmapFactory.decodeStream(stream)?.let { shrink(it, 640) }
                        }
                    } finally {
                        runCatching { conn.disconnect() }
                    }
                }
            }
            // 往前 3 秒抓，避开片头黑场
            val frame = r.getFrameAtTime(3_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.getFrameAtTime(0L)
            return frame?.let { shrink(it, 640) }
        } catch (t: Throwable) {
            return null
        } finally {
            runCatching { r.release() }
        }
    }

    /** 缩到 640 宽以内，别把原尺寸存下来占空间 */
    private fun shrink(src: Bitmap, maxW: Int): Bitmap {
        if (src.width <= maxW) return src
        val h = (src.height.toFloat() * maxW / src.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, maxW, h, true)
    }

    private fun md5(s: String): String {
        val d = MessageDigest.getInstance("MD5").digest(s.toByteArray())
        val sb = StringBuilder()
        for (b in d) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    private const val UA_QUARK =
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/120.0.0.0 Mobile Safari/537.36"
}