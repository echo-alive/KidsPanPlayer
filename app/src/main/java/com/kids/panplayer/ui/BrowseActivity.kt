package com.kids.panplayer.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.kids.panplayer.data.LocalFiles
import com.kids.panplayer.data.PanFile
import com.kids.panplayer.data.PlaylistHolder
import com.kids.panplayer.data.Prefs
import com.kids.panplayer.data.SourceManager
import com.kids.panplayer.data.WatchLog
import com.kids.panplayer.data.isPoster
import com.kids.panplayer.data.isSubtitle
import com.kids.panplayer.data.isVideo
import com.kids.panplayer.data.naturalCompare
import com.kids.panplayer.data.toEpisode
import com.kids.panplayer.databinding.ActivityBrowseBinding
import com.kids.panplayer.util.ThemeKit
import com.kids.panplayer.util.Thumb
import com.kids.panplayer.util.focusAllClickable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.toast
import kotlinx.coroutines.launch

/**
 * 文件浏览。两套数据源共用同一个界面：
 *  - 网盘：按路径字符串逐级列目录
 *  - 本地/U 盘：按 SAF 的 documentId 逐级列目录
 */
class BrowseActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBrowseBinding
    private lateinit var prefs: Prefs

    private var currentDir: String = "/"
    private var pickMode = false
    private var files: List<PanFile> = emptyList()

    /** 是不是在看本地/U 盘 */
    private var localMode = false

    /** 是不是在看夸克网盘 */
    private var quarkMode = false

    /** 夸克的层级栈：fid + 显示名（夸克用 fid 指目录，不是路径） */
    private val qStack = ArrayList<Pair<String, String>>()

    /** 本地浏览的层级栈：docId + 显示名，用于面包屑和返回上级 */
    private val stack = ArrayList<Pair<String, String>>()

    /**
     * 这一趟浏览的"天花板"。
     * 从首页置顶入口进来时就是那个文件夹本身：按返回只在这一层以内走，
     * 到它就回首页，不会再往上翻到它的父目录。
     */
    private var entryRoot: String = "/"

    override fun onCreate(savedInstanceState: Bundle?) {
        // 必须在 super 之前定主题，晚一步界面就按旧配色建好了
        ThemeKit.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityBrowseBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 遥控器：凡是能点的都要能被选中
        binding.root.focusAllClickable()
        prefs = Prefs.get(this)
        pickMode = intent.getBooleanExtra("pick", false)
        localMode = intent.getBooleanExtra("local", false)
        // 首页快捷入口进来时直接落到指定文件夹
        quarkMode = intent.getBooleanExtra("quark", false)
        val startDir = intent.getStringExtra("start")
        val startName = intent.getStringExtra("start_name") ?: ""
        // 置顶入口进来的那一层就是终点；普通入口仍以绑定目录为终点
        entryRoot = if (!startDir.isNullOrBlank() && !quarkMode && !localMode) startDir
        else prefs.rootDir.ifBlank { "/" }

        val span = if (resources.configuration.screenWidthDp >= 540) 3 else 2
        binding.rvList.layoutManager = androidx.recyclerview.widget.GridLayoutManager(this, span)
        binding.btnSetRoot.focusFx()

        // 浏览页只负责"看"：选择目录统一放在家长设置里，这里不放任何设置类按钮
        binding.btnScan.visibility = View.GONE
        binding.btnPathMode.visibility = View.GONE
        binding.btnSetRoot.visibility = View.GONE

        if (quarkMode) {
            if (!prefs.quarkLogged()) {
                toast("夸克网盘还没登录，回首页点「夸克网盘」扫码")
                finish()
                return
            }
            // 从首页快捷入口进来时，直接落到那个 fid
            val fromPin = !startDir.isNullOrBlank()
            val startFid = when {
                pickMode -> "0"
                fromPin -> startDir!!
                else -> prefs.quarkRootFid.ifBlank { "0" }
            }
            val startLabel = when {
                pickMode -> "夸克网盘"
                fromPin -> startName.ifBlank { "夸克网盘" }
                prefs.quarkBound() -> prefs.quarkRootName.ifBlank { "夸克网盘" }
                else -> "夸克网盘"
            }
            if (pickMode) {
                binding.btnSetRoot.visibility = View.VISIBLE
                binding.btnSetRoot.text = "选这个目录"
                binding.btnSetRoot.setOnClickListener { useQuarkCurrentAsRoot() }
            } else {
                binding.btnSetRoot.visibility = View.GONE
            }
            binding.tvHint.text = if (pickMode) {
                "进到放着动画的文件夹，再按右上「选这个目录」"
            } else {
                "选一个视频按「确认」开始播放"
            }
            qStack.clear()
            qStack.add(startFid to startLabel)
            loadQuark(startFid)
            return
        }

        if (localMode) {
            ensureReadPermission()
            binding.tvHint.text = "只能在这个目录里看"
            val rootId = LocalFiles.rootDocId(this)
            if (rootId == null) {
                // 目录存下来了但解析不出入口：把真实地址显示出来，方便判断是哪家的选择器
                setPath("本地目录")
                binding.tvHint.text = "选中的目录地址：" + LocalFiles.rawUri(this)
                binding.tvEmpty.visibility = View.VISIBLE
                binding.tvEmpty.text = "这个目录还打不开\n\n点右上「换目录」重新选一次\n（选的时候 U 盘要插着）"
                binding.btnSetRoot.requestFocus()
                return
            }
            stack.clear()
            stack.add(rootId to LocalFiles.rootName(this).ifBlank { "本地" })
            if (!startDir.isNullOrBlank() && startDir != rootId) {
                stack.add(startDir to startName.ifBlank { "快捷入口" })
                loadLocal(startDir)
            } else {
                loadLocal(rootId)
            }
        } else {
            if (pickMode) {
                // 家长在设置里"选目录"时才出现的按钮
                binding.btnSetRoot.visibility = View.VISIBLE
                binding.btnSetRoot.text = "选这个目录"
                binding.btnSetRoot.setOnClickListener { useCurrentAsRoot() }
            }
            updatePanHint()
            if (!intent.getBooleanExtra("scan", false)) {
                // 家长在设置里选目录：从网盘根开始，方便换到别的文件夹
                load(
                    when {
                        pickMode -> "/"
                        !startDir.isNullOrBlank() -> startDir
                        else -> prefs.rootDir.ifBlank { "/" }
                    }
                )
            }
        }

        if (intent.getBooleanExtra("scan", false)) startScan()
    }


    /**
     * 顶部标题：大字只放当前文件夹名，完整路径收成下面一行小灰字。
     * 一大串 "/VideoHub/儿童/萌鸡小队/…" 顶在头上太像命令行，也不好看。
     */
    private fun setPath(full: String) {
        val clean = full.trim().trimEnd('/')
        val name = clean.substringAfterLast('/').ifBlank { clean.ifBlank { "/" } }
        binding.tvPath.text = name
        val crumb = if (clean.isBlank() || clean == name) "" else clean
        binding.tvCrumb.text = crumb
        binding.tvCrumb.visibility = if (crumb.isBlank()) View.GONE else View.VISIBLE
    }

    // ---------------- 网盘 ----------------

    private fun load(dir: String) {
        binding.pbLoading.visibility = View.VISIBLE
        binding.tvEmpty.visibility = View.GONE

        lifecycleScope.launch {
            try {
                val all = SourceManager.get(this@BrowseActivity).list(dir)
                currentDir = dir
                setPath(dir)
                showList(all)
                updateBindButton()
            } catch (e: Exception) {
                files = emptyList()
                binding.rvList.adapter = null
                binding.tvEmpty.visibility = View.VISIBLE
                binding.tvEmpty.text = "读取失败：" + (e.message ?: "未知错误")
            } finally {
                binding.pbLoading.visibility = View.GONE
            }
        }
    }

    // ---------------- 本地 / U 盘 ----------------

    private fun loadLocal(docId: String) {
        binding.pbLoading.visibility = View.VISIBLE
        binding.tvEmpty.visibility = View.GONE
        setPath("/" + stack.joinToString("/") { it.second })
        // 本地模式下 currentDir 存的是当前目录的 documentId（也当作"文件夹标识"记进续播）
        currentDir = docId

        // 列目录本身很快，但放在后台线程，避免 U 盘慢的时候卡住遥控器
        Thread {
            val all = LocalFiles.list(this, docId)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.pbLoading.visibility = View.GONE
                if (all.isEmpty()) {
                    binding.tvEmpty.visibility = View.VISIBLE
                    val where = LocalFiles.whereIs(this, docId)
                    binding.tvEmpty.text = "这个文件夹里没有东西\n\n位置：" + where +
                        "\n\n如果是模拟器的共享目录，它可能根本没把文件放进来；\n家长可以在「家长设置 → 目录 → 扫描视频」查一下本机有没有视频"
                }
                showList(all)
            }
        }.start()
    }

    /** 夸克：按 fid 列目录 */
    private fun loadQuark(fid: String) {
        binding.pbLoading.visibility = View.VISIBLE
        binding.tvEmpty.visibility = View.GONE
        setPath("/" + qStack.joinToString("/") { it.second })
        currentDir = fid

        lifecycleScope.launch {
            try {
                val all = com.kids.panplayer.data.Quark.list(prefs.quarkCookie, fid)
                showList(all)
                if (all.isEmpty()) {
                    binding.tvEmpty.visibility = View.VISIBLE
                    binding.tvEmpty.text = "这个文件夹是空的"
                }
            } catch (e: Exception) {
                files = emptyList()
                binding.rvList.adapter = null
                binding.tvEmpty.visibility = View.VISIBLE
                binding.tvEmpty.text = "夸克读取失败：" + (e.message ?: "未知错误")
            } finally {
                binding.pbLoading.visibility = View.GONE
            }
        }
    }

    private fun showList(all: List<PanFile>) {
        files = all
            // 本地/U 盘：连非视频文件也列出来，免得"有几个文件但一个都放不了"被当成空目录
            .filter { localMode || !it.isSubtitle() }
            .filter { localMode || it.isDir || it.isVideo() }
            .sortedWith(Comparator { a, b ->
                if (a.isDir != b.isDir) {
                    if (a.isDir) -1 else 1
                } else {
                    naturalCompare(a.name, b.name)
                }
            })

        binding.rvList.adapter = FileGridAdapter(
            files, localMode, Thumb.dirKey(currentDir),
            onClick = { onItemClick(it) },
            onLongClick = { onItemLongClick(it) }
        )
        binding.tvEmpty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        if (files.isEmpty()) binding.tvEmpty.text = "这个文件夹是空的"
        // 海报图只拿来当目录封面，不混进动画列表
        cacheDirPoster(all)
        // 焦点直接落在第一行，遥控器一进来就能上下翻
        binding.rvList.postDelayed({
            val first = binding.rvList.getChildAt(0)
            if (first == null || !first.requestFocus()) binding.rvList.requestFocus()
        }, 120L)
    }

    /** 在目录里找约定名的海报图，下载后按目录路径缓存；返回列表时文件夹行就能显示 */
    private fun cacheDirPoster(all: List<PanFile>) {
        val poster = all.firstOrNull { it.isPoster() } ?: return
        lifecycleScope.launch {
            val src = runCatching {
                when {
                    localMode -> {
                        val readable = poster.path.startsWith("/") &&
                            runCatching { java.io.File(poster.path).canRead() }.getOrDefault(false)
                        if (readable) Thumb.Source.LocalImage(poster.path)
                        else LocalFiles.uriOf(this@BrowseActivity, poster.path)
                            ?.let { Thumb.Source.Doc(it) }
                    }
                    quarkMode -> {
                        val s = com.kids.panplayer.data.Quark.playUrl(prefs.quarkCookie, poster.path)
                        Thumb.Source.RemoteImage(s.url, quarkHeaders(), Thumb.dirKey(currentDir))
                    }
                    else -> {
                        val s = SourceManager.get(this@BrowseActivity).playUrl(poster.fsId, poster.path)
                        Thumb.Source.RemoteImage(s.url, baiduHeaders(), Thumb.dirKey(currentDir))
                    }
                }
            }.getOrNull() ?: return@launch
            val key = Thumb.dirKey(currentDir)
            Thumb.load(this@BrowseActivity, src, overrideKey = key) { bmp ->
                if (bmp != null) binding.rvList.adapter?.notifyDataSetChanged()
            }
        }
    }

    private fun baiduHeaders() = buildMap {
        put("User-Agent", "pan.baidu.com")
        put("Referer", "https://pan.baidu.com/disk/home")
        if (prefs.cookieRaw.isNotBlank()) put("Cookie", prefs.cookieRaw)
    }

    private fun quarkHeaders() = buildMap {
        put("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
        put("Referer", "https://pan.quark.cn/")
        if (prefs.quarkCookie.isNotBlank()) put("Cookie", prefs.quarkCookie)
    }

    /** 直接在本机存储里扫视频，绕开选择器给的地址 */
    private fun startScan() {
        binding.pbLoading.visibility = View.VISIBLE
        binding.tvEmpty.visibility = View.GONE
        binding.tvHint.text = "正在扫描本机存储…"
        Thread {
            val found = LocalFiles.scanVideos()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.pbLoading.visibility = View.GONE
                stack.clear()
                stack.add("/" to "本机扫描")
                binding.tvPath.text = "/本机扫描（" + found.size + " 个视频）"
                binding.tvHint.text = if (found.isEmpty()) {
                    "本机存储里没扫到视频文件，先把视频拷进模拟器/盒子再扫"
                } else {
                    "这是在整个存储卡里扫出来的视频，点一个就能播"
                }
                currentDir = ""
                showList(found)
                if (found.isEmpty()) {
                    binding.tvEmpty.visibility = View.VISIBLE
                    binding.tvEmpty.text = "本机存储里一个视频都没扫到\n\n" +
                        "模拟器不会自动共享 Mac 的视频文件夹，\n需要用「文件互传」把视频拷进去，\n或者用 adb push 推到 /sdcard/ 下"
                }
            }
        }.start()
    }

    /** 老系统（Android 6~12）直接读路径需要存储权限 */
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
            // 盒子把权限弹窗裁掉了，忽略
        }
    }

    /**
 * 退到"直接读路径"模式：优先挑 U 盘挂载点，没有就用内置存储。
 * 目录选择器给不出可用地址时的备用入口。
 */
    private fun switchToPathMode() {
        val usb = LocalFiles.usbVolumes()
        val target = usb.firstOrNull() ?: "/storage/emulated/0"
        LocalFiles.savePathRoot(this, target)
        toast("改用路径：$target")
        val rootId = LocalFiles.rootDocId(this) ?: return
        stack.clear()
        stack.add(rootId to LocalFiles.rootName(this).ifBlank { target })
        loadLocal(rootId)
    }

    /** 选一个本地目录（U 盘也在这张列表里） */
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
            // 没有系统文件选择器的盒子：退回"直接读路径"
            val target = LocalFiles.usbVolumes().firstOrNull() ?: "/storage/emulated/0"
            LocalFiles.savePathRoot(this, target)
            toast("没有系统目录选择器，改用路径：" + target)
            val rootId = LocalFiles.rootDocId(this) ?: return
            stack.clear()
            stack.add(rootId to LocalFiles.rootName(this).ifBlank { target })
            loadLocal(rootId)
        } catch (e: Exception) {
            toast("这台设备没有文件选择器，无法选择目录")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_TREE || resultCode != Activity.RESULT_OK) return
        val uri: Uri = data?.data ?: return
        if (!LocalFiles.saveRoot(this, uri)) {
            toast("没拿到这个目录的读取权限")
            return
        }
        val rootId = LocalFiles.rootDocId(this) ?: return
        stack.clear()
        stack.add(rootId to LocalFiles.rootName(this).ifBlank { "本地" })
        loadLocal(rootId)
    }

    // ---------------- 点击 ----------------

    /** 夸克：把当前文件夹设为动画目录 */
    private fun useQuarkCurrentAsRoot() {
        val cur = qStack.lastOrNull() ?: return
        if (cur.first.isBlank() || cur.first == "0") {
            toast("先进到一个放着动画的文件夹，再绑定")
            return
        }
        prefs.quarkRootFid = cur.first
        prefs.quarkRootName = cur.second
        prefs.quarkRootPath = qStack.joinToString("/") { it.second }
        toast("已绑定夸克目录：" + cur.second)
        finish()
    }

    private fun onItemClick(item: PanFile) {
        if (quarkMode) {
            if (item.isDir) {
                if (qStack.any { it.first == item.path }) return
                qStack.add(item.path to item.name)
                loadQuark(item.path)
                return
            }
            if (!item.isVideo()) {
                toast("这个格式放不了：" + item.name.substringAfterLast('.', "无后缀"))
                return
            }
            if (WatchLog.isLocked(this)) {
                toast("现在还在休息时间，等一下再看吧")
                return
            }
            val episodes = files.filter { it.isVideo() }.map { it.toEpisode() }
            val index = episodes.indexOfFirst { it.path == item.path }.coerceAtLeast(0)
            PlaylistHolder.set(currentDir, episodes, index, local = false, quark = true)
            prefs.lastLocal = false
            startActivity(Intent(this, PlayerActivity::class.java))
            return
        }
        if (item.isDir) {
            if (localMode) {
                if (stack.any { it.first == item.path }) return
                stack.add(item.path to item.name)
                loadLocal(item.path)
            } else {
                load(item.path)
            }
            return
        }
        if (!item.isVideo()) {
            toast("这个格式放不了：" + item.name.substringAfterLast('.', "无后缀"))
            return
        }

        if (WatchLog.isLocked(this)) {
            toast("现在还在休息时间，等一下再看吧")
            return
        }

        val episodes = files.filter { it.isVideo() }.map { it.toEpisode() }
        val index = episodes.indexOfFirst { it.path == item.path }.coerceAtLeast(0)
        PlaylistHolder.set(currentDir, episodes, index, localMode)
        if (currentDir.isNotBlank()) prefs.lastFolder = currentDir
        prefs.lastLocal = localMode
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    /**
     * 长按文件夹：置顶到首页（也就是收藏）。
     * 用 AlertDialog 而不是弹窗菜单，遥控器上下选定就够用。
     */
    private fun onItemLongClick(item: PanFile) {
        if (!item.isDir) {
            toast("只有文件夹可以置顶")
            return
        }
        val key = if (quarkMode) {
            prefs.makeQuarkPinKey(item.path, item.name)
        } else {
            prefs.makePinKey(localMode, item.path, item.name)
        }
        val pinned = prefs.isPinned(key)
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setItems(
                arrayOf(if (pinned) "从首页移除" else "置顶到首页（快捷入口）", "取消")
            ) { _, which ->
                if (which != 0) return@setItems
                val now = prefs.togglePin(key)
                toast(if (now) "已置顶到首页「" + item.name + "」" else "已从首页移除")
            }
            .show()
    }

    private fun useCurrentAsRoot() {
        if (currentDir.isBlank() || currentDir == "/") {
            toast("先进到一个放着动画的文件夹，再绑定")
            return
        }
        prefs.rootDir = currentDir
        prefs.panRootName = currentDir.substringAfterLast('/').ifBlank { currentDir }
        toast("已绑定动画目录：" + prefs.panRootName)
        updateBindButton()
        updatePanHint()
        if (pickMode) {
            finish()
        } else {
            binding.btnSetRoot.requestFocus()
        }
    }

    /** 当前是不是已经停在绑定目录（或网盘根）了 */
    private fun isAtBoundRoot(): Boolean {
        val bound = prefs.rootDir.ifBlank { "/" }
        return currentDir == bound || currentDir == "/"
    }

    /** 网盘模式下右上按钮的文案：当前就在绑定目录里就显示"已绑定" */
    private fun updateBindButton() {
        if (localMode) {
            binding.btnSetRoot.text = "换目录"
            return
        }
        binding.btnSetRoot.text = if (prefs.panBound() && prefs.rootDir == currentDir) {
            "已绑定 ✓"
        } else {
            "绑定此目录"
        }
    }

    /** 网盘模式下的说明文字，顺带告诉家长现在绑的是哪个目录 */
    private fun updatePanHint() {
        val boundName = prefs.panRootName.ifBlank { prefs.rootDir.substringAfterLast('/') }
        binding.tvHint.text = when {
            pickMode -> "进入放着动画的文件夹，然后按右上「选这个目录」"
            prefs.panBound() -> "动画目录：" + boundName + " · 只能看，改目录请去「家长设置 → 目录」"
            else -> "选中视频按「确认」开始播放 · 选中文件夹按「确认」进入 · 长按文件夹可置顶到首页"
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (quarkMode) {
                if (qStack.size > 1) {
                    qStack.removeAt(qStack.size - 1)
                    loadQuark(qStack[qStack.size - 1].first)
                    return true
                }
                finish()
                return true
            }
            if (localMode) {
                if (stack.size > 1) {
                    stack.removeAt(stack.size - 1)
                    loadLocal(stack[stack.size - 1].first)
                    return true
                }
            } else if (!pickMode) {
                // 到头了就回首页：置顶入口那一层（或绑定目录）是终点，不往外翻
                if (currentDir == entryRoot || isAtBoundRoot()) {
                    finish()
                    return true
                }
                val parent = currentDir.substringBeforeLast('/', "").ifBlank { "/" }
                // 父级如果跑到天花板外面去了，就停在天花板上
                val inside = parent == entryRoot ||
                    parent.startsWith(if (entryRoot.endsWith("/")) entryRoot else "$entryRoot/")
                load(if (entryRoot != "/" && !inside) entryRoot else parent)
                return true
            } else if (currentDir.length > 1) {
                val parent = currentDir.substringBeforeLast('/', "").ifBlank { "/" }
                load(parent)
                return true
            }
        }
        if (keyCode == KeyEvent.KEYCODE_MENU && !localMode && pickMode) {
            useCurrentAsRoot()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    companion object {
        private const val REQ_TREE = 1001
        private const val REQ_READ = 1002
    }
}