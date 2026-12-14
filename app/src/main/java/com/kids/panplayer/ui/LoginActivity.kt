package com.kids.panplayer.ui

import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.kids.panplayer.data.Prefs
import com.kids.panplayer.data.QrLogin
import com.kids.panplayer.databinding.ActivityLoginBinding
import com.kids.panplayer.util.ThemeKit
import com.kids.panplayer.util.focusAllClickable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var prefs: Prefs
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super 之前定主题，晚一步界面就按旧配色建好了
        ThemeKit.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 遥控器：凡是能点的都要能被选中
        binding.root.focusAllClickable()
        prefs = Prefs.get(this)

        binding.btnRefresh.focusFx()
        binding.btnBack.focusFx()
        binding.btnManual.focusFx()
        binding.btnSaveManual.focusFx()

        binding.btnRefresh.setOnClickListener { startScan() }
        binding.btnBack.setOnClickListener { finish() }
        binding.btnManual.setOnClickListener { toggleManual() }
        binding.btnSaveManual.setOnClickListener { saveManual() }

        startScan()
        binding.btnRefresh.requestFocus()
    }

    private fun toggleManual() {
        val show = binding.manualPanel.visibility != View.VISIBLE
        binding.manualPanel.visibility = if (show) View.VISIBLE else View.GONE
        if (show) binding.edtBduss.requestFocus()
    }

    private fun startScan() {
        job?.cancel()
        binding.imgQr.setImageDrawable(null)
        binding.tvQrTip.text = "正在获取二维码…"
        binding.tvState.text = ""

        job = lifecycleScope.launch {
            try {
                val session = QrLogin.createSession()
                binding.imgQr.setImageBitmap(session.qr)
                binding.tvQrTip.text = "用手机百度网盘 App 扫这个码"
                binding.tvState.text = "等待扫码…"

                val result = QrLogin.awaitLogin(session) { state ->
                    runOnUiThread { renderState(state) }
                }
                onLoginResult(result)
            } catch (e: Exception) {
                binding.tvQrTip.text = "二维码获取失败"
                binding.tvState.text = e.message ?: "请检查电视网络后点「刷新二维码」"
            }
        }
    }

    private fun renderState(state: QrLogin.Result) {
        when (state) {
            QrLogin.Result.Waiting -> binding.tvState.text = "等待扫码…"
            QrLogin.Result.Scanned ->
                binding.tvState.text = "已扫码，请在手机上点「确认登录」"
            is QrLogin.Result.Success -> binding.tvState.text = "登录成功，正在保存…"
            is QrLogin.Result.Failure -> binding.tvState.text = state.message
        }
    }

    private fun onLoginResult(result: QrLogin.Result) {
        if (result !is QrLogin.Result.Success) return
        lifecycleScope.launch {
            try {
                QrLogin.saveAccount(
                    this@LoginActivity,
                    result.bduss,
                    result.stoken,
                    result.cookies
                )
                toast("登录成功")
                finish()
            } catch (e: Exception) {
                binding.tvState.text = "保存失败：" + (e.message ?: "")
            }
        }
    }

    private fun saveManual() {
        val bduss = binding.edtBduss.text.toString().trim()
        val stoken = binding.edtStoken.text.toString().trim()
        if (bduss.isBlank()) {
            toast("BDUSS 不能为空")
            return
        }
        lifecycleScope.launch {
            try {
                QrLogin.saveAccount(this@LoginActivity, bduss, stoken)
                toast("已保存")
                finish()
            } catch (e: Exception) {
                binding.tvState.text = "保存失败：" + (e.message ?: "")
            }
        }
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }
}