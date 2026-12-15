package com.kids.panplayer.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.recyclerview.widget.LinearLayoutManager
import com.kids.panplayer.R
import com.kids.panplayer.data.Episode
import com.kids.panplayer.data.LocalFiles
import com.kids.panplayer.data.PlaylistHolder
import com.kids.panplayer.data.Prefs
import com.kids.panplayer.data.SourceManager
import com.kids.panplayer.data.UA_PLAY
import com.kids.panplayer.data.WatchLog
import com.kids.panplayer.databinding.ActivityPlayerBinding
import com.kids.panplayer.util.focusAllClickable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.KidTalk
import com.kids.panplayer.util.formatClock
import com.kids.panplayer.util.setTextIfChanged
import com.kids.panplayer.util.Thumb
import android.widget.TextView
import com.kids.panplayer.util.toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 播放页 + 家长时长控制。
 *
 * 两套限制：
 *  - MODE_SINGLE：只放一集，播完立刻结束并进入休息锁
 *  - MODE_TIME：从开始播放计时 N 分钟，到点自动停
 * 两者都会叠加"每日总时长"的硬上限。
 *
 * 控制条（进度条 / 快退快进 / 本次时长）在 4 秒不动遥控器后自动收起，
 * 任何按键都会让它重新出现。
 */
class PlayerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var prefs: Prefs

    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    private var episodes: List<Episode> = emptyList()
    private var index = 0

    /** 本次会话已经真正播放的毫秒数（暂停不计） */
    private var playedMs = 0L
    private var lastTickAt = 0L

    /** 家长额外加的时间 */
    private var extraMs = 0L

    /**
     * 进入本页时，本轮在存储里已经看掉的毫秒数（决定本次能看多久的基准）。
     * 注意：这个值进来之后不再变动，本次会话的增量记在 playedMs 里，
     * 否则同一段时间会被扣两次。
     */
    private var roundUsedMs = 0L

    /** 还没写进存储的本轮增量，攒够几秒再落盘，别每 500ms 写一次 */
    private var roundPendingMs = 0L

    private var ended = false

    /** 这一集是否已经处理过片头跳转（每换一集重置） */
    private var introDone = false

    /** 这一集是否已经触发过片尾结束 */
    private var outroDone = false

    /** 片头片尾按"当前文件夹"记，同一个动画的所有集共用一套 */
    private val folderKey: String
        get() = PlaylistHolder.folder

    /** 本地/U 盘播放：吃 content:// 地址 */
    private var localMode = false

    /** 夸克网盘播放：用 fid 换 download_url */
    private var quarkMode = false

    /** 当前画面是不是兼容模式（TextureView） */
    private var usingTexture = false
    /** 自动重试次数，换集时归零 */
    private var retries = 0
    /** 用户主动按了暂停：回到前台、重连、重建 Surface 都不能替他继续播 */
    private var userPaused = false
    /** 暂停期间报过错：等用户按播放时再重连，别在暂停时偷偷把人叫醒 */
    private var errorWhilePaused = false
    /** 重试后要跳回的位置（-1 表示没有），READY 时消费 */
    private var pendingSeek = -1L

    /** 当前向网盘取播放地址的协程；换集 / 重试前先取消旧的，避免旧结果盖到新集 */
    private var fetchJob: Job? = null

    /** 取流阶段（还没拿到直链）的自动重试次数，换集时归零 */
    private var fetchRetries = 0

    /** 错误态按钮的动作：普通失败＝重新加载，登录失效＝返回首页 */
    private var retryAction: () -> Unit = { }

    /** 控制条是否展开；进页面默认收起，只看下键 / 菜单键才叫出来 */
    private var chromeShown = false

    /** 控制条要不要再多等一次（防止家长还在操作就被收走） */
    private var hidePostponed = false

    /** 选集面板是否展开 */
    private var episodeOpen = false

    /** 片头片尾设置对话框是否打开：打开期间菜单不自动隐藏，上下键也不收起菜单 */
    private var marksOpen = false

    /** 用户正在拖/按进度条，暂时不要用播放位置回写它 */
    private var dragging = false

    /** 进度条用千分比，避免 duration 还没出来时 max 为 0 */
    private val seekMax = 1000

    /**
     * 电视切"兼容模式"、切 HDMI 分辨率、换画面模式时，窗口尺寸会变。
     * Manifest 里声明了 configChanges，Activity 不会重建，
     * SurfaceView 也就不会新建 Surface —— 系统只能把旧 buffer 硬拉，
     * 结果就是画面被压扁、甚至左右复制成两份。
     * 这里把播放器摘下来再挂回去，强制要一块新 Surface。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        binding.playerView.postDelayed({
            if (!isFinishing && !isDestroyed) attachPlayer()
        }, 200L)
    }

    @UnstableApi
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // 关掉 PlayerView 自带的控制器，它可聚焦，会抢走遥控器按键
        binding.playerView.useController = false
        binding.playerViewTexture.useController = false
        // 遥控器：控制条上凡是能点的都要能被选中
        binding.root.focusAllClickable()
        prefs = Prefs.get(this)
        // 新进入＝明确要看；被系统重建＝沿用刚才停在哪的状态
        userPaused = if (savedInstanceState == null) false else prefs.pausedIntent

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()

        episodes = PlaylistHolder.episodes.toList()
        localMode = PlaylistHolder.local
        quarkMode = PlaylistHolder.quark
        if (episodes.isEmpty()) {
            toast("播放列表是空的")
            finish()
            return
        }
        index = PlaylistHolder.startIndex.coerceIn(0, episodes.size - 1)

        // 剩余时间接着上一段算：退出换片不清零，隔了足够久（休息间隔）才重置
        roundUsedMs = WatchLog.roundUsedMs(this, roundGapMinutes())

        player = buildPlayer()
        attachPlayer()

        binding.btnEndHome.setOnClickListener { exitNow() }
        binding.btnEndExtra.setOnClickListener {
            PinDialog(this, "家长验证") { extendTime() }.show()
        }
        binding.btnRetry.setOnClickListener { retryAction() }

        setupControls()
        applySeekTint()
        // 圆环描边贴着控件边缘，父容器一裁就缺一角，这里统一放开
        listOf(
            binding.btnPrev, binding.btnPlay, binding.btnNext,
            binding.btnLimitMinus, binding.btnLimitPlus,
            binding.btnMarks, binding.btnSettings, binding.btnEpisodes
        ).forEach { it.focusFx() }
        updateLimitLabel()
        // 进页面默认收起控制条，左右键直接拖进度；下键或菜单键才展开
        hideChromeInit()
        // 进播放页不预选任何按钮：焦点落在根容器上，画面干净；
        // 按方向键时由 onKeyDown 统一接管（下键才进入控制条）
        binding.root.isFocusable = true
        binding.root.isFocusableInTouchMode = true
        binding.root.requestFocus()

        // 手机上用手指点画面：叫出 / 收起控制条
        binding.root.setOnTouchListener { _, e ->
            if (e.action == android.view.MotionEvent.ACTION_UP) {
                if (chromeShown) doHideChrome() else showChrome()
            }
            true
        }

        if (dailyExhausted() || (prefs.mode == Prefs.MODE_TIME && baseLimitMs() <= 0L)) {
            ended = true
            showEndPanel("今天已经看了不少")
            return
        }
        playCurrent()
    }

    // ---------------- 播放器 ----------------

    @UnstableApi
    private fun buildPlayer(): ExoPlayer {
        val headers = HashMap<String, String>()
        headers["Referer"] = "https://pan.baidu.com/disk/home"
        // 取流同样要带整组 Cookie（只带 BDUSS 会被判未登录）
        if (quarkMode && prefs.quarkCookie.isNotBlank()) {
            headers["Cookie"] = prefs.quarkCookie
            headers["Referer"] = "https://pan.quark.cn/"
        } else if (prefs.cookieRaw.isNotBlank()) {
            headers["Cookie"] = prefs.cookieRaw
        } else if (prefs.bduss.isNotBlank()) {
            var cookie = "BDUSS=" + prefs.bduss
            if (prefs.stoken.isNotBlank()) cookie += "; STOKEN=" + prefs.stoken
            headers["Cookie"] = cookie
        }

        val http = OkHttpDataSource.Factory(
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        )
            .setUserAgent(UA_PLAY)
            .setDefaultRequestProperties(headers)

        val dataSource = DefaultDataSource.Factory(this, http)
        // 有些盒子的硬解只认 1080p，遇到 4K/HDR 直接初始化失败。
        // 打开回退后，ExoPlayer 会依次再试其他解码器（包括软解），能救回一部分文件。
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        // 4K 不是必须：有多个清晰度时只要 1080p 以内的轨道，别让老盒子去啃 4K
        val trackSelector = DefaultTrackSelector(this).apply {
            setParameters(buildUponParameters().setMaxVideoSize(1920, 1080))
        }
        // 网盘直链容易抖：缓冲拉长一点，中途抽一下也不至于卡死重来
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 90_000, 2_500, 5_000)
            .build()
        val exo = ExoPlayer.Builder(this, renderers)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .build()

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        binding.tvMsg.visibility = View.VISIBLE
                        binding.tvMsg.text = "画面正在跑过来…"
                    }
                    Player.STATE_READY -> {
                        binding.tvMsg.visibility = View.GONE
                        if (pendingSeek >= 0) {
                            // 自动重试回来的：接着刚才断掉的地方放
                            player?.seekTo(pendingSeek)
                            pendingSeek = -1L
                        } else {
                            // 真正能拿到时长了，这时跳片头才靠谱
                            maybeSkipIntro()
                        }
                        cacheCoverOnce()
                    }
                    Player.STATE_ENDED -> onEpisodeEnded()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // 兜底：暂停状态被任何来源（电视 CEC、按键重发、解码器重启）拉起来，立刻按回去
                if (isPlaying && userPaused) {
                    binding.root.post { if (userPaused) player?.pause() }
                }
                // 暂停/缓冲时别空转：这个循环每 500ms 刷一次界面，停了才不白耗电
                if (isPlaying) startTicking() else handler.removeCallbacks(tickRunnable)
                refreshPlayLabel()
            }

            override fun onPlayerError(error: PlaybackException) {
                // 暂停状态报错不要重连：重连会替用户把视频放起来，而且不播根本不需要数据
                if (userPaused) {
                    errorWhilePaused = true
                    return
                }
                // 先别急着报错。绝大多数情况是网盘直链抖一下、或解码器抽风，
                // 自动重试两次能救回来大半，第二次顺手换一种渲染方式再试。
                if (retries < 2 && !ended) {
                    retries++
                    pendingSeek = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
                    binding.tvMsg.visibility = View.VISIBLE
                    binding.tvMsg.text =
                        if (retries == 1) "画面断了，正在重连…" else "换个方式再试一次…"
                    if (retries == 2) switchSurfaceSilently()
                    handler.postDelayed({ playCurrent(retry = true) }, 900L)
                    return
                }
                showFatalMessage(explainError(error), false)
            }
        })
        return exo
    }

    /**
     * 把 ExoPlayer 的错误码翻成人话。
     * 最常见的其实不是网盘限制，而是设备解不了 4K / HDR / HEVC 这种高规格文件。
     */
    private fun explainError(e: PlaybackException): String {
        val name = e.errorCodeName
        return when {
            name.contains("DECODING") || name.contains("DECODER_INIT") ->
                "这台设备解不了这个画面（$name）\n" +
                    "4K / HDR / H.265(HEVC) 这种高规格最容易这样，\n" +
                    "换成 1080p 的 mp4 一般都能放"
            name.contains("UNSUPPORTED") || name.contains("PARSING") ->
                "格式不支持（$name）\n" +
                    "rmvb、部分封装怪异的 mkv 会这样，\n换个 mp4 / 标准 mkv 试试"
            name.startsWith("ERROR_CODE_IO") || name.contains("TIMEOUT") ->
                "读取中断（$name）\n" +
                    "网盘直链可能过期或限速了，\n返回首页重新进一次这个视频"
            else ->
                "播放失败（$name）\n换一集试试；一直这样的话把这个错误码发我"
        }
    }

    private fun playCurrent(retry: Boolean = false) {
        if (!retry) {
            retries = 0
            fetchRetries = 0
            errorWhilePaused = false
        }
        // 换集 / 重试前取消上一次还在跑的取流请求，避免旧结果盖到新集
        fetchJob?.cancel()
        binding.btnRetry.visibility = View.GONE
        if (index !in episodes.indices) {
            finish()
            return
        }
        val episode = episodes[index]
        val prefix = when {
            localMode -> "本地"
            quarkMode -> "夸克"
            else -> "第 ${index + 1} 集"
        }
        binding.tvTitle.text = "$prefix · ${episode.title}"
        binding.endPanel.visibility = View.GONE
        binding.tvMsg.visibility = View.VISIBLE
        binding.tvMsg.text = if (localMode) "正在打开本地文件…" else "正在获取播放地址…"
        ended = false
        introDone = false
        outroDone = false
        binding.sbProgress.progress = 0
        binding.tvPosition.text = "00:00"
        binding.tvDuration.text = "--:--"
        updateLimitLabel()

        val exo = player ?: return

        if (quarkMode) {
            fetchJob = lifecycleScope.launch {
                try {
                    val src = com.kids.panplayer.data.Quark.playUrl(prefs.quarkCookie, episode.path)
                    prefs.lastDlink = src.url
                    prefs.lastQuark = true
                    val exo2 = player ?: return@launch
                    exo2.setMediaItem(MediaItem.fromUri(src.url))
                    val saved = WatchLog.progress(this@PlayerActivity, episode.path)
                    if (saved > 0L) exo2.seekTo(saved)
                    exo2.prepare()
                    exo2.playWhenReady = !userPaused
                    startTicking()
                } catch (e: Exception) {
                    onFetchFailed("夸克", e)
                }
            }
            return
        }

        if (localMode) {
            val uri = LocalFiles.uriOf(this, episode.path)
            if (uri == null) {
                showFatalMessage("本地文件打不开了\n目录授权可能已失效，回首页重新选一次目录", true)
                return
            }
            prefs.lastQuark = false
            exo.setMediaItem(MediaItem.fromUri(uri))
            val saved = WatchLog.progress(this, episode.path)
            if (saved > 0L) exo.seekTo(saved)
            exo.prepare()
            exo.playWhenReady = !userPaused
            startTicking()
            return
        }

        fetchJob = lifecycleScope.launch {
            try {
                prefs.lastFsId = episode.fsId
                prefs.lastQuark = false
                val src = SourceManager.get(this@PlayerActivity).playUrl(episode.fsId, episode.path)
                // 记下直链，首页用它抓首帧当封面（过期就退回落色块）
                prefs.lastDlink = src.url
                val exo2 = player ?: return@launch
                val item = if (src.hls) {
                    MediaItem.Builder()
                        .setUri(src.url)
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .build()
                } else {
                    MediaItem.fromUri(src.url)
                }
                exo2.setMediaItem(item)
                val saved = WatchLog.progress(this@PlayerActivity, episode.path)
                if (saved > 0L) exo2.seekTo(saved)
                exo2.prepare()
                exo2.playWhenReady = !userPaused
                startTicking()
            } catch (e: Exception) {
                onFetchFailed("百度", e)
            }
        }
    }

    // ---------------- 取流失败兜底 ----------------

    /** 错误信息里能认出是登录态失效（而不是普通网络抖动）的关键词 */
    private fun isLoginExpired(msg: String?): Boolean {
        val m = msg ?: return false
        return listOf(
            "登录", "失效", "未登录", "票据", "cookie", "bduss",
            "-6", "111", "112", "401", "31001"
        ).any { m.contains(it, true) }
    }

    /**
     * 向网盘要播放地址失败：先自动重试一次（网络抖一下能救回来），
     * 仍失败再给出可点的重试 / 返回首页入口。
     */
    private fun onFetchFailed(prefix: String, e: Exception) {
        if (fetchRetries < 1 && !ended) {
            fetchRetries++
            binding.tvMsg.visibility = View.VISIBLE
            binding.tvMsg.text = "${prefix}取流不太顺，正在重试…"
            handler.postDelayed({ playCurrent(retry = true) }, 900L)
            return
        }
        val msg = e.message ?: "未知错误"
        val expired = isLoginExpired(msg)
        val body = if (expired) {
            "登录已失效，需要回首页重新扫码登录"
        } else {
            "${prefix}拿不到播放地址\n$msg"
        }
        showFatalMessage(body, expired)
    }

    /** 最终失败：展示文案 + 一个遥控器能选中的按钮 */
    private fun showFatalMessage(msg: String, expired: Boolean) {
        binding.tvMsg.visibility = View.VISIBLE
        binding.tvMsg.text = msg
        binding.btnRetry.visibility = View.VISIBLE
        binding.btnRetry.text = if (expired) "返回首页" else "重新加载"
        retryAction = if (expired) {
            { exitNow() }
        } else {
            {
                binding.btnRetry.visibility = View.GONE
                playCurrent()
            }
        }
        binding.btnRetry.post { binding.btnRetry.requestFocus() }
    }

    private fun onEpisodeEnded() {
        if (ended) return
        WatchLog.setProgress(this, episodes[index].path, 0L)

        if (prefs.mode == Prefs.MODE_TIME && index + 1 < episodes.size) {
            index++
            playCurrent()
            return
        }
        val title = if (prefs.mode == Prefs.MODE_SINGLE) "这一集看完啦" else "今天看的都看完啦"
        endSession(title)
    }

    // ---------------- 控制条 ----------------

    /** 进度条单独上色：主题属性在 SeekBar 的 drawable 里可能解析不出来 */
    private fun applySeekTint() {
        val ta = obtainStyledAttributes(intArrayOf(R.attr.kpAccent))
        val accent = ta.getColor(0, 0xFFFFC84D.toInt())
        ta.recycle()

        binding.sbProgress.setOnFocusChangeListener { _, has ->
            val to = if (has) 1.4f else 1f
            binding.sbThumb.animate().scaleX(to).scaleY(to).setDuration(120).start()
        }

        // 轨道自己画：SeekBar 自带的 progressDrawable 在电视上画不出底色
        val radius = 4 * resources.displayMetrics.density
        binding.sbTrack.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(0x4DFFFFFF)
        }
        binding.sbFill.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(accent)
        }
    }

    private fun setupControls() {
        binding.sbProgress.max = seekMax
        // 遥控器每按一下走 1%（20 分钟片子约 12 秒），比默认的 5% 更精细
        binding.sbProgress.keyProgressIncrement = 10

        binding.rvEpisodes.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)

        binding.sbProgress.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                updateSeekFill(progress)
                val exo = player ?: return
                val dur = exo.duration
                if (dur <= 0L) return
                val target = dur * progress / seekMax
                binding.tvPosition.text = formatClock(target)
                exo.seekTo(target)
            }

            override fun onStartTrackingTouch(bar: android.widget.SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: android.widget.SeekBar) {
                dragging = false
            }
        })

        binding.btnPlay.setOnClickListener { togglePlay() }
        binding.btnPrev.setOnClickListener { goEpisode(-1) }
        binding.btnNext.setOnClickListener { goEpisode(1) }
        binding.btnLimitMinus.setOnClickListener { adjustLimit(-5) }
        binding.btnLimitPlus.setOnClickListener { adjustLimit(5) }
        binding.btnMarks.setOnClickListener { showMarksDialog() }
        binding.btnEpisodes.setOnClickListener { toggleEpisodePanel() }
        binding.btnSettings.setOnClickListener {
            // 播放页直接进设置，省得退出去再点，仍然要家长密码
            PinDialog(this, "家长验证") { openSettings() }.show()
        }
    }

    /**
     * 片头：一集刚准备好（拿到时长）时，如果这个文件夹设过片头，
     * 直接从片头结束点开始，开场曲和台标就不看了。
     * 只有"从头开始"或者进度还落在片头区间内才跳，避免把家长拖回去的进度又顶走。
     */
    private fun maybeSkipIntro() {
        if (introDone) return
        val exo = player ?: return
        val intro = prefs.introMs(folderKey)
        if (intro <= 0L) {
            introDone = true
            return
        }
        val dur = exo.duration
        // 片头比整集还长说明设置错了（比如换了文件夹），这次不跳
        if (dur > 0L && intro >= dur - 30_000L) {
            introDone = true
            return
        }
        if (exo.currentPosition < intro) {
            exo.seekTo(intro)
            toast("已跳过片头 ${formatClock(intro)}")
        }
        introDone = true
    }

    /** 片尾：播到设定的片尾开始点就算看完，交给原有的「本集结束」逻辑 */
    private fun checkOutro(): Boolean {
        if (outroDone || ended) return false
        val exo = player ?: return false
        val mark = prefs.outroMs(folderKey)
        if (mark <= 0L) return false
        val dur = exo.duration
        if (dur <= 0L || mark >= dur - 5_000L) return false
        if (exo.currentPosition < mark) return false
        outroDone = true
        toast("已跳过片尾")
        onEpisodeEnded()
        return true
    }

    /**
     * 片头片尾设置面板（不需要家长密码）。
     * 记的是"位置"：片头记结束点，片尾记开始点；以文件夹为单位存，
     * 以后这个文件夹里的每一集都自动套用。
     */
    private fun showMarksDialog() {
        // 片头片尾只是记忆播放位置，不涉及时长和密码，直接开面板
        openMarksPanel()
    }

    private fun openMarksPanel() {
        val exo = player
        val pos = exo?.currentPosition ?: 0L
        val dur = exo?.duration ?: 0L
        val intro = prefs.introMs(folderKey)
        val outro = prefs.outroMs(folderKey)
        val now = formatClock(pos)
        val introText = if (intro > 0L) "跳过前 ${formatClock(intro)}" else "未设置"
        val outroText = if (outro > 0L) "${formatClock(outro)} 之后算看完" else "未设置"
        val title = "片头片尾（本文件夹）\n片头 $introText · 片尾 $outroText\n当前停在 $now"

        val items = arrayOf(
            "把 $now 设为片头结束（从这里开始看）",
            "把 $now 设为片尾开始（到这里算看完）",
            "清除本文件夹的片头片尾",
            "关闭"
        )

        val wasPlaying = exo?.isPlaying == true
        exo?.pause()
        // 设置面板打开期间：停掉菜单自动隐藏倒计时，菜单保持显示
        handler.removeCallbacks(hideChromeRunnable)
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(items) { _, which ->
                val p = player
                when (which) {
                    0 -> {
                        if (p != null && dur > 0L && pos >= dur - 10_000L) {
                            toast("这里已经接近结尾了，再往前一点设片头")
                        } else {
                            prefs.setIntroMs(folderKey, pos)
                            toast("片头已设为 $now，本文件夹以后都从这里开始")
                        }
                    }
                    1 -> {
                        if (p != null && pos < 10_000L) {
                            toast("这里还是开头，先往后拖到片尾再设")
                        } else {
                            prefs.setOutroMs(folderKey, pos)
                            toast("片尾已设为 $now，以后播到这里就算看完")
                        }
                    }
                    2 -> {
                        prefs.clearSkipMarks(folderKey)
                        toast("已清除本文件夹的片头片尾")
                    }
                }
            }
            .create()
        dialog.setOnDismissListener {
            marksOpen = false
            if (wasPlaying && !ended) player?.play()
            // 面板关掉后重新挂回菜单自动隐藏倒计时
            showChrome()
        }
        marksOpen = true
        dialog.show()
    }

    private fun openSettings() {
        try {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra("no_pin", true))
        } catch (e: Exception) {
            toast("打不开设置页")
        }
    }

    /** 上一集 / 下一集 */
    private fun goEpisode(delta: Int) {
        if (ended) return
        val target = index + delta
        if (target !in episodes.indices) {
            toast(if (delta < 0) "已经是第一集了" else "已经是最后一集了")
            return
        }
        // 换集前把当前这集看到哪儿记下来
        saveProgress()
        userPaused = false
        prefs.pausedIntent = false
        errorWhilePaused = false
        index = target
        playCurrent()
        showChrome()
    }

    private fun toggleEpisodePanel() {
        if (episodeOpen) closeEpisodePanel() else openEpisodePanel()
    }

    private fun openEpisodePanel() {
        if (episodes.isEmpty()) {
            toast("没有可切换的剧集")
            return
        }
        episodeOpen = true
        val poster = Thumb.peek(Thumb.dirKey(folderKey))
        binding.tvEpisodeCount.text = "共 ${episodes.size} 集"
        binding.rvEpisodes.adapter = EpisodeCardAdapter(episodes, index, poster) { pos ->
            jumpToEpisode(pos)
        }
        binding.episodePanel.visibility = View.VISIBLE
        showChrome()
        // 先滚动到当前集，再把焦点落到它上面；遥控器左右即可在剧集间移动
        binding.rvEpisodes.scrollToPosition(index)
        binding.rvEpisodes.post {
            // 再等一帧，等子项完成布局后再按位置找卡片，避免找不到、焦点落空
            binding.rvEpisodes.post {
                val lm = binding.rvEpisodes.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager
                val child = lm?.findViewByPosition(index)
                    ?: binding.rvEpisodes.getChildAt(0)
                child?.requestFocus()
            }
        }
    }

    private fun closeEpisodePanel() {
        episodeOpen = false
        binding.episodePanel.visibility = View.GONE
    }

    private fun jumpToEpisode(pos: Int) {
        if (pos !in episodes.indices || ended) return
        if (pos == index) {
            closeEpisodePanel()
            return
        }
        saveProgress()
        userPaused = false
        prefs.pausedIntent = false
        errorWhilePaused = false
        index = pos
        closeEpisodePanel()
        playCurrent()
        showChrome()
    }

    private fun togglePlay() {
        val exo = player ?: return
        if (exo.playWhenReady) {
            userPaused = true
            prefs.pausedIntent = true
            exo.pause()
        } else {
            userPaused = false
            prefs.pausedIntent = false
            if (errorWhilePaused) {
                errorWhilePaused = false
                playCurrent(retry = true)
                refreshPlayLabel()
                return
            }
            exo.play()
            startTicking()
        }
        refreshPlayLabel()
    }

    private fun refreshPlayLabel() {
        val playing = player?.playWhenReady == true
        val icon = if (playing) R.drawable.ic_pause else R.drawable.ic_play
        if (binding.btnPlay.tag != icon) {
            binding.btnPlay.tag = icon
            binding.btnPlay.setImageResource(icon)
            binding.btnPlay.contentDescription = if (playing) "暂停" else "继续播放"
        }
    }

    private fun seekBy(delta: Long) {
        val exo = player ?: return
        val dur = exo.duration
        var target = (exo.currentPosition + delta).coerceAtLeast(0L)
        if (dur > 0L) target = target.coerceAtMost(dur)
        exo.seekTo(target)
        binding.tvPosition.text = formatClock(target)
    }

    /**
     * 播放中调本次时长：+5 / -5 分钟。
     * 只影响这一次，不写进设置 —— 设置页里的"单次时长"才是长期值。
     */
    private fun adjustLimit(deltaMin: Int) {
        if (prefs.mode == Prefs.MODE_SINGLE) {
            // 单集模式下按了时长键，家长显然是想按时间限制，自动切过来
            prefs.mode = Prefs.MODE_TIME
            toast("已切换为「按时间播放」")
        }
        val base = baseLimitMs()
        val target = (base + extraMs + deltaMin * 60_000L).coerceIn(60_000L, 180 * 60_000L)
        extraMs = target - base
        // 缩短到现在已经看完的长度以下会立刻结束，给个 1 分钟缓冲
        if (playedMs >= target) extraMs = (playedMs - base) + 60_000L

        updateLimitLabel()
        updateRemainLabel()
        toast("本次 " + (target / 60_000L) + " 分钟")
    }

    private fun updateLimitLabel() {
        val extraMin = (extraMs / 60_000L).toInt()
        val text = when {
            prefs.mode == Prefs.MODE_SINGLE -> "只放一集"
            extraMin > 0 -> "本次 ${prefs.limitMinutes} 分钟 · 加时 $extraMin 分"
            else -> "本次 ${prefs.limitMinutes} 分钟"
        }
        binding.tvLimit.setTextIfChanged(text)
    }

    /** 进页面时直接藏好控制条（无动画），左右键此时用于拖进度 */
    private fun hideChromeInit() {
        chromeShown = false
        listOf(binding.chromeTop, binding.controlsPanel).forEach {
            it.alpha = 0f
            it.visibility = View.INVISIBLE
        }
    }

    private fun showChrome() {
        chromeShown = true
        hidePostponed = false
        handler.removeCallbacks(hideChromeRunnable)
        listOf(binding.chromeTop, binding.controlsPanel).forEach { v ->
            v.animate().alpha(1f).setDuration(150).start()
            v.visibility = View.VISIBLE
        }
        handler.postDelayed(hideChromeRunnable, 4000L)
    }

    private val hideChromeRunnable = Runnable { doHideChrome() }

    private fun doHideChrome() {
        if (binding.endPanel.visibility == View.VISIBLE) return
        // 选集面板展开时不自动收起，等用户选完或返回
        if (episodeOpen) return
        // 片头片尾设置面板打开时，菜单保持显示，不自动隐藏
        if (marksOpen) return
        // 家长正在控制条里操作（焦点还在上面）：多等 3 秒再收，不会一直赖着不消失
        if (isInControls(currentFocus) && !hidePostponed) {
            hidePostponed = true
            handler.postDelayed(hideChromeRunnable, 3000L)
            return
        }
        chromeShown = false
        // 收起前把焦点还给页面，否则按键会被某个看不见的按钮吃掉
        currentFocus?.clearFocus()
        listOf(binding.chromeTop, binding.controlsPanel).forEach { v ->
            v.animate().alpha(0f).setDuration(250).withEndAction {
                // 用 INVISIBLE 而不是 GONE：保持布局不变，窗口不用重新排版，
                // 压在下面的 SurfaceView 也就不会闪一下
                if (!chromeShown) v.visibility = View.INVISIBLE
            }.start()
        }
    }

    /**
     * 把播放器挂到当前选中的画面上。
     * 默认 SurfaceView；兼容模式用 TextureView（压在上面的控制条不会让它闪）。
     */
    private fun attachPlayer() {
        usingTexture = prefs.playerTexture
        binding.playerView.player = null
        binding.playerViewTexture.player = null
        binding.playerView.visibility = if (usingTexture) View.GONE else View.VISIBLE
        binding.playerViewTexture.visibility = if (usingTexture) View.VISIBLE else View.GONE
        if (usingTexture) binding.playerViewTexture.player = player
        else binding.playerView.player = player
    }

    /** 重试时用：换一种渲染方式，但不弹提示、不叫出控制条 */
    private fun switchSurfaceSilently() {
        // 只在这次播放里换，不改全局设置——画面模式是家长在设置里定的
        usingTexture = !usingTexture
        binding.playerView.player = null
        binding.playerViewTexture.player = null
        binding.playerView.visibility = if (usingTexture) View.GONE else View.VISIBLE
        binding.playerViewTexture.visibility = if (usingTexture) View.VISIBLE else View.GONE
        if (usingTexture) binding.playerViewTexture.player = player
        else binding.playerView.player = player
    }

    private fun isInControls(v: View?): Boolean {
        var cur = v
        while (cur != null) {
            if (cur === binding.controlsPanel || cur === binding.episodePanel) return true
            val parent = cur.parent
            cur = if (parent is View) parent else null
        }
        return false
    }

    // ---------------- 计时 ----------------

    private fun startTicking() {
        lastTickAt = SystemClock.elapsedRealtime()
        handler.removeCallbacks(tickRunnable)
        handler.post(tickRunnable)
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val exo = player
            if (exo != null && exo.isPlaying && !ended) {
                val delta = (now - lastTickAt).coerceIn(0L, 3000L)
                playedMs += delta
                roundPendingMs += delta
                // 每 5 秒写一次，够及时也不至于频繁碰存储
                if (roundPendingMs >= 5_000L) flushRound()
            }
            lastTickAt = now
            updateRemainLabel()
            updateProgressUi()

            // 片尾：到了设定的位置就直接算这一集看完
            if (checkOutro()) return

            if (!ended && prefs.mode == Prefs.MODE_TIME) {
                val limit = limitMs()
                if (limit > 0L && playedMs >= limit) {
                    endSession("今天看够啦")
                    return
                }
            }
            handler.postDelayed(this, 500L)
        }
    }

    /** 已播进度条的实际长度（和 SeekBar 的可滑动范围严格对齐） */
    private fun updateSeekFill(pct: Int) {
        val bar = binding.sbProgress
        if (bar.width <= 0) return
        val usable = (bar.width - bar.paddingLeft - bar.paddingRight).coerceAtLeast(1)
        val w = (usable.toLong() * pct / seekMax).toInt()

        (binding.sbFill.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
            if (lp.width != w) {
                lp.width = w
                binding.sbFill.layoutParams = lp
            }
        }
        // 圆点自己摆：SeekBar 原生 thumb 在部分电视上会往下掉半格
        (binding.sbThumb.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
            val x = bar.paddingLeft + w - lp.width / 2
            if (lp.leftMargin != x) {
                lp.leftMargin = x
                binding.sbThumb.layoutParams = lp
            }
        }
    }

    private fun updateProgressUi() {
        val exo = player ?: return
        val dur = exo.duration
        if (dur > 0L) {
            binding.tvDuration.setTextIfChanged(formatClock(dur))
            if (!dragging) {
                val pos = exo.currentPosition.coerceIn(0L, dur)
                val pct = (pos * seekMax / dur).toInt().coerceIn(0, seekMax)
                // 进度条只在真的前进了才写，避免每 500ms 无意义地重绘
                if (binding.sbProgress.progress != pct) binding.sbProgress.progress = pct
                updateSeekFill(pct)
                // 缓冲到哪了：网盘取流时这一段就是"能拖过去"的范围
                val buf = exo.bufferedPosition.coerceIn(0L, dur)
                val bPct = (buf * seekMax / dur).toInt().coerceIn(pct, seekMax)
                if (binding.sbProgress.secondaryProgress != bPct) {
                    binding.sbProgress.secondaryProgress = bPct
                }
                binding.tvPosition.setTextIfChanged(formatClock(pos))
            }
        } else {
            binding.tvDuration.setTextIfChanged("--:--")
        }
    }

    private var coverCached = false

    /**
     * 播放一次就补一张首页封面。
     * 首页那次抓帧可能因为权限/直链过期失败，但能播到这里说明资源是通的，
     * 这时候强制重抓基本都能成；兼容模式下顺手把当前画面直接存下来。
     */
    @UnstableApi
    private fun cacheCoverOnce() {
        if (coverCached) return
        coverCached = true
        // 先把当前这一集写进"上次播放"：首页和封面都用它算缓存键，
        // 不写就会出现「把这一集的画面存到上一集的键上」
        episodes.getOrNull(index)?.let { ep ->
            prefs.lastPath = ep.path
            prefs.lastFolder = PlaylistHolder.folder
            prefs.lastTitle = ep.name
            prefs.lastLocal = localMode
            prefs.lastQuark = quarkMode
        }
        val src = Thumb.sourceForLast(this) ?: return
        captureFrame(src)
        Thumb.load(this, src, force = true) { }

    }

    /**
     * 直接从正在播放的画面上抠一帧。
     * TextureView 能自己出图；SurfaceView 得用 PixelCopy 从画面里拷。
     */
    @UnstableApi
    private fun captureFrame(src: Thumb.Source, attempt: Int = 0) {
        val key = Thumb.keyOf(src)
        // 首帧还没上屏时抓到的是一片黑，所以等一会儿；失败就再往后挪一次
        val delay = if (attempt == 0) 3_000L else 6_000L
        fun retry() {
            if (attempt < 1) captureFrame(src, attempt + 1)
        }

        if (usingTexture) {
            binding.playerViewTexture.postDelayed({
                val tv = binding.playerViewTexture.videoSurfaceView as? android.view.TextureView
                val bmp = runCatching { tv?.bitmap }.getOrNull()
                if (bmp != null && !isMostlyBlack(bmp)) Thumb.store(this, key, bmp) else retry()
            }, delay)
            return
        }

        if (android.os.Build.VERSION.SDK_INT < 24) return
        binding.playerView.postDelayed({
            val sv = binding.playerView.videoSurfaceView as? android.view.SurfaceView
            if (sv == null || sv.width <= 0 || sv.height <= 0) {
                retry()
                return@postDelayed
            }
            val bmp = runCatching {
                android.graphics.Bitmap.createBitmap(
                    sv.width, sv.height, android.graphics.Bitmap.Config.ARGB_8888
                )
            }.getOrNull()
            if (bmp == null) {
                retry()
                return@postDelayed
            }
            runCatching {
                android.view.PixelCopy.request(sv, bmp, { result ->
                    if (result == android.view.PixelCopy.SUCCESS && !isMostlyBlack(bmp)) {
                        Thumb.store(this, key, bmp)
                    } else {
                        retry()
                    }
                }, android.os.Handler(android.os.Looper.getMainLooper()))
            }.onFailure { retry() }
        }, delay)
    }

    /** 抽到的一帧如果几乎全黑，说明画面还没出来，不能当封面 */
    private fun isMostlyBlack(bmp: android.graphics.Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return true
        var sum = 0L
        var n = 0
        var x = 0
        while (x < w) {
            var y = 0
            while (y < h) {
                val c = bmp.getPixel(x, y)
                sum += ((c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)) / 3
                n++
                y += (h / 8).coerceAtLeast(1)
            }
            x += (w / 8).coerceAtLeast(1)
        }
        return n == 0 || sum / n < 12
    }

    /**
     * 退出播放器那一刻抓当前画面，存成首页"上次观看"封面。
     * 必须在 Surface 释放前（onPause）抓；抓到黑场就保留旧截图，不覆盖。
     */
    @UnstableApi
    private fun captureLastShot() {
        val path = prefs.lastPath
        if (path.isBlank()) return
        val key = Thumb.lastShotKey(path)

        if (usingTexture) {
            val tv = binding.playerViewTexture.videoSurfaceView as? android.view.TextureView
            val bmp = runCatching { tv?.bitmap }.getOrNull()
            if (bmp != null && !isMostlyBlack(bmp)) Thumb.store(this, key, bmp)
            return
        }
        if (android.os.Build.VERSION.SDK_INT < 24) return
        val sv = binding.playerView.videoSurfaceView as? android.view.SurfaceView
        if (sv == null || sv.width <= 0 || sv.height <= 0) return
        val bmp = runCatching {
            android.graphics.Bitmap.createBitmap(
                sv.width, sv.height, android.graphics.Bitmap.Config.ARGB_8888
            )
        }.getOrNull() ?: return
        runCatching {
            android.view.PixelCopy.request(sv, bmp, { result ->
                if (result == android.view.PixelCopy.SUCCESS && !isMostlyBlack(bmp)) {
                    Thumb.store(this, key, bmp)
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        }
    }

    /** 单次时长，并叠加每日剩余额度 */
    /** 多久没看就认为"休息过了"，下一段重新计时 */
    private fun roundGapMinutes(): Int =
        if (prefs.cooldownMinutes > 0) prefs.cooldownMinutes else 30

    private fun baseLimitMs(): Long {
        // 本轮额度 = 设置值 - 本轮已经看的（退出重进不清零）
        var limit = prefs.limitMinutes * 60_000L - roundUsedMs
        val daily = prefs.dailyMinutes
        if (daily > 0) {
            val remain = daily * 60_000L - WatchLog.playedTodayMs(this)
            limit = minOf(limit, remain.coerceAtLeast(0L))
        }
        return limit.coerceAtLeast(0L)
    }

    private fun limitMs(): Long = baseLimitMs() + extraMs

    private fun dailyExhausted(): Boolean {
        val daily = prefs.dailyMinutes
        return daily > 0 && WatchLog.playedTodayMs(this) >= daily * 60_000L
    }

    private fun updateRemainLabel() {
        if (prefs.mode == Prefs.MODE_TIME) {
            val remain = (limitMs() - playedMs).coerceAtLeast(0L)
            binding.tvRemain.setTextIfChanged("剩余 " + formatClock(remain))
            val color = ContextCompat.getColor(
                this, if (remain <= 60_000L) R.color.danger else R.color.accent
            )
            if (binding.tvRemain.currentTextColor != color) binding.tvRemain.setTextColor(color)
        } else {
            binding.tvRemain.setTextIfChanged("第 ${index + 1}/${episodes.size} 集")
            val color = ContextCompat.getColor(this, R.color.accent)
            if (binding.tvRemain.currentTextColor != color) binding.tvRemain.setTextColor(color)
        }
    }

    // ---------------- 收尾 ----------------

    private fun endSession(title: String) {
        if (ended) return
        ended = true
        handler.removeCallbacks(tickRunnable)
        saveProgress()
        player?.pause()
        refreshPlayLabel()

        WatchLog.addPlayed(this, playedMs)
        playedMs = 0L
        WatchLog.lockFor(this, prefs.cooldownMinutes)
        // 时长先落盘；"这一轮什么时候重置"交给"多久没看"来判断，
        // 免得刚结束就重新给满额度（家长加时后也还在同一轮里）
        flushRound()

        showEndPanel(title)
    }

    private fun showEndPanel(why: String) {
        doHideChrome()
        binding.endPanel.visibility = View.VISIBLE
        // 大标题讲小恐龙要去干嘛（理由），副标题交代看完没 + 多久回来
        binding.tvEndTitle.text = KidTalk.headline()
        binding.tvEndSub.text = KidTalk.restLine(prefs.cooldownMinutes, why)
        // 白天是"背着包出门玩"，夜里是"睡着了"，图和字对得上
        binding.ivEndMascot.setImageResource(
            if (KidTalk.isNight()) R.drawable.mascot_sleep else R.drawable.mascot_play
        )
        binding.btnEndHome.requestFocus()
    }

    /**
     * 家长加时（时间到之后按「家长加 10 分钟」）。
     * 语义是"在本轮之外再多给 minutes 分钟"：到点时基础额度已经看完，
     * 重新读一遍本轮已用把基础剩余清零，本次只额外留 minutes 分钟，
     * playedMs 从 0 重新计加时这段，避免把基础额度白送回来、也避免重复计时。
     */
    private fun extendTime(minutes: Int = 10) {
        if (prefs.mode == Prefs.MODE_SINGLE) prefs.mode = Prefs.MODE_TIME
        roundUsedMs = WatchLog.roundUsedMs(this, roundGapMinutes())
        extraMs = minutes * 60_000L
        playedMs = 0L
        ended = false
        WatchLog.clearLock(this)
        binding.endPanel.visibility = View.GONE

        val exo = player
        if (exo != null && exo.playbackState == Player.STATE_ENDED) {
            if (index + 1 < episodes.size) {
                index++
                playCurrent()
            } else {
                toast("已经是最后一集了")
                exitNow()
            }
        } else {
            userPaused = false
            exo?.play()
            startTicking()
        }
        updateLimitLabel()
        updateRemainLabel()
        showChrome()
    }

    /** 把攒着的本轮增量写进存储（同时刷新"最后在播"时间） */
    private fun flushRound() {
        if (roundPendingMs <= 0L) return
        WatchLog.addRound(this, roundPendingMs)
        roundPendingMs = 0L
    }

    private fun saveProgress() {
        val exo = player ?: return
        // 还没加载起视频就退出，不要把已有进度清零
        if (exo.playbackState == Player.STATE_IDLE) return
        val episode = episodes.getOrNull(index) ?: return
        val position = exo.currentPosition
        if (position > 0L) WatchLog.setProgress(this, episode.path, position)
        prefs.lastPath = episode.path
        prefs.lastFolder = PlaylistHolder.folder
        prefs.lastTitle = episode.name
        prefs.lastLocal = localMode
    }

    private fun exitNow() {
        handler.removeCallbacks(tickRunnable)
        flushRound()
        saveProgress()
        if (!ended) {
            ended = true
            WatchLog.addPlayed(this, playedMs)
            playedMs = 0L
        }
        finish()
    }

    // ---------------- 遥控器 ----------------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // 选集面板先收掉，再按一次才退出播放
            if (episodeOpen) {
                closeEpisodePanel()
                return true
            }
            // 退出不拦：剩余时间会接着算，孩子换片也占不到便宜
            exitNow()
            return true
        }

        // 结束面板显示时，方向键交给系统做焦点切换
        if (binding.endPanel.visibility == View.VISIBLE) {
            return super.onKeyDown(keyCode, event)
        }

        // 片头片尾设置对话框打开：按键交给对话框处理，不收起菜单、不拦截方向键
        if (marksOpen) return super.onKeyDown(keyCode, event)

        // 菜单键：展开 / 收起底部控制条
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (chromeShown) doHideChrome() else showChrome()
            return true
        }

        // 选集面板展开：左右在剧集卡片间移动，上键收起面板
        if (episodeOpen) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    closeEpisodePanel()
                    binding.btnEpisodes.requestFocus()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                    return super.onKeyDown(keyCode, event)
            }
        }

        // 下键：叫出控制条并落到播放键；上键：从控制条退回只看画面。
        // 菜单收起时，只有下键（或菜单键）能展开，上键不叫出菜单。
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (!chromeShown) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    showChrome()
                    binding.btnPlay.requestFocus()
                }
                return true
            }
            val focus = currentFocus
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                // 焦点在根容器/进度条以外的地方时，明确交给播放键，
                // 不指望系统自己去做焦点搜索（有些电视 ROM 从根容器搜不到）
                if (focus == null || !isInControls(focus)) {
                    binding.btnPlay.requestFocus()
                    return true
                }
            } else {
                if (isInControls(focus)) {
                    // 在控制条里按上：直接收起菜单，回到只看画面
                    doHideChrome()
                    return true
                }
            }
            return super.onKeyDown(keyCode, event)
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!chromeShown) {
                    showChrome()
                    return true
                }
                // 焦点在按钮上时按钮自己会吃掉确认键，走不到这里；
                // 无焦点或焦点在进度条上时，确认键就是播放/暂停
                togglePlay()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                // 选集面板展开：左右在剧集卡片间移动，不做快进退
                if (episodeOpen) return super.onKeyDown(keyCode, event)
                // 底部控制条已展开：左右用于在按钮 / 进度条间选择，不再快进快退
                if (binding.controlsPanel.visibility == View.VISIBLE) {
                    // 焦点还没落到控制条上时，先落到播放键，保证左右能开始选择
                    val f = currentFocus
                    if (f == null || !isInControls(f)) binding.btnPlay.requestFocus()
                    return super.onKeyDown(keyCode, event)
                }
                // 菜单收起：左右 = 快退 / 快进，不叫出控制条
                seekBy(if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -15_000L else 15_000L)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlay()
                showChrome()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                seekBy(-30_000L)
                showChrome()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                seekBy(30_000L)
                showChrome()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ---------------- 生命周期 ----------------

    @UnstableApi
    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tickRunnable)
        val now = SystemClock.elapsedRealtime()
        if (player?.isPlaying == true && !ended) {
            val delta = (now - lastTickAt).coerceIn(0L, 3000L)
            playedMs += delta
            roundPendingMs += delta
        }
        flushRound()
        saveProgress()
        player?.pause()
        // 退出（含切后台）前把当前画面存成上次观看封面，Surface 释放前抓
        captureLastShot()
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        // 暂停过就一直停着：电视切屏保、弹通知、切后台回来都不能自己接着播
        if (!ended && !userPaused) {
            player?.play()
            startTicking()
        }
        // 从设置页回来可能改了模式/时长，标签要跟着变；不自动弹出控制条
        updateLimitLabel()
        updateRemainLabel()
    }

    override fun onDestroy() {
        if (isFinishing) prefs.pausedIntent = false
        fetchJob?.cancel()
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
    }
}