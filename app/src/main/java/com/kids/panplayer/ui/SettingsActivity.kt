package com.kids.panplayer.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.kids.panplayer.R
import android.app.Activity
import android.net.Uri
import com.kids.panplayer.data.LocalFiles
import com.kids.panplayer.data.Prefs
import com.kids.panplayer.data.Quark
import com.kids.panplayer.data.WatchLog
import com.kids.panplayer.databinding.ActivitySettingsBinding
import com.kids.panplayer.util.AppInstaller
import com.kids.panplayer.util.ThemeKit
import com.kids.panplayer.util.Thumb
import com.kids.panplayer.util.UpdateChecker
import com.kids.panplayer.util.focusAllClickable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: Prefs
    private val renderBtns by lazy {
        arrayOf(binding.btnRender0, binding.btnRender1)
    }
    private val layoutBtns by lazy {
        arrayOf(binding.btnLayout0, binding.btnLayout1, binding.btnLayout2)
    }
    private val themeBtns by lazy {
        arrayOf(binding.btnTheme0, binding.btnTheme1, binding.btnTheme2, binding.btnTheme3)
    }
    private var ready = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super 之前定主题，晚一步界面就按旧配色建好了
        ThemeKit.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 遥控器：凡是能点的都要能被选中
        binding.root.focusAllClickable()
        prefs = Prefs.get(this)

        if (intent.getBooleanExtra("no_pin", false)) {
            init()
        } else {
            PinDialog(this, "家长验证", onCancel = { finish() }) { init() }.show()
        }
    }

    override fun onResume() {
        super.onResume()
        if (ready) render()
    }

    private fun init() {
        ready = true

        binding.btnModeSingle.focusFx()
        binding.btnModeTime.focusFx()
        binding.btnModeSingle.setOnClickListener {
            prefs.mode = Prefs.MODE_SINGLE
            render()
        }
        binding.btnModeTime.setOnClickListener {
            prefs.mode = Prefs.MODE_TIME
            render()
        }

        binding.btnLimitMinus.setOnClickListener {
            prefs.limitMinutes = (prefs.limitMinutes - 5).coerceAtLeast(5)
            render()
        }
        binding.btnLimitPlus.setOnClickListener {
            prefs.limitMinutes = (prefs.limitMinutes + 5).coerceAtMost(180)
            render()
        }

        binding.btnDailyMinus.setOnClickListener {
            prefs.dailyMinutes = (prefs.dailyMinutes - 15).coerceAtLeast(0)
            render()
        }
        binding.btnDailyPlus.setOnClickListener {
            prefs.dailyMinutes = (prefs.dailyMinutes + 15).coerceAtMost(600)
            render()
        }

        binding.btnCoolMinus.setOnClickListener {
            prefs.cooldownMinutes = (prefs.cooldownMinutes - 5).coerceAtLeast(0)
            render()
        }
        binding.btnCoolPlus.setOnClickListener {
            prefs.cooldownMinutes = (prefs.cooldownMinutes + 5).coerceAtMost(120)
            render()
        }

        binding.btnChangePin.setOnClickListener { changePin() }
        binding.btnClearData.setOnClickListener { clearData() }
        binding.btnFactoryReset.setOnClickListener { askFactoryReset() }
        binding.btnBack.setOnClickListener { finish() }

        // 在线更新：检查 GitHub Release → 下载 → 调起安装器
        binding.tvVersion.text = "当前版本 ${versionName()} (${versionCode()})"
        binding.btnCheckUpdate.focusFx()
        binding.btnCheckUpdate.setOnClickListener { checkUpdate() }
        binding.btnLogin.setOnClickListener {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        // 云盘动画目录：进入网盘挑一个文件夹，走"选这个目录"流程
        binding.btnPickRoot.setOnClickListener {
            if (!prefs.hasAccount()) {
                toast("先扫码登录百度网盘")
                startActivity(Intent(this, LoginActivity::class.java))
                return@setOnClickListener
            }
            startActivity(Intent(this, BrowseActivity::class.java).putExtra("pick", true))
        }
        // 本地 / U 盘目录：走系统目录选择器（U 盘会单独出现在里面）
        binding.btnPickLocal.setOnClickListener { pickLocalTree() }
        binding.btnClearRoot.setOnClickListener {
            prefs.rootDir = "/"
            prefs.panRootName = ""
            toast("已清除百度网盘目录")
            render()
        }
        binding.btnClearLocal.setOnClickListener {
            LocalFiles.clearRoot(this)
            toast("已清除本地目录")
            render()
        }
        // 夸克网盘目录：同样进浏览页挑一个文件夹
        binding.btnPickQuark.setOnClickListener {
            if (!prefs.quarkLogged()) {
                toast("先扫码登录夸克网盘")
                // 进登录页前先清掉网页里残留的旧登录态，不然会被自动登录回去
                Quark.clearWebCookies()
                startActivity(
                    Intent(this, QuarkWebLoginActivity::class.java).putExtra("switch", true)
                )
                return@setOnClickListener
            }
            startActivity(
                Intent(this, BrowseActivity::class.java)
                    .putExtra("quark", true)
                    .putExtra("pick", true)
            )
        }
        binding.btnLoginQuark.setOnClickListener {
            // 不管是首次登录还是换账号，进页面前都先把网页登录态清干净：
            // 只清 App 里的账号是不够的，WebView 里还留着上一个账号的 Cookie，
            // 页面一打开就自动登录回去，看起来就是"点了换账号没反应"
            Quark.clearWebCookies()
            startActivity(
                Intent(this, QuarkWebLoginActivity::class.java)
                    .putExtra("switch", prefs.quarkLogged())
            )
        }
        binding.btnLogoutQuark.setOnClickListener {
            prefs.quarkLogout()
            Quark.clearWebCookies()
            toast("已退出夸克账号")
            render()
        }
        binding.btnLogoutPan.setOnClickListener {
            prefs.logout()
            toast("已退出百度网盘账号")
            render()
        }
        binding.btnClearQuark.setOnClickListener {
            prefs.quarkRootFid = "0"
            prefs.quarkRootName = ""
            prefs.quarkRootPath = ""
            toast("已清除夸克目录")
            render()
        }
        // 存储权限：电视上默认不给，首页封面抽帧、扫本机视频都靠它
        binding.btnPerm.focusFx()
        binding.btnPerm.setOnClickListener { askStorage() }

        // 画面模式：默认（SurfaceView）/ 兼容（TextureView），对所有视频生效
        renderBtns.forEachIndexed { i, b ->
            b.focusFx()
            b.setOnClickListener {
                prefs.playerTexture = (i == 1)
                toast(if (i == 1) "已切到兼容模式" else "已切回默认模式")
                render()
            }
        }

        // 首页布局：三套结构，回首页时生效
        layoutBtns.forEachIndexed { i, b ->
            b.focusFx()
            b.setOnClickListener {
                prefs.homeLayout = i
                render()
            }
        }

        // 主题：四套配色，点了立刻重建界面
        themeBtns.forEachIndexed { i, b ->
            b.focusFx()
            b.setOnClickListener {
                if (prefs.theme != i) {
                    prefs.theme = i
                    intent.putExtra("no_pin", true)  // 重建时别再弹一次家长验证
                    recreate()
                }
            }
        }

        binding.btnScanVideos.setOnClickListener {
            startActivity(Intent(this, BrowseActivity::class.java).putExtra("scan", true))
        }

        render()
        binding.btnModeSingle.requestFocus()
        // 遥控器：进页面直接把焦点放到第一个能按的按钮上
        binding.btnModeSingle.post { binding.btnModeSingle.requestFocus() }
    }

    private fun render() {
        val denied = storageDenied()
        binding.tvPermState.text = if (denied) {
            "未授权 · 首页封面和本机视频扫描都会拿不到"
        } else {
            "已授权"
        }
        binding.btnPerm.visibility = if (denied) View.VISIBLE else View.GONE

        renderBtns.forEachIndexed { i, b ->
            styleSelected(b, prefs.playerTexture == (i == 1))
        }
        layoutBtns.forEachIndexed { i, b -> styleSelected(b, prefs.homeLayout == i) }
        themeBtns.forEachIndexed { i, b -> styleSelected(b, prefs.theme == i) }

        val single = prefs.mode == Prefs.MODE_SINGLE
        styleSelected(binding.btnModeSingle, single)
        styleSelected(binding.btnModeTime, !single)

        binding.tvModeDesc.text =
            if (single) "只看一集，播完就结束" else "每次固定时长，时间到自动停"
        binding.tvLimitMin.text = prefs.limitMinutes.toString() + " 分钟"
        binding.tvDailyMin.text =
            if (prefs.dailyMinutes == 0) "不限" else prefs.dailyMinutes.toString() + " 分钟"
        binding.tvCoolMin.text =
            if (prefs.cooldownMinutes == 0) "不锁" else prefs.cooldownMinutes.toString() + " 分钟"
        binding.tvRootDir.text = if (prefs.panBound()) {
            "当前：" + prefs.panRootName.ifBlank { prefs.rootDir } + "（" + prefs.rootDir + "）"
        } else {
            "当前：未绑定 · 孩子点「百度网盘」会从网盘根目录开始"
        }
        binding.tvLocalDir.text = if (LocalFiles.hasRoot(this)) {
            "当前：" + LocalFiles.rootName(this)
        } else {
            "当前：未选择 · 插上 U 盘后点「选择」选那个盘"
        }
        binding.btnClearLocal.visibility =
            if (LocalFiles.hasRoot(this)) View.VISIBLE else View.GONE
        binding.tvQuarkDir.text = if (prefs.quarkBound()) {
            val nm = prefs.quarkRootName.ifBlank { "已绑定目录" }
            val pth = prefs.quarkRootPath
            if (pth.isNotBlank() && pth != nm) "当前：" + nm + "（" + pth + "）"
            else "当前：" + nm
        } else {
            if (prefs.quarkLogged()) "当前：未绑定 · 孩子点「夸克网盘」会从根目录开始"
            else "当前：未登录夸克网盘"
        }
        // 没绑目录就不显示「清除」，没登录就不显示「退出」，别留一堆点不动的按钮
        binding.btnClearRoot.visibility = if (prefs.panBound()) View.VISIBLE else View.GONE
        binding.btnClearQuark.visibility = if (prefs.quarkBound()) View.VISIBLE else View.GONE
        binding.btnLogoutQuark.visibility = if (prefs.quarkLogged()) View.VISIBLE else View.GONE
        binding.btnLogoutPan.visibility = if (prefs.hasAccount()) View.VISIBLE else View.GONE
        binding.btnLoginQuark.text = if (prefs.quarkLogged()) "换账号" else "扫码登录"
        binding.tvQuarkState.text = if (prefs.quarkLogged()) {
            "已登录：" + prefs.quarkName.ifBlank { "夸克账号" }
        } else {
            "未登录 · 点右边用手机夸克 App 扫码"
        }
        binding.btnLogoutPan.isEnabled = prefs.hasAccount()

        binding.btnLogin.text = if (prefs.hasAccount()) "已登录" else "扫码登录"
        binding.tvAccount.text = if (prefs.hasAccount()) "账号状态：已登录" else "账号状态：未登录"
        binding.tvLoginState.text =
            if (prefs.hasAccount()) "已登录，点右边可以换账号" else "用手机百度网盘 App 扫码登录"
        binding.btnLogin.text = if (prefs.hasAccount()) "换账号" else "扫码登录"
    }

    private fun pickLocalTree() {
        AlertDialog.Builder(this)
            .setTitle("怎么选本地目录")
            .setItems(
                arrayOf("直接浏览本机 / U 盘（电视推荐）", "用系统的文件选择器")
            ) { _, which ->
                if (which == 0) {
                    startActivityForResult(
                        Intent(this, LocalPickActivity::class.java), REQ_PICK_PATH
                    )
                } else {
                    openSystemTree()
                }
            }
            .show()
    }

    private fun openSystemTree() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        try {
            startActivityForResult(intent, REQ_TREE)
        } catch (e: android.content.ActivityNotFoundException) {
            // 没有系统选择器的盒子：退回直接读路径
            val target = LocalFiles.usbVolumes().firstOrNull() ?: "/storage/emulated/0"
            LocalFiles.savePathRoot(this, target)
            toast("没有系统目录选择器，改用路径：" + target)
            render()
        } catch (e: Exception) {
            toast("这台设备没有文件选择器，无法选择目录")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_PATH) {
            if (resultCode == Activity.RESULT_OK) render()
            return
        }
        if (requestCode != REQ_TREE || resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        if (!LocalFiles.saveRoot(this, uri)) {
            toast("没拿到这个目录的读取权限")
            return
        }
        toast("已选中：" + LocalFiles.rootName(this))
        render()
    }

    /** 该不该向系统要存储权限 */
    private fun storageDenied(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= 33) {
            "android.permission.READ_MEDIA_VIDEO"
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(this, perm) != PackageManager.PERMISSION_GRANTED
    }

    private fun askStorage() {
        val perms = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf("android.permission.READ_MEDIA_VIDEO")
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        ActivityCompat.requestPermissions(this, perms, 9001)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 9001) return
        val ok = grantResults.isNotEmpty() &&
                grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        if (ok) {
            // 之前失败的封面缓存都是没权限造成的，清掉让首页重新抓
            Thumb.clear(this)
            toast("已授权，回首页会自动补上封面")
        } else {
            toast("没有授权，封面还是拿不到")
        }
        render()
    }

    private fun styleSelected(button: Button, selected: Boolean) {
        button.setBackgroundResource(
            if (selected) R.drawable.bg_button_accent else R.drawable.bg_button
        )
        button.setTextColor(
            ContextCompat.getColor(this, if (selected) R.color.bg else R.color.text_primary)
        )
    }

    private fun changePin() {
        PinDialog(this, "设置新密码", checkPin = false) { first ->
            PinDialog(this, "再输一次确认", checkPin = false) { second ->
                if (first == second) {
                    prefs.pin = first
                    toast("密码已更新")
                } else {
                    toast("两次输入不一致，请重新设置")
                }
            }.show()
        }.show()
    }

    /** 恢复初始状态 = 等同卸载重装，确认一次再执行 */
    private fun askFactoryReset() {
        AlertDialog.Builder(this)
            .setTitle("恢复到初始状态？")
            .setItems(arrayOf("确认恢复（全清）", "取消")) { _, which ->
                if (which == 0) factoryReset()
            }
            .show()
    }

    private fun factoryReset() {
        // 1. 先还掉系统给过的目录授权，不然重装后系统里还留着记录
        val uri = LocalFiles.rootUri(this)
        if (uri != null) {
            try {
                contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (e: Exception) {
                // 没授权过就算了
            }
        }
        // 2. 所有设置、账号、目录、置顶、观看记录
        prefs.resetAll()
        // 3. 首帧封面缓存
        try {
            java.io.File(cacheDir, "thumbs").deleteRecursively()
        } catch (e: Exception) {
        }
        // 4. 扫码登录留下的网页 Cookie
        try {
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.CookieManager.getInstance().flush()
        } catch (e: Exception) {
        }

        toast("已恢复到初始状态")
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    private fun clearData() {
        WatchLog.clearAll(this)
        prefs.lastPath = ""
        prefs.lastFolder = ""
        prefs.lastTitle = ""
        toast("观看记录已清空")
        render()
    }

    // ---------------- 在线更新 ----------------

    private fun versionCode(): Int = try {
        packageManager.getPackageInfo(packageName, 0).versionCode
    } catch (e: Exception) { 0 }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "未知"
    } catch (e: Exception) { "未知" }

    private fun checkUpdate() {
        if (!UpdateChecker.configured) {
            toast("更新源还没配置")
            return
        }
        toast("正在检查更新…")
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) { UpdateChecker.check() }
            when {
                info == null -> toast("暂时检查不到新版本")
                info.versionCode <= versionCode() -> toast("已是最新版本")
                else -> showUpdateDialog(info)
            }
        }
    }

    private fun showUpdateDialog(info: UpdateChecker.UpdateInfo) {
        val size = if (info.size > 0)
            " · ${String.format("%.1f", info.size / 1048576.0)} MB" else ""
        val msg = buildString {
            append("新版本 ${info.versionName}$size")
            if (info.notes.isNotBlank()) append("\n\n").append(info.notes)
        }
        AlertDialog.Builder(this)
            .setTitle("发现新版本")
            .setMessage(msg)
            .setPositiveButton("下载安装") { _, _ -> startDownload(info) }
            .setNegativeButton("稍后", null)
            .show()
    }

    private var progressDialog: AlertDialog? = null

    private fun startDownload(info: UpdateChecker.UpdateInfo) {
        val bar = ProgressBar(this)
        val tip = TextView(this).apply { text = "下载中 0%" }
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(bar)
            addView(tip)
        }
        progressDialog = AlertDialog.Builder(this)
            .setTitle("正在下载")
            .setView(box)
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                UpdateChecker.download(this@SettingsActivity, info.apkUrl) { pct ->
                    runOnUiThread { tip.text = "下载中 $pct%" }
                }
            }
            progressDialog?.dismiss()
            progressDialog = null
            if (file != null) {
                AppInstaller.install(this@SettingsActivity, file)
            } else {
                toast("下载失败，请稍后再试")
            }
        }
    }

    companion object {
        private const val REQ_TREE = 2001
        private const val REQ_PICK_PATH = 2002
    }
}
