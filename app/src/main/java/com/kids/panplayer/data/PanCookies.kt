package com.kids.panplayer.data

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

private val BASE_URL: HttpUrl = "https://pan.baidu.com/".toHttpUrl()

/**
 * 持久化 Cookie 罐。
 *
 * 踩过的坑：只手工拼一个 "BDUSS=xxx" 去请求，服务端一律返回 errno -6（未登录）。
 * 浏览器访问百度时会带一整套 Cookie（BDUSS / STOKEN / BAIDUID / PANWEB / PSTM…），
 * 少一个都可能被判成未登录。所以这里把服务端下发的 Cookie 全量存下来，
 * 之后每次请求自动回带，并把响应里的新 Cookie 接着存。
 */
internal class PersistJar(private val prefs: Prefs) : CookieJar {

    private val store = LinkedHashMap<String, String>()

    init {
        for (part in prefs.cookieRaw.split(";")) {
            val t = part.trim()
            if (t.isEmpty()) continue
            val eq = t.indexOf('=')
            if (eq <= 0) continue
            store[t.substring(0, eq).trim()] = t.substring(eq + 1).trim()
        }
    }

    /** 当前完整的 Cookie 字符串，形如 "BDUSS=xxx; STOKEN=yyy" */
    fun raw(): String = store.entries.joinToString("; ") { "${it.key}=${it.value}" }

    fun get(name: String): String = store[name] ?: ""

    fun has(name: String): Boolean = store.containsKey(name)

    fun seed(name: String, value: String) {
        if (name.isNotBlank() && value.isNotBlank()) store[name] = value
    }

    fun seedAll(map: Map<String, String>) {
        for ((k, v) in map) seed(k, v)
    }

    fun persist() {
        val text = raw()
        if (text.isNotBlank()) prefs.cookieRaw = text
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        for (c in cookies) {
            if (c.value.isBlank()) store.remove(c.name) else store[c.name] = c.value
        }
        persist()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val out = ArrayList<Cookie>(store.size)
        for ((name, value) in store) {
            val c = runCatching {
                Cookie.parse(BASE_URL, "$name=$value; Path=/; Domain=.baidu.com")
            }.getOrNull()
            if (c != null && c.matches(url)) out.add(c)
        }
        return out
    }
}