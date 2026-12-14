package com.kids.panplayer.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 百度扫码登录。
 *
 * 流程（和网页版「扫码登录」完全一致）：
 *  1. getqrcode  -> 拿到 sign 和二维码图片
 *  2. 轮询 channel/unicast -> 手机扫码后拿到临时 v
 *  3. qrbdusslogin -> 用 v 换正式的 BDUSS / STOKEN（在 Set-Cookie 里）
 *  4. gettemplatevariable -> 换取 bdstoken，之后所有接口都用它
 */
object QrLogin {

    /** 一次扫码会话 */
    class Session(val sign: String, val gid: String, val qr: Bitmap)

    sealed class Result {
        object Waiting : Result()
        object Scanned : Result()
        data class Success(
            val bduss: String,
            val stoken: String,
            val cookies: Map<String, String> = emptyMap()
        ) : Result()
        data class Failure(val message: String) : Result()
    }

    private class Jar : CookieJar {
        private val store = HashMap<String, MutableList<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val list = store.getOrPut(url.host) { mutableListOf() }
            for (c in cookies) {
                list.removeAll { it.name == c.name }
                list.add(c)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val list = store[url.host] ?: return emptyList()
            return list.filter { it.matches(url) }
        }

        fun value(name: String): String? {
            for (list in store.values) {
                for (c in list) {
                    if (c.name == name) return c.value
                }
            }
            return null
        }

        /** 把整罐 Cookie 导出，登录后一起存下来 */
        fun dump(): Map<String, String> {
            val out = HashMap<String, String>()
            for (list in store.values) {
                for (c in list) out[c.name] = c.value
            }
            return out
        }

        fun remove(vararg names: String) {
            for (list in store.values) list.removeAll { it.name in names }
        }
    }

    private fun newClient(jar: CookieJar = Jar()): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .cookieJar(jar)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

    suspend fun createSession(): Session = withContext(Dispatchers.IO) {
        val gid = UUID.randomUUID().toString().replace("-", "").uppercase()
        val client = newClient()
        val now = System.currentTimeMillis()
        val url = "https://passport.baidu.com/v2/api/getqrcode?lp=pc&qrloginfrom=pc" +
            "&gid=$gid&apiver=v3&tpl=netdisk&tt=$now&_=$now"

        val body = client.newCall(
            Request.Builder().url(url).header("User-Agent", UA_BROWSER).build()
        ).execute().use { it.body?.string() ?: "" }

        val json = try {
            JSONObject(body)
        } catch (e: Exception) {
            throw PanException("二维码获取失败，请检查电视的网络")
        }
        if (json.optInt("errno", -1) != 0) {
            throw PanException("二维码获取失败（errno ${json.optInt("errno")}）")
        }
        val sign = json.optString("sign")
        if (sign.isBlank()) throw PanException("二维码获取失败：没有 sign")

        var imgUrl = json.optString("imgurl").replace("\\", "")
        if (imgUrl.isBlank()) throw PanException("二维码获取失败：没有图片地址")
        if (!imgUrl.startsWith("http")) imgUrl = "https://$imgUrl"

        val bytes = client.newCall(
            Request.Builder().url(imgUrl)
                .header("User-Agent", UA_BROWSER)
                .header("Referer", "https://pan.baidu.com/")
                .build()
        ).execute().use { it.body?.bytes() }

        val bitmap = if (bytes != null && bytes.isNotEmpty()) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            null
        }
        if (bitmap == null) throw PanException("二维码图片下载失败")

        Session(sign, gid, bitmap)
    }

    /**
     * 轮询登录状态，直到成功、失效或超时。
     * [onState] 会在 IO 线程被回调，界面层需要自己切主线程。
     */
    suspend fun awaitLogin(
        session: Session,
        timeoutMs: Long = 180_000L,
        onState: (Result) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        val jar = Jar()
        val client = newClient(jar)
        val deadline = System.currentTimeMillis() + timeoutMs
        var scanned = false

        while (System.currentTimeMillis() < deadline) {
            delay(2000L)
            val now = System.currentTimeMillis()
            val url = "https://passport.baidu.com/channel/unicast?channel_id=${session.sign}" +
                "&tpl=netdisk&gid=${session.gid}&apiver=v3&tt=$now&_=$now"

            val text = try {
                client.newCall(
                    Request.Builder().url(url).header("User-Agent", UA_BROWSER).build()
                ).execute().use { it.body?.string() ?: "" }
            } catch (e: Exception) {
                continue
            }

            val json = try {
                JSONObject(text)
            } catch (e: Exception) {
                continue
            }
            if (json.optInt("errno", -1) != 0) continue

            val channelV = json.optString("channel_v")
            if (channelV.isBlank()) continue

            val cv = try {
                JSONObject(channelV)
            } catch (e: Exception) {
                continue
            }
            val status = cv.optInt("status", -1)
            val v = cv.optString("v")

            if (status == 0 && v.isNotBlank()) {
                // passport 页面会给未登录访客写一个匿名 BDUSS，
                // 不清掉的话它会顶替真正的登录态，导致后面全是 errno -6
                jar.remove("BDUSS", "STOKEN")

                var resp = bdussLogin(client, v)
                if (resp.errno != 0) {
                    delay(600L)
                    resp = bdussLogin(client, v)
                }

                val fromJar = jar.value("BDUSS") ?: ""
                val bduss = if (fromJar.isNotBlank()) fromJar else resp.bduss

                if (resp.ok && resp.errno == 0 && bduss.isNotBlank()) {
                    val done = Result.Success(bduss, jar.value("STOKEN") ?: "", jar.dump())
                    onState(done)
                    return@withContext done
                }

                val fail = Result.Failure(
                    "登录未完成（errno ${resp.errno}）\n" + resp.snippet
                )
                onState(fail)
                return@withContext fail
            }

            if (status == 1 && !scanned) {
                scanned = true
                onState(Result.Scanned)
            }

            if (status == 2) {
                val fail = Result.Failure("二维码已失效，请刷新")
                onState(fail)
                return@withContext fail
            }
        }

        val timeout = Result.Failure("二维码已过期，请点「刷新二维码」")
        onState(timeout)
        timeout
    }

    private class LoginResp(
        val ok: Boolean,
        val errno: Int,
        val bduss: String,
        val snippet: String
    )

    private fun bdussLogin(client: OkHttpClient, v: String): LoginResp {
        val now = System.currentTimeMillis()
        // 这个 v 可能含 + / = 等字符，必须转义，否则拼进 URL 会被解坏
        val url = "https://passport.baidu.com/v3/login/main/qrbdusslogin?bduss=" +
            URLEncoder.encode(v, "UTF-8") +
            "&tpl=netdisk&apiver=v3&loginVersion=v5&qrcode=1" +
            "&tt=$now&time=${now / 1000}&callback="

        return try {
            client.newCall(
                Request.Builder().url(url).header("User-Agent", UA_BROWSER).build()
            ).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    return@use LoginResp(false, -1, "", "HTTP ${resp.code}")
                }

                // 带 callback= 时返回的是 ({"errno":0,...}) 这种包了一层的 JSON
                var text = body.trim()
                if (text.startsWith("(") && text.endsWith(")")) {
                    text = text.substring(1, text.length - 1)
                }
                if (text.startsWith("{") && !text.endsWith("}")) {
                    text = text.substringBeforeLast("}")
                }

                var errno = 0
                var inner = ""
                try {
                    val json = JSONObject(text)
                    errno = json.optInt("errno", 0)
                    val data = json.optJSONObject("data")
                    inner = data?.optString("bduss") ?: ""
                } catch (e: Exception) {
                    // 不是 JSON 就当作正常（有些情况直接返回空体）
                }
                LoginResp(true, errno, inner, text.take(120))
            }
        } catch (e: Exception) {
            LoginResp(false, -2, "", e.message ?: "网络异常")
        }
    }

    /** 保存登录凭据，并当场自检一次能否读到网盘目录 */
    suspend fun saveAccount(
        context: Context,
        bduss: String,
        stoken: String,
        extraCookies: Map<String, String> = emptyMap()
    ) {
        withContext(Dispatchers.IO) {
            val prefs = Prefs.get(context)

            // 整组 Cookie 一起存（浏览器就是这么带的），只存 BDUSS 会被判未登录
            val jar = PersistJar(prefs)
            jar.seedAll(extraCookies)
            jar.seed("BDUSS", bduss)
            jar.seed("STOKEN", stoken)
            jar.persist()

            prefs.bduss = bduss
            prefs.stoken = stoken
            prefs.bdstoken = ""
            SourceManager.reset()

            val source = CookieSource(context)

            var tokenErrno = 0
            try {
                source.refreshToken()
                tokenErrno = source.lastErrno
            } catch (e: Exception) {
                tokenErrno = -999
            }

            val listErrno = try {
                source.probe()
            } catch (e: Exception) {
                -999
            }

            if (listErrno != 0) {
                val count = PersistJar(prefs).raw().split(";").count { it.contains('=') }
                throw PanException(
                    "登录信息已保存，但读不到网盘：${errText(listErrno)}\n" +
                        "票据 errno $tokenErrno · Cookie $count 项 · BDUSS ${bduss.length} 位"
                )
            }
        }
    }
}