package com.kids.panplayer.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import com.kids.panplayer.data.Prefs
import com.kids.panplayer.databinding.ActivityQuarkWebBinding
import com.kids.panplayer.util.ThemeKit
import com.kids.panplayer.util.focusAllClickable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.toast

/**
 * 夸克网盘登录（网页版方案）。
 *
 * 为什么不用自己拼二维码：
 * 夸克的扫码 token 是给 PC 网页登录框用的，接口不对外，参数一改就失效，
 * 之前一直卡在「登录请求已过期」。这里直接把官方登录页放进 WebView，
 * 屏幕上显示的就是夸克官方二维码，手机一扫一定认；登录成功后
 * 从 CookieManager 里把 Cookie 取出来存本地，后续接口都带它。
 */
class QuarkWebLoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQuarkWebBinding
    private lateinit var prefs: Prefs

    private val handler = Handler(Looper.getMainLooper())
    private var logged = false
    private var injectTries = 0

    private val watchCookie = object : Runnable {
        override fun run() {
            if (logged) return
            val cookie = CookieManager.getInstance().getCookie("https://pan.quark.cn").orEmpty()
            if (cookie.contains("__puus")) {
                onLogged(cookie)
                return
            }
            handler.postDelayed(this, 1000L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super 之前定主题，晚一步界面就按旧配色建好了
        ThemeKit.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityQuarkWebBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 遥控器：凡是能点的都要能被选中
        binding.root.focusAllClickable()
        prefs = Prefs.get(this)

        binding.btnBack.focusFx()
        binding.btnQr.focusFx()
        binding.btnBack.post { binding.btnBack.requestFocus() }
        binding.btnBack.setOnClickListener { finish() }
        binding.btnQr.setOnClickListener {
            // 备用：仍保留原来自己画二维码那套
            startActivity(Intent(this, QuarkLoginActivity::class.java))
            finish()
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(binding.webView, true)

        with(binding.webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            // 用桌面 UA，拿到的才是带扫码登录的 PC 页面
            userAgentString =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                cookieManagerFlush()
                checkOnce()
                injectTries = 0
                handler.postDelayed({ beautify() }, 600L)
            }
        }
        binding.webView.webChromeClient = WebChromeClient()

        val switching = intent.getBooleanExtra("switch", false)
        // 换账号，或者本来就是未登录状态：先把网页里可能残留的旧登录态清掉，
        // 否则页面会带着上一个账号直接进来，看起来像"退不掉"
        if (switching || !prefs.quarkLogged()) {
            com.kids.panplayer.data.Quark.clearWebCookies()
            binding.webView.clearCache(true)
            binding.webView.clearHistory()
            if (switching) binding.tvState.text = "已退出原账号，请扫码登录新账号"
        }
        // 给 WebView 一点时间把 Cookie 落盘删掉，再打开页面，
        // 否则可能又读到上一秒的旧登录态
        handler.postDelayed({
            binding.webView.loadUrl("https://pan.quark.cn/")
            handler.postDelayed(watchCookie, 1500L)
        }, 350L)
    }

    /**
     * 把夸克官网登录页"压"成只有一张大二维码：
     * 隐藏页头、左侧宣传区，弹窗居中放大，canvas 用 pixelated 放大保持锐利，
     * 这样电视上看到的就是一张码，扫码走的是夸克官方流程，不会失效。
     */
    private fun beautify() {
        val js = """
            (function(){
              try{
                var q=document.querySelector('.qrcode-container');
                if(!q){
                  // 页面没自动弹登录框时，主动点一下"登录"入口，把二维码叫出来
                  var els=document.querySelectorAll('a,button,div,span,p');
                  for(var k=0;k<els.length;k++){
                    var t=(els[k].innerText||'').trim();
                    if(t==='登录'||t==='立即登录'||t==='登录/注册'||t==='扫码登录'){
                      try{els[k].click();}catch(e){}
                      return 'clicked';
                    }
                  }
                  return 'no';
                }
                var flex=document.querySelector('.HomeLayout--flex-wrap--gKhQ5r4');
                if(flex){flex.style.setProperty('transform','none','important');}
                var hd=document.querySelector('.CommonHeader--wrap--SwKpFik');
                if(hd){hd.style.setProperty('display','none','important');}
                var left=document.querySelector('.first-screen > .left');
                if(left){left.style.setProperty('display','none','important');}
                var right=document.querySelector('.first-screen > .right');
                if(right){right.style.cssText='display:flex!important;align-items:center;justify-content:center;width:100%!important;height:100vh!important;margin:0!important;padding:0!important;';}
                var modal=q.closest('[class*="LoginComponent--modal"]');
                if(modal){
                  modal.style.setProperty('transform','scale(1.7)','important');
                  modal.style.setProperty('transform-origin','center center','important');
                  modal.style.setProperty('box-shadow','none','important');
                }
                var cvs=document.getElementsByTagName('canvas');
                for(var i=0;i<cvs.length;i++){cvs[i].style.setProperty('image-rendering','pixelated','important');}
                document.body.style.setProperty('background','#0f1318','important');
                document.documentElement.style.setProperty('overflow','hidden','important');
                return 'ok';
              }catch(e){return 'err';}
            })();
        """.trimIndent()
        binding.webView.evaluateJavascript(js) { r ->
            // 二维码是异步渲染的，没找到就再等等
            if (r != null && r.contains("no") && injectTries < 25) {
                injectTries++
                handler.postDelayed({ beautify() }, 700L)
            }
        }
    }

    /** 页面刚打开也检查一次，避免已经登录过还让家长再扫 */
    private fun checkOnce() {
        val cookie = CookieManager.getInstance().getCookie("https://pan.quark.cn").orEmpty()
        if (cookie.contains("__puus")) onLogged(cookie)
    }

    private fun onLogged(cookie: String) {
        if (logged) return
        logged = true
        handler.removeCallbacksAndMessages(null)
        cookieManagerFlush()
        prefs.quarkCookie = cookie
        if (prefs.quarkName.isBlank()) prefs.quarkName = "夸克账号"
        toast("夸克网盘已登录：" + prefs.quarkName)
        setResult(RESULT_OK)
        finish()
    }

    private fun cookieManagerFlush() {
        try {
            CookieManager.getInstance().flush()
        } catch (e: Exception) {
            // 老系统偶发，忽略
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (binding.webView.canGoBack()) {
                binding.webView.goBack()
            } else {
                finish()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        binding.webView.destroy()
        super.onDestroy()
    }
}