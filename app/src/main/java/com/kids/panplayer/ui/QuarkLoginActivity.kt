package com.kids.panplayer.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.kids.panplayer.data.Prefs
import com.kids.panplayer.data.Quark
import com.kids.panplayer.databinding.ActivityQuarkLoginBinding
import com.kids.panplayer.util.ThemeKit
import com.kids.panplayer.util.focusAllClickable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 夸克网盘扫码登录。
 *
 * 和百度那页的差别：百度是服务端直接把二维码图片发过来，
 * 夸克只给一个 token，二维码得自己画（内容指向 su.quark.cn 的确认页）。
 */
class QuarkLoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQuarkLoginBinding
    private lateinit var prefs: Prefs
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super 之前定主题，晚一步界面就按旧配色建好了
        ThemeKit.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityQuarkLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 遥控器：凡是能点的都要能被选中
        binding.root.focusAllClickable()
        prefs = Prefs.get(this)

        binding.btnRefresh.focusFx()
        binding.btnBack.focusFx()
        binding.btnRefresh.setOnClickListener { startScan() }
        binding.btnBack.setOnClickListener { finish() }
        binding.btnWebFallback.setOnClickListener {
            startActivity(Intent(this, QuarkWebLoginActivity::class.java))
            finish()
        }

        startScan()
        binding.btnRefresh.requestFocus()
    }

    private fun startScan() {
        job?.cancel()
        binding.imgQr.setImageDrawable(null)
        binding.tvQrTip.text = "正在生成二维码…"
        binding.tvState.text = ""

        job = lifecycleScope.launch {
            // 夸克的码活不久，过期就自动换一张，最多换三次
            var round = 0
            while (round < 3) {
                round++
                try {
                    val token = Quark.createToken()
                    binding.imgQr.setImageBitmap(Quark.qrBitmap(Quark.qrContent(token)))
                    binding.tvQrTip.text = "用手机「夸克」App 扫这个码"
                    binding.tvState.text = "等待扫码…（过期会自动换新码）"

                    val ticket = Quark.awaitTicket(token, onState = { state ->
                        runOnUiThread {
                            binding.tvState.text = when (state) {
                                Quark.QrState.Waiting -> "等待扫码…"
                                Quark.QrState.Scanned -> "已扫码，请在手机上点确认"
                                Quark.QrState.Expired -> "二维码过期，正在换新码…"
                                is Quark.QrState.Ticket -> "登录中…"
                            }
                        }
                    })

                    binding.tvState.text = "登录成功，正在保存…"
                    val account = Quark.exchange(ticket)
                    prefs.quarkCookie = account.cookie
                    prefs.quarkName = account.name.ifBlank { "夸克账号" }
                    toast("夸克网盘已登录：" + prefs.quarkName)
                    finish()
                    return@launch
                } catch (e: Exception) {
                    val expired = (e.message ?: "").contains("过期")
                    if (expired && round < 3) {
                        binding.tvState.text = "二维码过期，正在换新码…"
                        binding.tvQrTip.text = "正在重新生成二维码…"
                        continue
                    }
                    binding.tvQrTip.text = "登录没有成功"
                    binding.tvState.text = e.message
                        ?: "检查一下电视网络，再点「换一张二维码」"
                    // 扫码一直不通时，给家长留一个官方网页登录的入口
                    binding.btnWebFallback.visibility = android.view.View.VISIBLE
                    return@launch
                }
            }
        }
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }
}