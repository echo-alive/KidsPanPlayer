package com.kids.panplayer.util

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 在线更新：从 GitHub Releases 取最新版本。
 *
 * 发版约定（在 GitHub 上发 Release 时照此来）：
 * - tag_name 用 `v<versionCode>`，例如 `v81`；也兼容 `v1.3.63-81`，取里面第一个数字当 versionCode。
 * - Release 标题/正文写版本名和更新说明；assets 里挂一个 `.apk` 安装包。
 *
 * 仓库地址在下面两个常量里填好（owner 是 GitHub 用户名，repo 是仓库名）。
 */
object UpdateChecker {

    // GitHub 仓库信息（owner 是用户名，repo 是仓库名）
    const val REPO_OWNER = "echo-alive"
    const val REPO_NAME = "KidsPanPlayer"

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val notes: String,
        val apkUrl: String,
        val size: Long
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    val configured: Boolean
        get() = REPO_OWNER.isNotBlank() && REPO_NAME.isNotBlank()

    /** 拉取最新 Release；没有发布、仓库没配或解析失败都返回 null */
    fun check(): UpdateInfo? {
        if (!configured) return null
        return runCatching {
            val url = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "KidsPanPlayer")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string() ?: return@runCatching null
                val json = JSONObject(body)
                val tag = json.optString("tag_name")
                val name = json.optString("name").ifBlank { tag }
                val notes = json.optString("body").orEmpty()

                // 找挂上来的 apk 附件
                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                var size = 0L
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val download = a.optString("browser_download_url")
                        if (download.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = download
                            size = a.optLong("size", 0L)
                            break
                        }
                    }
                }
                if (apkUrl.isBlank()) return@runCatching null

                val code = versionCodeFromTag(tag, notes) ?: return@runCatching null
                UpdateInfo(code, name, notes, apkUrl, size)
            }
        }.getOrNull()
    }

    /** tag 形如 v81 / v1.3.63-81；正文里若写了 versionCode:81 优先用它 */
    private fun versionCodeFromTag(tag: String, notes: String): Int? {
        val inline = Regex("versionCode[:=]\\s*(\\d+)", RegexOption.IGNORE_CASE)
            .find(notes)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (inline != null) return inline
        return Regex("(\\d+)").find(tag)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    /** 下载 apk 到应用缓存目录，回调进度（0~100）；完成返回文件 */
    fun download(ctx: Context, apkUrl: String, onProgress: (Int) -> Unit): File? {
        return runCatching {
            val req = Request.Builder().url(apkUrl)
                .header("User-Agent", "KidsPanPlayer").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body ?: return@runCatching null
                val total = body.contentLength()
                val dest = File(ctx.cacheDir, "update.apk")
                dest.delete()
                body.byteStream().use { input ->
                    dest.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var read: Int
                        var done = 0L
                        var lastPct = -1
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            done += read
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
                if (dest.length() > 0) dest else null
            }
        }.getOrNull()
    }
}
