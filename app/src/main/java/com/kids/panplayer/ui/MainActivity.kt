package com.kids.panplayer.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.kids.panplayer.R
import com.kids.panplayer.data.LocalFiles
import com.kids.panplayer.data.PanFile
import com.kids.panplayer.data.PlaylistHolder
import com.kids.panplayer.data.Prefs
import com.kids.panplayer.data.Quark
import com.kids.panplayer.data.SourceManager
import com.kids.panplayer.data.WatchLog
import com.kids.panplayer.data.isPoster
import com.kids.panplayer.data.isVideo
import com.kids.panplayer.data.naturalCompare
import com.kids.panplayer.data.toEpisode
import com.kids.panplayer.databinding.ActivityMainBinding
import com.kids.panplayer.util.KidTalk
import com.kids.panplayer.util.Thumb
import com.kids.panplayer.util.ThemeKit
import com.kids.panplayer.util.focusFirst
import com.kids.panplayer.util.focusAllClickable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.formatClock
import com.kids.panplayer.util.toast
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: Prefs
    private var boundLayout = Prefs.LAYOUT_CINEMA

    /** 首页时钟：每秒核对一次，只有时分变了才重设文本，避免无谓重绘 */
    private val clockHandler = Handler(Looper.getMainLooper())
    private var clockLastText = ""
    private val clockTick = object : Runnable {
        override fun run() {
            updateClock()
            clockHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super 之前定主题，晚一步界面就按旧配色建好了
        ThemeKit.apply(this)
        super.onCreate(savedInstanceState)
        prefs = Prefs.get(this)
        // 三套首页布局：影院（大封面）/ 磁贴（宫格）/ 清单（列表）。
        // 三份 XML 的控件 id 完全一致，所以 bind 之后业务代码不用改一行。
        val layoutRes = when (prefs.homeLayout) {
            Prefs.LAYOUT_GRID -> R.layout.activity_main_grid
            Prefs.LAYOUT_LIST -> R.layout.activity_main_list
            else -> R.layout.activity_main
        }
        // 兜底：万一某套布局和绑定对不上（缺 id / 控件类型不一致），
        // 直接退回影院版，绝不让首页崩掉。
        binding = try {
            ActivityMainBinding.bind(layoutInflater.inflate(layoutRes, null))
        } catch (e: Throwable) {
            prefs.homeLayout = Prefs.LAYOUT_CINEMA
            ActivityMainBinding.bind(layoutInflater.inflate(R.layout.activity_main, null))
        }
        setContentView(binding.root)
        // 首页标题用卡通字体（站酷快乐体 ZCOOL KuaiLe，SIL OFL 免费商用）；
        // 三套布局标题共用同一 id，用 findViewById 兜底，字体加载失败时静默回退系统字体。
        binding.root.findViewById<TextView>(R.id.tvHomeTitle)?.let { title ->
            try {
                title.typeface = Typeface.createFromAsset(assets, "fonts/zcool_kuaile.ttf")
            } catch (e: Throwable) {
                // 字体缺失/解析异常时保留默认字体，不影响首页
            }
        }
        // 遥控器：凡是能点的都要能被选中
        binding.root.focusAllClickable()
        boundLayout = prefs.homeLayout

        binding.cardContinue.focusFx()
        binding.cardBrowse.focusFx()
        binding.cardLocal.focusFx()
        binding.cardQuark.focusFx()
        binding.cardSettings.focusFx()
        binding.btnUnlock.focusFx()

        binding.cardContinue.setOnClickListener { openContinue() }
        binding.cardBrowse.setOnClickListener {
            if (requireLogin()) startActivity(Intent(this, BrowseActivity::class.java))
        }
        binding.cardLocal.setOnClickListener {
            if (!LocalFiles.hasRoot(this)) {
                toast("本地目录还没设置，请家长在「家长设置 → 目录」里选一个")
                return@setOnClickListener
            }
            openLocal()
        }
        binding.cardQuark.setOnClickListener {
            if (prefs.quarkLogged()) {
                startActivity(
                    Intent(this, BrowseActivity::class.java).putExtra("quark", true)
                )
            } else {
                // 没登录先扫码，扫码成功回到首页再看
                startActivity(Intent(this, QuarkWebLoginActivity::class.java))
            }
        }
        binding.cardSettings.setOnClickListener {
            PinDialog(this, "家长验证") {
                startActivity(
                    Intent(this, SettingsActivity::class.java).putExtra("no_pin", true)
                )
            }.show()
        }
        binding.btnUnlock.setOnClickListener {
            PinDialog(this, "家长验证") {
                WatchLog.clearLock(this)
                refresh()
            }.show()
        }
        binding.btnRefresh.focusFx()
        binding.btnRefresh.setOnClickListener { refreshPosters() }

        // 上面这些点击监听是在第一次 focusAllClickable 之后才绑上的，
        // 此时卡片才变成 clickable；再补一遍，确保它们都能被遥控器选中、拿到初始焦点
        binding.root.focusAllClickable()

        ensureReadPermission()
        startClock()
    }

    /** 启动首页时钟刷新 */
    private fun startClock() {
        updateClock()
        clockHandler.removeCallbacks(clockTick)
        clockHandler.post(clockTick)
    }

    /** 刷新顶栏时钟文本（HH:mm）；文本没变化就不碰控件 */
    private fun updateClock() {
        if (!::binding.isInitialized) return
        val text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        if (text == clockLastText) return
        clockLastText = text
        binding.tvClock.text = text
    }

    override fun onDestroy() {
        clockHandler.removeCallbacks(clockTick)
        super.onDestroy()
    }

    /**
     * 老盒子（Android 6~12）用"直接读路径"的方式打开 U 盘时，需要存储权限。
     * 新系统走系统目录选择器，不需要这个权限，所以失败了也不影响使用。
     */
    private fun ensureReadPermission() {
        val v = android.os.Build.VERSION.SDK_INT
        if (v < 23 || v > 32) return
        val ok = androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.READ_EXTERNAL_STORAGE
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (ok) return
        try {
            androidx.core.app.ActivityCompat.requestPermissions(
                this, arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), REQ_READ
            )
        } catch (e: Exception) {
            // 有些电视盒子把权限弹窗裁掉了，忽略即可
        }
    }

    /** 封面抓取策略升级过：老缓存里的失败标记会让首页一直空着，升级后清一次 */
    private fun migrateCoverCache() {
        if (prefs.coverCacheVer >= 3) return
        Thumb.clear(this)
        prefs.coverCacheVer = 3
    }

    override fun onResume() {
        super.onResume()
        com.kids.panplayer.util.Watchdog.foreground = true
        // 家长在设置里换了首页布局，回来时重建一次
        migrateCoverCache()
        if (boundLayout != prefs.homeLayout) {
            recreate()
            return
        }
        refresh()
    }

    override fun onPause() {
        com.kids.panplayer.util.Watchdog.foreground = false
        super.onPause()
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        com.kids.panplayer.util.Watchdog.noteKey(event)
        return super.dispatchKeyEvent(event)
    }

    private fun refresh() {
        val played = WatchLog.playedTodayMinutes(this)
        val daily = prefs.dailyMinutes

        // 今日额度条 + 右侧额度卡的大字
        val left = (daily - played).coerceAtLeast(0)
        if (daily > 0) {
            binding.pbDaily.visibility = View.VISIBLE
            binding.pbDaily.progress = (played * 100 / daily).coerceIn(0, 100)
            binding.tvToday.text =
                if (left <= 0) "今天看够啦" else "还能看 " + left + " 分钟"
            binding.tvTodaySub.text = "已看 " + played + " 分钟 / 每天 " + daily + " 分钟"
        } else {
            binding.pbDaily.visibility = View.GONE
            binding.tvToday.text = "今天不限时"
            binding.tvTodaySub.text = "已看 " + played + " 分钟"
        }

        binding.tvMode.text = if (prefs.mode == Prefs.MODE_SINGLE) {
            "只放一集"
        } else {
            "每次 ${prefs.limitMinutes} 分钟"
        }

        if (WatchLog.isLocked(this)) {
            val left = (WatchLog.lockUntil(this) - System.currentTimeMillis()) / 60000L + 1
            binding.lockedPanel.visibility = View.VISIBLE
            binding.tvLockSub.text = KidTalk.waitLine(left.toInt())
            binding.ivLockMascot.setImageResource(
                if (KidTalk.isNight()) R.drawable.mascot_sleep else R.drawable.mascot_play
            )
            binding.btnUnlock.requestFocus()
        } else {
            binding.lockedPanel.visibility = View.GONE
        }

        renderPins()
        refreshContinueCard()
        refreshSourceCards()
        loadHeroCover()

        // 遥控器进来就要有落点：优先「继续观看」，没片子可看就给百度入口。
        // post 到布局完成之后再请求，首次进入视图还没 attach 时 isShown 会是 false，
        // 当场 requestFocus 会被跳过，焦点反而落到顶栏刷新按钮上。
        binding.root.post {
            if (binding.lockedPanel.visibility != View.VISIBLE &&
                !binding.cardContinue.hasFocus() && !binding.cardBrowse.hasFocus()
            ) {
                focusFirst(binding.cardContinue, binding.cardBrowse, binding.cardSettings)
            }
        }
    }

    /**
     * 首页「快捷入口」：家长在浏览页长按文件夹置顶的条目。
     * 点一下直接进到那个文件夹，不用一层层翻。
     */
    private var pinsSignature = ""

    private fun renderPins() {
        val pins = prefs.pinEntries()
        val sig = pins.joinToString("|")
        binding.pinSection.visibility = if (pins.isEmpty()) View.GONE else View.VISIBLE
        if (sig == pinsSignature && binding.rvPins.adapter != null) return
        pinsSignature = sig
        if (pins.isEmpty()) {
            binding.rvPins.adapter = null
            return
        }
        binding.rvPins.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvPins.adapter = PinAdapter(
            pins,
            label = { prefs.pinLabel(it) },
            onClick = { openPin(it) },
            onLongClick = { askRemovePin(it) }
        )
    }

    private fun openPin(key: String) {
        val target = prefs.pinTarget(key)
        if (target.isBlank()) {
            toast("这个快捷入口已经失效，重新置顶一次吧")
            return
        }
        if (prefs.pinIsQuark(key)) {
            if (!prefs.quarkLogged()) {
                toast("先登录夸克网盘")
                startActivity(Intent(this, QuarkWebLoginActivity::class.java))
                return
            }
            startActivity(
                Intent(this, BrowseActivity::class.java)
                    .putExtra("quark", true)
                    .putExtra("start", target)
                    .putExtra("start_name", prefs.pinLabel(key))
            )
            return
        }
        if (!prefs.pinIsLocal(key) && !requireLogin()) return
        val intent = Intent(this, BrowseActivity::class.java)
            .putExtra("start", target)
            .putExtra("start_name", prefs.pinLabel(key))
        if (prefs.pinIsLocal(key)) intent.putExtra("local", true)
        startActivity(intent)
    }

    private fun askRemovePin(key: String) {
        AlertDialog.Builder(this)
            .setTitle("从首页移除「" + prefs.pinLabel(key) + "」？")
            .setItems(arrayOf("移除", "取消")) { _, which ->
                if (which == 0) {
                    prefs.removePin(key)
                    renderPins()
                    toast("已从快捷入口移除")
                }
            }
            .show()
    }

    /** 一键刷新：递归列绑定目录及其子目录，逐个找海报并强制刷新封面缓存 */
    private fun refreshPosters() {
        if (isFinishing || isDestroyed) return
        toast("正在刷新封面…")
        lifecycleScope.launch {
            var found = 0
            if (prefs.hasAccount() && prefs.panBound()) {
                found += runCatching { scanPan(prefs.rootDir, 0) }.getOrDefault(0)
            }
            if (prefs.quarkBound()) {
                found += runCatching { scanQuark(prefs.quarkRootFid, 0) }.getOrDefault(0)
            }
            refreshHeroQuietly()
            toast(if (found > 0) "封面已更新（$found 张）" else "绑定目录及子目录里没找到海报图")
        }
    }

    /**
     * 递归深度上限：绑定根 → 剧集季目录 → 分集目录，三层足够覆盖常见海报摆放。
     * 网盘每列一个目录都要一次网络请求，继续往下钻在电视上会明显变慢，到此为止。
     */
    private val scanMaxDepth = 2

    /** 百度网盘：递归扫描目录树，每个含海报的目录都按自身路径缓存封面 */
    private suspend fun scanPan(dir: String, depth: Int): Int {
        val files = SourceManager.get(this).list(dir)
        var found = 0
        files.firstOrNull { it.isPoster() }?.let { poster ->
            cachePanPoster(dir, poster)
            found++
        }
        if (depth < scanMaxDepth) {
            for (sub in files.filter { it.isDir }) {
                found += runCatching { scanPan(sub.path, depth + 1) }.getOrDefault(0)
            }
        }
        return found
    }

    private suspend fun cachePanPoster(dir: String, poster: PanFile) {
        val src = SourceManager.get(this).playUrl(poster.fsId, poster.path)
        val headers = LinkedHashMap<String, String>().apply {
            put("User-Agent", "pan.baidu.com")
            put("Referer", "https://pan.baidu.com/disk/home")
            if (prefs.cookieRaw.isNotBlank()) put("Cookie", prefs.cookieRaw)
        }
        val key = Thumb.dirKey(dir)
        Thumb.load(
            this, Thumb.Source.RemoteImage(src.url, headers, key),
            force = true, overrideKey = key
        ) { }
    }

    /** 夸克：递归扫描。夸克子目录标识是 fid（list 时塞进了 path 字段） */
    private suspend fun scanQuark(fid: String, depth: Int): Int {
        val files = Quark.list(prefs.quarkCookie, fid)
        var found = 0
        files.firstOrNull { it.isPoster() }?.let { poster ->
            cacheQuarkPoster(fid, poster)
            found++
        }
        if (depth < scanMaxDepth) {
            for (sub in files.filter { it.isDir }) {
                found += runCatching { scanQuark(sub.path, depth + 1) }.getOrDefault(0)
            }
        }
        return found
    }

    private suspend fun cacheQuarkPoster(fid: String, poster: PanFile) {
        val src = Quark.playUrl(prefs.quarkCookie, poster.path)
        val headers = LinkedHashMap<String, String>().apply {
            put("User-Agent", QUARK_UA)
            put("Referer", "https://pan.quark.cn/")
            if (prefs.quarkCookie.isNotBlank()) put("Cookie", prefs.quarkCookie)
        }
        val key = Thumb.dirKey(fid)
        Thumb.load(
            this, Thumb.Source.RemoteImage(src.url, headers, key),
            force = true, overrideKey = key
        ) { }
    }

    private fun refreshContinueCard() {
        when {
            !prefs.hasAccount() && !prefs.lastLocal -> {
                binding.tvContinueTitle.text = "先扫码登录百度网盘"
                binding.tvContinueSub.text = "点这里，用手机百度网盘 App 扫一下"
            }
            prefs.lastPath.isBlank() -> {
                binding.tvContinueTitle.text = "选择动画"
                binding.tvContinueSub.text = "第一次用？先挑一个放着动画的文件夹"
            }
            else -> {
                val where = when {
                    prefs.lastLocal -> "本地"
                    prefs.lastQuark -> "夸克"
                    else -> "云盘"
                }
                binding.tvContinueTitle.text = "继续看 · " + prefs.lastTitle
                val pos = WatchLog.progress(this, prefs.lastPath)
                binding.tvContinueSub.text = buildString {
                    append(where)
                    append(if (pos > 0) " · 上次停在 " + formatClock(pos) else " · 从头开始")
                }
            }
        }
    }

    /**
     * 首页大卡封面：抓上次播放视频的首帧当海报。
     * 本地直接读文件，网盘走上次存下来的直链（会过期，过期就退回落色块）。
     */
    /**
     * 刷新海报后静默更新上次观看封面：不先清空旧图（避免缩略图闪一下），
     * 新图拿到才替换；拿不到就保留现状，连视频首帧兜底也不强制重抓。
     */
    private fun refreshHeroQuietly() {
        if (prefs.lastPath.isBlank()) return
        // 已有退出截图就保留，刷新文件夹海报不要盖掉它
        Thumb.loadCached(this, Thumb.lastShotKey(prefs.lastPath)) { shot ->
            if (isFinishing || isDestroyed) return@loadCached
            if (shot != null) return@loadCached
            val folder = prefs.lastFolder
            if (folder.isBlank()) return@loadCached
            Thumb.loadCached(this, Thumb.dirKey(folder)) posterLoad@{ poster ->
                if (isFinishing || isDestroyed) return@posterLoad
                if (poster != null) showHero(poster)
            }
        }
    }

    private var triedFreshLink = false

    private fun loadHeroCover() {
        binding.ivHero.setImageDrawable(null)
        binding.ivHeroIcon.visibility = View.VISIBLE
        if (prefs.lastPath.isBlank()) return

        // 1) 退出播放器那一刻的截图，最能代表"上次看到哪"；
        // 2) 没有截图再用所在文件夹海报；
        // 3) 都没有才退回抓视频首帧。
        Thumb.loadCached(this, Thumb.lastShotKey(prefs.lastPath)) { shot ->
            if (isFinishing || isDestroyed) return@loadCached
            if (shot != null) { showHero(shot); return@loadCached }
            loadFolderPosterOrVideo()
        }
    }

    /** 目录海报 → 视频首帧兜底（退出截图缺失时的第二、第三顺位） */
    private fun loadFolderPosterOrVideo() {
        val folder = prefs.lastFolder
        if (folder.isNotBlank()) {
            Thumb.loadCached(this, Thumb.dirKey(folder)) { poster ->
                if (isFinishing || isDestroyed) return@loadCached
                if (poster != null) { showHero(poster); return@loadCached }
                loadVideoCover()
            }
            return
        }
        loadVideoCover()
    }

    /** 抓上次播放视频的首帧当海报兜底 */
    private fun loadVideoCover() {
        val src = Thumb.sourceForLast(this) ?: return
        Thumb.peek(Thumb.keyOf(src))?.let {
            showHero(it)
            return
        }
        Thumb.load(this, src) { bmp ->
            if (bmp != null) showHero(bmp) else retryWithFreshLink()
        }
    }

    /**
     * 网盘直链一般几小时就过期，首页抓不到封面最常见就是这个原因。
     * 用上次播放记下的文件 id 重新换一条直链，再抓一次。
     */
    private fun retryWithFreshLink() {
        if (triedFreshLink || prefs.lastLocal || prefs.lastQuark) return
        if (prefs.lastFsId <= 0L) return
        triedFreshLink = true
        lifecycleScope.launch {
            val fresh = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.kids.panplayer.data.SourceManager.get(this@MainActivity)
                        .playUrl(prefs.lastFsId, prefs.lastPath)
                }
            }.getOrNull() ?: return@launch
            prefs.lastDlink = fresh.url
            val src = Thumb.sourceForLast(this@MainActivity) ?: return@launch
            Thumb.load(this@MainActivity, src, force = true) { bmp ->
                if (bmp != null) showHero(bmp)
            }
        }
    }

    private fun showHero(bmp: android.graphics.Bitmap?) {
        if (isFinishing || isDestroyed) return
        if (bmp == null) {
            binding.ivHero.setImageDrawable(null)
            binding.ivHeroIcon.visibility = View.VISIBLE
            return
        }
        // 直接上图，圆角交卡片容器 outline 裁剪；不在主线程做位图圆角，
        // 避免老电视上封面回调时占用主线程导致整页不接按键。
        binding.ivHero.setImageBitmap(bmp)
        binding.ivHeroIcon.visibility = View.GONE
    }

    private fun refreshSourceCards() {
        binding.tvBrowseSub.text = when {
            !prefs.hasAccount() -> "未登录 · 点这里扫码"
            prefs.panBound() -> "动画目录：" + prefs.panRootName.ifBlank {
                prefs.rootDir.substringAfterLast('/')
            }
            else -> "还没绑定目录 · 家长可在设置里绑定"
        }
        binding.tvQuarkSub.text = when {
            !prefs.quarkLogged() -> "未登录 · 点这里扫码"
            prefs.quarkBound() -> "动画目录：" + prefs.quarkRootName.ifBlank {
                prefs.quarkRootPath.ifBlank { "已绑定目录" }
            }
            else -> "还没绑定目录 · 家长可在设置里绑定"
        }
        binding.tvLocalSub.text = if (LocalFiles.hasRoot(this)) {
            "已选：" + LocalFiles.rootName(this)
        } else {
            "还没选目录 · 家长在设置里选（U 盘也行）"
        }
        binding.tvSettingsSub.text = if (prefs.pin.isBlank() || prefs.pin == "0000") {
            "默认密码 0000"
        } else {
            "需要密码"
        }
    }

    private fun requireLogin(): Boolean {
        if (prefs.hasAccount()) return true
        toast("先扫码登录一下网盘吧")
        startActivity(Intent(this, LoginActivity::class.java))
        return false
    }

    // ---------------- 本地 / U 盘 ----------------

    private fun openLocal() {
        if (!LocalFiles.hasRoot(this)) {
            pickTree()
            return
        }
        try {
            startActivity(Intent(this, BrowseActivity::class.java).putExtra("local", true))
        } catch (e: Exception) {
            toast("打开失败：" + (e.message ?: "未知错误"))
        }
    }

    private fun pickTree() {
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
            fallbackToPath()
        } catch (e: Exception) {
            toast("这台设备没有文件选择器，无法选择目录")
        }
    }

    /**
     * 老电视盒子常常没有系统文件选择器（DocumentsUI），
     * 这时改成直接读路径：优先挑一个 U 盘挂载点，没有就用内置存储。
     */
    private fun fallbackToPath() {
        val usb = LocalFiles.usbVolumes()
        val target = usb.firstOrNull() ?: "/storage/emulated/0"
        LocalFiles.savePathRoot(this, target)
        toast("没有系统目录选择器，改用路径：" + target)
        refresh()
        startActivity(Intent(this, BrowseActivity::class.java).putExtra("local", true))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_TREE || resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        if (!LocalFiles.saveRoot(this, uri)) {
            toast("没拿到这个目录的读取权限")
            return
        }
        if (LocalFiles.rootDocId(this).isNullOrBlank()) {
            toast("这个目录的地址解析不出来：" + LocalFiles.rawUri(this))
            return
        }
        toast("已选中：" + LocalFiles.rootName(this))
        refresh()
        startActivity(Intent(this, BrowseActivity::class.java).putExtra("local", true))
    }

    // ---------------- 继续观看 ----------------

    private fun openContinue() {
        if (WatchLog.isLocked(this)) {
            toast("现在还在休息时间")
            return
        }

        val folder = prefs.lastFolder
        val path = prefs.lastPath
        if (folder.isBlank() || path.isBlank()) {
            if (prefs.hasAccount()) {
                startActivity(Intent(this, BrowseActivity::class.java))
            } else {
                requireLogin()
            }
            return
        }

        if (prefs.lastLocal) {
            openContinueLocal(folder, path)
            return
        }

        if (prefs.lastQuark) {
            openContinueQuark(folder, path)
            return
        }

        if (!requireLogin()) return

        lifecycleScope.launch {
            try {
                val all = SourceManager.get(this@MainActivity).list(folder)
                val episodes = all.filter { it.isVideo() }
                    .sortedWith(Comparator { a, b -> naturalCompare(a.name, b.name) })
                    .map { it.toEpisode() }
                if (episodes.isEmpty()) {
                    toast("这个文件夹里已经没有视频了")
                    startActivity(Intent(this@MainActivity, BrowseActivity::class.java))
                    return@launch
                }
                val index = episodes.indexOfFirst { it.path == path }.coerceAtLeast(0)
                PlaylistHolder.set(folder, episodes, index, false)
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java))
            } catch (e: Exception) {
                toast("打开失败：" + (e.message ?: "未知错误"))
            }
        }
    }

    private fun openContinueQuark(folder: String, path: String) {
        if (!prefs.quarkLogged()) {
            toast("夸克网盘登录失效了，回首页重新扫码")
            return
        }
        lifecycleScope.launch {
            try {
                val all = com.kids.panplayer.data.Quark.list(prefs.quarkCookie, folder)
                val episodes = all.filter { it.isVideo() }
                    .sortedWith(Comparator { a, b -> naturalCompare(a.name, b.name) })
                    .map { it.toEpisode() }
                if (episodes.isEmpty()) {
                    toast("这个文件夹里已经没有视频了")
                    return@launch
                }
                val index = episodes.indexOfFirst { it.path == path }.coerceAtLeast(0)
                PlaylistHolder.set(folder, episodes, index, local = false, quark = true)
                startActivity(Intent(this@MainActivity, PlayerActivity::class.java))
            } catch (e: Exception) {
                toast("打开失败：" + (e.message ?: "未知错误"))
            }
        }
    }

    private fun openContinueLocal(folder: String, path: String) {
        if (!LocalFiles.hasRoot(this)) {
            toast("本地目录授权没了，重新选一次吧")
            pickTree()
            return
        }
        // 读 U 盘可能有点慢，放后台线程
        Thread {
            val all = LocalFiles.list(this, folder)
            val episodes = all.filter { it.isVideo() }
                .sortedWith(Comparator { a, b -> naturalCompare(a.name, b.name) })
                .map { it.toEpisode() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (episodes.isEmpty()) {
                    toast("这个文件夹里已经没有视频了")
                    return@runOnUiThread
                }
                val index = episodes.indexOfFirst { it.path == path }.coerceAtLeast(0)
                PlaylistHolder.set(folder, episodes, index, true)
                startActivity(Intent(this, PlayerActivity::class.java))
            }
        }.start()
    }

    companion object {
        private const val REQ_TREE = 1001
        private const val REQ_READ = 1002
        private const val QUARK_UA =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}