package com.kids.panplayer.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 扫码登录后走的就是这套接口（和网页版同一个后端）。
 *
 * 请求身份完全靠 Cookie（BDUSS / STOKEN / BAIDUID / PANWEB… 整组回带），
 * 查询参数里的 bdstoken 用来标识会话。
 */
class CookieSource(private val context: Context) : PanSource {

    override val displayName: String = "百度网盘"

    private val jar = PersistJar(Prefs.get(context))
    private val http = defaultHttp(jar)

    private fun prefs(): Prefs = Prefs.get(context)

    /** 最近一次换票据的 errno，方便报错时定位 */
    var lastErrno: Int = 0
        private set

    /**
     * 换 bdstoken。三条路依次试：
     *  1. 踩一次主页，让服务端补发 PANWEB 等 Cookie
     *  2. gettemplatevariable 接口
     *  3. 从主页 HTML 里正则捞
     */
    fun refreshToken(): String {
        val p = prefs()
        if (p.bduss.isNotBlank()) jar.seed("BDUSS", p.bduss)
        if (p.stoken.isNotBlank()) jar.seed("STOKEN", p.stoken)
        if (jar.get("BDUSS").isBlank()) throw PanException("还没有登录百度网盘")

        val home = try {
            okGet(http, "https://pan.baidu.com/disk/home")
        } catch (e: Exception) {
            ""
        }

        val url = "https://pan.baidu.com/api/gettemplatevariable" +
            "?clienttype=0&app_id=250528&web=1&fields=" +
            URLEncoder.encode("[\"bdstoken\",\"uk\"]", "UTF-8")

        lastErrno = 0
        val viaApi = try {
            val json = JSONObject(okGet(http, url))
            lastErrno = json.optInt("errno", 0)
            val result = json.resultMap()
            val uk = result.optLong("uk", 0L)
            if (uk > 0L) p.uk = uk
            result.optString("bdstoken")
        } catch (e: Exception) {
            ""
        }
        if (viaApi.isNotBlank()) {
            p.bdstoken = viaApi
            jar.persist()
            return viaApi
        }

        val m = Regex("\"bdstoken\"\\s*:\\s*\"([0-9a-zA-Z_\\-]{8,})\"").find(home)
        val viaHtml = m?.groupValues?.getOrNull(1) ?: ""
        if (viaHtml.isNotBlank()) {
            p.bdstoken = viaHtml
            jar.persist()
            return viaHtml
        }

        return ""
    }

    /** 列表接口不依赖票据，取不到也能继续 */
    private fun tokenOrEmpty(): String {
        val cached = prefs().bdstoken
        if (cached.isNotBlank()) return cached
        return try {
            refreshToken()
        } catch (e: Exception) {
            ""
        }
    }

    private fun ensureToken(): String {
        val cached = prefs().bdstoken
        if (cached.isNotBlank()) return cached
        val fresh = refreshToken()
        if (fresh.isBlank()) {
            throw PanException("播放票据获取失败（票据 errno $lastErrno）\n" + diag())
        }
        return fresh
    }

    private fun diag(): String {
        val count = jar.raw().split(";").count { it.contains('=') }
        return "（Cookie $count 项，BDUSS ${prefs().bduss.length} 位）"
    }

    private fun fail(errno: Int): Nothing {
        val msg = errText(errno)
        throw PanException(if (errno == -6 || errno == 111) msg + "\n" + diag() else msg)
    }

    /** 登录后自检：只取 1 条，确认根目录能不能读 */
    fun probe(): Int {
        val token = tokenOrEmpty()
        val url = "https://pan.baidu.com/api/list?order=name&desc=0&showempty=0&web=1" +
            "&page=1&start=0&limit=1&dir=%2F" +
            "&clienttype=0&channel=chunlei&app_id=250528&bdstoken=" +
            URLEncoder.encode(token, "UTF-8")
        val json = JSONObject(okGet(http, url))
        return json.optInt("errno", 0)
    }

    override suspend fun list(dir: String): List<PanFile> = withContext(Dispatchers.IO) {
        val token = tokenOrEmpty()
        val result = ArrayList<PanFile>()
        var start = 0
        var guard = 0

        while (guard++ < 30) {
            val url = "https://pan.baidu.com/api/list?order=name&desc=0&showempty=0&web=1" +
                "&page=1&start=$start&limit=1000" +
                "&dir=" + encPath(dir) +
                "&clienttype=0&channel=chunlei&app_id=250528&bdstoken=" +
                URLEncoder.encode(token, "UTF-8")

            val json = JSONObject(okGet(http, url))
            val errno = json.optInt("errno", 0)
            if (errno != 0) fail(errno)

            val arr = json.optJSONArray("list") ?: break
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                result.add(
                    PanFile(
                        fsId = o.optLong("fs_id"),
                        path = o.optString("path"),
                        name = o.optString("server_filename"),
                        isDir = o.optInt("isdir", 0) == 1,
                        size = o.optLong("size", 0L),
                        mtime = o.optLong("server_mtime", 0L)
                    )
                )
            }
            if (arr.length() < 1000) break
            start += 1000
        }
        result
    }

    // ---------------- 取播放地址 ----------------

    /** 从任意一层里抠出 dlink / 播放地址；百度这里 info 有时是对象有时是数组 */
    private fun pickUrl(o: JSONObject): String {
        val d = o.optString("dlink")
        if (d.isNotBlank()) return d
        for (k in listOf("url", "m3u8_url", "play_url", "m3u8")) {
            val v = o.optString(k)
            if (v.isNotBlank()) return v
        }
        return ""
    }

    private fun dlinkOf(json: JSONObject): String {
        json.optJSONArray("list")?.let { arr ->
            for (i in 0 until arr.length()) {
                val u = arr.optJSONObject(i)?.let { pickUrl(it) } ?: ""
                if (u.isNotBlank()) return u
            }
        }
        // info 可能是对象，也可能是数组（实测返回的是数组）
        json.optJSONObject("info")?.let { o ->
            val u = pickUrl(o)
            if (u.isNotBlank()) return u
        }
        json.optJSONArray("info")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = pickUrl(o)
                if (u.isNotBlank()) return u
                // 再往下一层（有些返回是 info:[{list:[{dlink}]}]）
                o.optJSONArray("list")?.let { inner ->
                    for (j in 0 until inner.length()) {
                        val uu = inner.optJSONObject(j)?.let { pickUrl(it) } ?: ""
                        if (uu.isNotBlank()) return uu
                    }
                }
            }
        }
        return ""
    }

    /** 在父目录的列表里找这个文件的 dlink（有些账号列表就带 dlink） */
    private fun dlinkFromList(dir: String, fsId: Long, token: String): String {
        val url = "https://pan.baidu.com/api/list?order=name&desc=0&showempty=0&web=1" +
            "&page=1&start=0&limit=1000&dir=" + encPath(dir) +
            "&clienttype=0&channel=chunlei&app_id=250528&bdstoken=" +
            URLEncoder.encode(token, "UTF-8")
        val json = JSONObject(okGet(http, url))
        val arr = json.optJSONArray("list") ?: return ""
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optLong("fs_id") == fsId) return o.optString("dlink")
        }
        return ""
    }

    private class Attempt(
        val name: String,
        val url: String,
        val ua: String = UA_BROWSER
    )

    override suspend fun playUrl(fsId: Long, path: String): PlaySource = withContext(Dispatchers.IO) {
        val token = ensureToken()
        val tk = URLEncoder.encode(token, "UTF-8")
        val app = "app_id=250528&channel=chunlei&clienttype=0"
        val quoted = URLEncoder.encode("[\"$fsId\"]", "UTF-8")
        val bare = URLEncoder.encode("[$fsId]", "UTF-8")
        val parent = if (path.contains('/')) path.substringBeforeLast('/').ifBlank { "/" } else "/"

        val attempts = listOf(
            // 实测唯一能过的组合：参数名 fsids，地址在 info 数组里
            Attempt(
                "fm/fsids",
                "https://pan.baidu.com/api/filemetas?fsids=$quoted&dlink=1&extra=1&web=1&$app&bdstoken=$tk"
            ),
            Attempt(
                "fm/fsids/web5",
                "https://pan.baidu.com/api/filemetas?fsids=$quoted&dlink=1&thumb=0&extra=1&web=5&$app&bdstoken=$tk"
            ),
            Attempt(
                "fm/fsids/无引号",
                "https://pan.baidu.com/api/filemetas?fsids=$bare&dlink=1&extra=1&web=1&$app&bdstoken=$tk"
            ),
            Attempt(
                "fm/target",
                "https://pan.baidu.com/api/filemetas?target=$quoted&dlink=1&web=5&$app&bdstoken=$tk"
            )
        )

        val report = StringBuilder()
        for (a in attempts) {
            val body = try {
                okGet(http, a.url, ua = a.ua)
            } catch (e: Exception) {
                report.append("\n· ${a.name}：空响应")
                continue
            }
            val json = try {
                JSONObject(body)
            } catch (e: Exception) {
                report.append("\n· ${a.name}：非 JSON")
                continue
            }
            val errno = json.optInt("errno", -999)
            if (errno != 0) {
                val msg = json.optString("errmsg").ifBlank { json.optString("error_msg") }
                val tail = if (msg.isNotBlank()) msg else body.take(50)
                report.append("\n· ${a.name}：$errno $tail")
                continue
            }
            val url = dlinkOf(json)
            if (url.isBlank()) {
                report.append("\n· ${a.name}：0 但无地址 " + body.take(60))
                continue
            }
            return@withContext PlaySource(url, url.contains(".m3u8", true))
        }

        // 最后一条路：直接在父目录列表里翻这个文件的 dlink
        val fromList = try {
            dlinkFromList(parent, fsId, token)
        } catch (e: Exception) {
            ""
        }
        if (fromList.isNotBlank()) return@withContext PlaySource(fromList)

        throw PanException("十种取流方式都试过了$report\n票据 ${token.length} 位，fsid $fsId")
    }
}