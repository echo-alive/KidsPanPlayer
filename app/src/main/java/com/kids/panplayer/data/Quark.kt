package com.kids.panplayer.data

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 夸克网盘（pan.quark.cn）。
 *
 * 和百度一样没有开放接口，全走网页端那套：
 *  - 扫码：uop 拿 token → 自己画二维码（内容是 su.quark.cn 的确认页链接）
 *          → 轮询换 service_ticket → account/info 换 Cookie（__pus / __puus）
 *  - 列表：drive.quark.cn/1/clouddrive/file/sort
 *  - 取流：drive.quark.cn/1/clouddrive/file/download 里的 download_url
 *
 * 注意：夸克的目录用 fid 标识（一串 32 位十六进制），不是路径，
 * 所以这里的 PanFile.path 存的就是 fid，fsId 恒为 0。
 */
object Quark {

    private const val REFERER = "https://pan.quark.cn/"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private const val API = "https://drive.quark.cn/1/clouddrive"
    private const val UOP = "https://uop.quark.cn/cas/ajax"

    private val jsonType = "application/json;charset=UTF-8".toMediaType()

    /** 扫码状态 */
    sealed class QrState {
        object Waiting : QrState()
        object Scanned : QrState()
        object Expired : QrState()
        data class Ticket(val ticket: String) : QrState()
    }

    /** 登录成功后拿到的东西 */
    data class Account(val cookie: String, val name: String, val vip: Boolean)

    private fun baseClient(jar: CookieJar? = null): OkHttpClient {
        val b = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
        if (jar != null) b.cookieJar(jar)
        return b.build()
    }

    private val client = baseClient()

    // ---------------- 列表 / 取流 ----------------

    suspend fun list(cookie: String, fid: String): List<PanFile> = withContext(Dispatchers.IO) {
        val out = ArrayList<PanFile>()
        var page = 1
        // 一页最多 200 条，季番多的文件夹一页放不下，往上翻到不满页为止
        while (page <= 10) {
            val url = "$API/file/sort?pr=ucpro&fr=pc&uc_param_str=" +
                "&pdir_fid=" + (fid.ifBlank { "0" }) +
                "&_page=$page&_size=200&_fetch_total=1&_fetch_sub_dirs=0" +
                "&_sort=file_type:asc,updated_at:desc"
            val obj = getJson(cookie, url)
            ensureOk(obj)
            val data = obj.optJSONObject("data")
            val arr = data?.optJSONArray("list") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("file_name")
                if (name.isBlank()) continue
                out.add(
                    PanFile(
                        fsId = 0L,
                        path = o.optString("fid"),
                        name = name,
                        isDir = o.optBoolean("dir", false),
                        size = o.optLong("size", 0L),
                        mtime = o.optLong("updated_at", 0L)
                    )
                )
            }
            if (arr.length() < 200) break
            page++
        }
        out
    }

    suspend fun playUrl(cookie: String, fid: String): PlaySource = withContext(Dispatchers.IO) {
        val body = JSONObject().put("fids", JSONArray().put(fid)).toString()
        val obj = postJson(cookie, "$API/file/download?pr=ucpro&fr=pc", body)
        ensureOk(obj)
        val data = obj.optJSONObject("data")
        val url = when {
            data == null -> ""
            data.has("download_url") -> data.optString("download_url")
            else -> data.optJSONArray("list")?.optJSONObject(0)?.optString("download_url") ?: ""
        }
        if (url.isBlank()) throw PanException("夸克没有返回下载地址，可能这个文件需要会员")
        PlaySource(url)
    }

    // ---------------- 扫码登录 ----------------

    /** 拿一次扫码的 token，并给出二维码要画的内容 */
    suspend fun createToken(): String = withContext(Dispatchers.IO) {
        val obj = getJson("", "$UOP/getTokenForQrcodeLogin?v=1.2")
        obj.optJSONObject("data")?.optJSONObject("members")?.optString("token")
            ?.takeIf { it.isNotBlank() }
            ?: throw PanException("拿不到夸克的登录二维码，检查一下电视网络")
    }

    /**
     * 二维码内容。
     *
     * 这条链路试过三种形态：
     *  1. 只有 su.quark.cn/4_eMHBJ?token=xx —— 手机提示「登录请求已过期」，
     *     因为夸克 App 是靠 client_id / ssb 判断"这是给哪个客户端授权"的。
     *  2. 直接给 b.quark.cn 的确认页并带 token —— App 当普通网页打开，
     *     拿不到 App 内的签名参数，还是失败。
     *  3. 现在：官方短链 + 完整参数。App 认这个域名会走扫码登录流程，
     *     再把 token 和客户端信息交给确认页。
     */
    fun qrContent(token: String): String {
        val biz = "S:custom|OPT:SAREA@0|OPT:IMMERSIVE@1|OPT:BACK_BTN_STYLE@0"
        return "https://su.quark.cn/4_eMHBJ" +
            "?token=" + token +
            "&client_id=532" +
            "&ssb=weblogin" +
            "&uc_param_str=" +
            "&uc_biz_str=" + java.net.URLEncoder.encode(biz, "UTF-8")
    }

    /** 轮询：手机扫了没有、确认了没有 */
    suspend fun poll(token: String): QrState = withContext(Dispatchers.IO) {
        val obj = try {
            getJson("", "$UOP/getServiceTicketByQrcodeToken?v=1.2&token=$token")
        } catch (e: Exception) {
            return@withContext QrState.Waiting
        }
        val ticket = obj.optJSONObject("data")
            ?.optJSONObject("members")
            ?.optString("service_ticket")
            .orEmpty()
        val status = obj.optInt("status", 0)
        val msg = obj.optString("message")
        when {
            ticket.isNotBlank() || status == 2000000 -> QrState.Ticket(ticket)
            // 50004002 = 登录请求已过期（网页端也是这么判的）
            status == 50004002 -> QrState.Expired
            // 50004001 = Query result is empty，还没人扫
            status == 50004001 -> QrState.Waiting
            msg.contains("empty") -> QrState.Waiting
            msg.contains("expire", true) || msg.contains("失效") || msg.contains("过期") ->
                QrState.Expired
            else -> QrState.Scanned
        }
    }

    /** 用 ticket 换 Cookie（__pus / __puus 这些），顺便读账号信息 */
    suspend fun exchange(ticket: String): Account = withContext(Dispatchers.IO) {
        val jar = Jar()
        val c = baseClient(jar)
        val url = "https://pan.quark.cn/account/info?st=$ticket&lw=scan"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .get()
            .build()
        val text = c.newCall(req).execute().use { it.body?.string().orEmpty() }
        val cookie = jar.dump()
        if (cookie.isBlank() || !cookie.contains("__puus")) {
            throw PanException("登录没成功（拿不到 Cookie），再扫一次试试")
        }
        val name = try {
            JSONObject(text).optJSONObject("data")?.optString("nickname").orEmpty()
        } catch (e: Exception) {
            ""
        }
        Account(cookie, name, false)
    }

    /** 二维码位图（自己画，不依赖服务端出图） */
    fun qrBitmap(content: String, size: Int = 720): Bitmap {
        val hints = HashMap<EncodeHintType, Any>()
        hints[EncodeHintType.MARGIN] = 1
        hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val off = y * size
            for (x in 0 until size) {
                pixels[off + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        bmp.setPixels(pixels, 0, size, 0, 0, size, size)
        return bmp
    }

    /**
     * 清掉登录页 WebView 里的夸克登录态（同步执行，不等回调）。
     *
     * 只清 App 自己的 Cookie 不够：网页登录态还留在 WebView 的 Cookie 和
     * localStorage 里，退出后一进登录页又会被读回来，表现就是"退不掉、换不了账号"。
     * removeAllCookies 的回调在部分电视 WebView 上根本不触发，所以这里直接清、
     * 再逐域把已知 cookie 置空兜底。
     */
    fun clearWebCookies() {
        try {
            val cm = android.webkit.CookieManager.getInstance()
            val domains = listOf(
                "https://pan.quark.cn",
                "https://quark.cn",
                "https://drive.quark.cn",
                "https://uop.quark.cn",
                "https://b.quark.cn",
                "https://su.quark.cn"
            )
            domains.forEach { d ->
                val raw = try {
                    cm.getCookie(d).orEmpty()
                } catch (e: Exception) {
                    ""
                }
                raw.split(";").forEach { kv ->
                    val name = kv.substringBefore("=").trim()
                    if (name.isNotEmpty()) {
                        try {
                            cm.setCookie(d, name + "=; Max-Age=0; Path=/")
                        } catch (e: Exception) {
                        }
                    }
                }
            }
            cm.removeAllCookies(null)
            cm.flush()
            // 网页可能把登录信息也放在 localStorage 里
            android.webkit.WebStorage.getInstance().deleteAllData()
        } catch (e: Exception) {
        }
    }

    // ---------------- 内部 ----------------

    private fun baseRequest(url: String, cookie: String): Request.Builder {
        val b = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .header("Accept", "application/json, text/plain, */*")
        if (cookie.isNotBlank()) b.header("Cookie", cookie)
        return b
    }

    private fun getJson(cookie: String, url: String): JSONObject {
        val req = baseRequest(url, cookie).get().build()
        val text = client.newCall(req).execute().use { it.body?.string().orEmpty() }
        if (text.isBlank()) throw PanException("夸克没有返回内容，可能是网络问题")
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            throw PanException("夸克返回了看不懂的内容，可能登录已失效")
        }
    }

    private fun postJson(cookie: String, url: String, body: String): JSONObject {
        val req = baseRequest(url, cookie)
            .post(body.toRequestBody(jsonType))
            .build()
        val text = client.newCall(req).execute().use { it.body?.string().orEmpty() }
        if (text.isBlank()) throw PanException("夸克没有返回内容，可能是网络问题")
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            throw PanException("夸克返回了看不懂的内容，可能登录已失效")
        }
    }

    /** status 401 / code 31001 之类统一翻成人话 */
    private fun ensureOk(obj: JSONObject) {
        val status = obj.optInt("status", 0)
        val code = obj.optInt("code", 0)
        if (status == 401 || code == 31001) {
            throw PanException("夸克登录已失效，请回首页重新登录夸克网盘")
        }
        if (code != 0) {
            val msg = obj.optString("message").ifBlank { "错误码 $code" }
            throw PanException("夸克：" + msg)
        }
    }

    /** 收集登录过程中的 Cookie，最后拼成一整串给播放器用 */
    private class Jar : CookieJar {
        private val store = HashMap<String, MutableList<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            for (c in cookies) {
                list.removeAll { it.name == c.name }
                list.add(c)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            store[url.host]?.toList() ?: emptyList()

        fun dump(): String {
            val all = LinkedHashMap<String, String>()
            for (list in store.values) {
                for (c in list) all[c.name] = c.value
            }
            return all.entries.joinToString("; ") { it.key + "=" + it.value }
        }
    }

    /** 扫码登录等待：每 1.5 秒问一次，超时就抛异常 */
    suspend fun awaitTicket(
        token: String,
        onState: (QrState) -> Unit,
        timeoutMs: Long = 150_000L
    ): String {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            when (val s = poll(token)) {
                is QrState.Ticket -> return s.ticket
                QrState.Waiting -> onState(QrState.Waiting)
                QrState.Scanned -> onState(QrState.Scanned)
                QrState.Expired -> throw PanException("二维码过期了")
            }
            delay(1500L)
        }
        throw PanException("二维码过期了")
    }
}