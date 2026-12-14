package com.kids.panplayer.data

import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class PanException(message: String) : Exception(message)

/** 一个可播放的地址；hls 为 true 时需要按 m3u8 解析 */
data class PlaySource(val url: String, val hls: Boolean = false)

/** 网盘数据源：目前只有扫码登录后走网页接口这一种实现 */
interface PanSource {
    val displayName: String
    suspend fun list(dir: String): List<PanFile>
    suspend fun playUrl(fsId: Long, path: String): PlaySource
}

internal const val UA_BROWSER =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

/** 播放器取流时必须带的 UA，百度会校验 */
internal const val UA_PLAY = "pan.baidu.com"

internal fun defaultHttp(jar: CookieJar? = null): OkHttpClient {
    val builder = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
    if (jar != null) builder.cookieJar(jar)
    return builder.build()
}

internal fun okGet(
    client: OkHttpClient,
    url: String,
    cookie: String? = null,
    ua: String = UA_BROWSER
): String {
    val builder = Request.Builder()
        .url(url)
        .header("User-Agent", ua)
        .header("Referer", "https://pan.baidu.com/")
        .header("Accept", "application/json, text/plain, */*")
    if (!cookie.isNullOrBlank()) builder.header("Cookie", cookie)
    client.newCall(builder.build()).execute().use { response ->
        val body = response.body?.string() ?: ""
        if (body.isBlank()) {
            throw PanException("网络请求没有返回内容（HTTP ${response.code}）")
        }
        return body
    }
}

/** 路径编码：中文转义，但保留 "/" */
internal fun encPath(path: String): String =
    URLEncoder.encode(path, "UTF-8").replace("%2F", "/").replace("+", "%20")

internal fun errText(errno: Int): String = when (errno) {
    -6, 111 -> "登录信息无效（errno -6），需要重新扫码登录"
    -7, 31066, 2 -> "文件或目录不存在"
    -9 -> "没有权限访问这个目录"
    -10 -> "云盘容量不足"
    4 -> "请求太频繁，稍等一下再试"
    12 -> "播放票据失效（errno 12）"
    112 -> "登录已过期，请重新扫码登录"
    else -> "百度接口返回错误码 $errno"
}

/**
 * 百度的 "result" 字段有时是对象、有时是数组
 * （gettemplatevariable 返回的就是 [{"bdstoken":"...","uk":123}]），
 * 这里统一摊平成一个对象再取值。
 */
internal fun JSONObject.resultMap(): JSONObject {
    val merged = JSONObject()

    val obj = optJSONObject("result")
    if (obj != null) {
        obj.keys().forEach { key -> merged.put(key, obj.get(key)) }
    }

    val arr = optJSONArray("result")
    if (arr != null) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            item.keys().forEach { key -> merged.put(key, item.get(key)) }
        }
    }

    return merged
}