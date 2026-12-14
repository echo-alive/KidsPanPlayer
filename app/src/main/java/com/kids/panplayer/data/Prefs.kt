package com.kids.panplayer.data

import android.content.Context
import android.content.SharedPreferences

/**
 * 全部本地设置。注意：这里存的是百度账号的登录凭据，
 * 只保存在电视本机的 SharedPreferences 里。
 */
class Prefs private constructor(private val sp: SharedPreferences) {

    var mode: Int
        get() = sp.getInt(KEY_MODE, MODE_SINGLE)
        set(value) {
            sp.edit().putInt(KEY_MODE, value).apply()
        }

    /** 单次播放时长（分钟），限时模式生效 */
    var limitMinutes: Int
        get() = sp.getInt(KEY_LIMIT_MIN, 20)
        set(value) {
            sp.edit().putInt(KEY_LIMIT_MIN, value).apply()
        }

    /** 每日累计上限（分钟），0 = 不限 */
    var dailyMinutes: Int
        get() = sp.getInt(KEY_DAILY_MIN, 60)
        set(value) {
            sp.edit().putInt(KEY_DAILY_MIN, value).apply()
        }

    /** 看完后的休息间隔（分钟），0 = 不锁 */
    var cooldownMinutes: Int
        get() = sp.getInt(KEY_COOLDOWN, 15)
        set(value) {
            sp.edit().putInt(KEY_COOLDOWN, value).apply()
        }

    var pin: String
        get() = sp.getString(KEY_PIN, "0000") ?: "0000"
        set(value) {
            sp.edit().putString(KEY_PIN, value).apply()
        }

    /** 动画目录（云盘里绑定的文件夹路径，" / " 表示没绑定） */
    var rootDir: String
        get() = sp.getString(KEY_ROOT, "/") ?: "/"
        set(value) {
            sp.edit().putString(KEY_ROOT, value).apply()
        }

    /** 绑定目录的显示名，首页卡片上用 */
    var panRootName: String
        get() = sp.getString(KEY_PAN_ROOT_NAME, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_PAN_ROOT_NAME, value).apply()
        }

    /** 首页布局：0 影院（大封面）1 磁贴（宫格）2 清单（列表） */
    var homeLayout: Int
        get() = sp.getInt(KEY_HOME_LAYOUT, LAYOUT_CINEMA)
        set(value) {
            sp.edit().putInt(KEY_HOME_LAYOUT, value).apply()
        }

    /** 界面主题：0 暖夜 1 薄荷 2 海洋 3 糖果 */
    var theme: Int
        get() = sp.getInt(KEY_THEME, 0)
        set(value) {
            sp.edit().putInt(KEY_THEME, value).apply()
        }

    // ---- 夸克网盘 ----
    /** 扫码登录后保存下来的整串 Cookie（__pus / __puus 这些） */
    var quarkCookie: String
        get() = sp.getString(KEY_QUARK_COOKIE, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_QUARK_COOKIE, value).apply()
        }

    var quarkName: String
        get() = sp.getString(KEY_QUARK_NAME, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_QUARK_NAME, value).apply()
        }

    fun quarkLogged(): Boolean = quarkCookie.contains("__puus")

    /** 夸克里绑定的动画目录（夸克用 fid 指目录） */
    var quarkRootFid: String
        get() = sp.getString(KEY_QUARK_ROOT, "0") ?: "0"
        set(value) {
            sp.edit().putString(KEY_QUARK_ROOT, value).apply()
        }

    var quarkRootName: String
        get() = sp.getString(KEY_QUARK_ROOT_NAME, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_QUARK_ROOT_NAME, value).apply()
        }

    /** 夸克目录的完整路径（VideoHub/儿童），只是拿来显示的 */
    var quarkRootPath: String
        get() = sp.getString(KEY_QUARK_ROOT_PATH, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_QUARK_ROOT_PATH, value).apply()
        }

    /** 是否绑定到了根目录以外的地方 */
    fun quarkBound(): Boolean = quarkRootFid.isNotBlank() && quarkRootFid != "0"

    /** 退出夸克账号：Cookie 和账号名清掉，绑定的目录也跟着回到根 */
    fun quarkLogout() {
        sp.edit()
            .remove(KEY_QUARK_COOKIE)
            .remove(KEY_QUARK_NAME)
            .putString(KEY_QUARK_ROOT, "0")
            .remove(KEY_QUARK_ROOT_NAME)
            .remove(KEY_QUARK_ROOT_PATH)
            .apply()
    }

    // ---- 首页快捷入口（置顶/收藏的文件夹）----
    // 存法是 "pan|路径|显示名" 或 "local|documentId|显示名"，每行一条

    fun pinEntries(): List<String> =
        (sp.getString(KEY_PINS, "") ?: "").split("\n").filter { it.isNotBlank() }

    fun isPinned(key: String): Boolean = pinEntries().any { it == key }

    /** 加/取消置顶，返回 true 表示现在已经在首页了 */
    fun togglePin(key: String): Boolean {
        val list = pinEntries().toMutableList()
        val had = list.remove(key)
        if (!had) list.add(key)
        sp.edit().putString(KEY_PINS, list.joinToString("\n")).apply()
        return !had
    }

    fun removePin(key: String) {
        val list = pinEntries().toMutableList()
        if (list.remove(key)) sp.edit().putString(KEY_PINS, list.joinToString("\n")).apply()
    }

    /** "pan|/动画/小猪佩奇|小猪佩奇" → 小猪佩奇 */
    fun pinLabel(key: String): String {
        val parts = key.split("|", limit = 3)
        return when {
            parts.size >= 3 && parts[2].isNotBlank() -> parts[2]
            parts.size == 2 -> parts[1].substringAfterLast('/').ifBlank { "文件夹" }
            else -> "文件夹"
        }
    }

    fun pinIsLocal(key: String): Boolean = key.startsWith("local|")

    /** 取出文件夹标识（网盘是路径，本地是 documentId） */
    fun pinTarget(key: String): String = key.split("|", limit = 3).getOrNull(1) ?: ""

    fun makePinKey(local: Boolean, target: String, name: String): String =
        (if (local) "local" else "pan") + "|" + target + "|" + name

    /** 夸克网盘的置顶键：quark|fid|名字 */
    fun makeQuarkPinKey(target: String, name: String): String = "quark|" + target + "|" + name

    fun pinIsQuark(key: String): Boolean = key.startsWith("quark|")

    // ---- 片头 / 片尾（按文件夹记忆，key 里带文件夹路径）----

    /** 片头结束点（毫秒）：一集开场先跳到这个位置，0 = 没设置 */
    fun introMs(folder: String): Long = sp.getLong("intro:$folder", 0L)

    fun setIntroMs(folder: String, ms: Long) {
        sp.edit().putLong("intro:$folder", ms).apply()
    }

    /** 片尾开始点（毫秒，从片头算的绝对位置）：播到这里就算看完，0 = 没设置 */
    fun outroMs(folder: String): Long = sp.getLong("outro:$folder", 0L)

    fun setOutroMs(folder: String, ms: Long) {
        sp.edit().putLong("outro:$folder", ms).apply()
    }

    /** 清掉这个文件夹的片头片尾 */
    fun clearSkipMarks(folder: String) {
        sp.edit().remove("intro:$folder").remove("outro:$folder").apply()
    }

    /** 云盘是否已经绑定了动画目录 */
    fun panBound(): Boolean = rootDir.isNotBlank() && rootDir != "/"

    // ---- 本地 / U 盘 ----
    /** SAF 授权过的目录（tree uri 字符串） */
    var localTreeUri: String
        get() = sp.getString(KEY_LOCAL_URI, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_LOCAL_URI, value).apply()
        }

    /** 给用户看的目录名 */
    var localTreeName: String
        get() = sp.getString(KEY_LOCAL_NAME, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_LOCAL_NAME, value).apply()
        }

    /**
     * 选中目录的 documentId。选择目录时就把它算好存下来，
     * 之后不再依赖从 uri 里反推（不同电视盒子的选择器返回的地址格式差别很大）。
     */
    var localRootDoc: String
        get() = sp.getString(KEY_LOCAL_DOC, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_LOCAL_DOC, value).apply()
        }

    /** 选中的是不是标准的 tree uri（有些盒子的选择器只给 document uri） */
    var localIsTree: Boolean
        get() = sp.getBoolean(KEY_LOCAL_TREE, true)
        set(value) {
            sp.edit().putBoolean(KEY_LOCAL_TREE, value).apply()
        }

    /** 上次看的是本地文件（而不是网盘） */
    /** 上次播的是夸克（夸克和百度的直链、Cookie 完全不同，抓封面要分开） */
    var lastQuark: Boolean
        get() = sp.getBoolean("lastQuark", false)
        set(v) = sp.edit().putBoolean("lastQuark", v).apply()

    var lastLocal: Boolean
        get() = sp.getBoolean(KEY_LAST_LOCAL, false)
        set(value) {
            sp.edit().putBoolean(KEY_LAST_LOCAL, value).apply()
        }

    /**
     * 播放画面用 TextureView（兼容模式）。
     * 有些老盒子用 SurfaceView 时画面会闪，换成 TextureView 就稳了。
     * 默认关（走 SurfaceView，最省电）；画面异常的盒子在家长设置里打开兼容模式。
     */
    /** 封面抓取逻辑改了就把它加一，老缓存（尤其失败标记）会全部作废重来 */
    var coverCacheVer: Int
        get() = sp.getInt("coverCacheVer", 0)
        set(v) = sp.edit().putInt("coverCacheVer", v).apply()

    var playerTexture: Boolean
        get() = sp.getBoolean(KEY_PLAYER_TEXTURE, false)
        set(value) {
            sp.edit().putBoolean(KEY_PLAYER_TEXTURE, value).apply()
        }

    // ---- 登录凭据 ----
    var bduss: String
        get() = sp.getString(KEY_BDUSS, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_BDUSS, value).apply()
        }

    var stoken: String
        get() = sp.getString(KEY_STOKEN, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_STOKEN, value).apply()
        }

    var bdstoken: String
        get() = sp.getString(KEY_BDSTOKEN, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_BDSTOKEN, value).apply()
        }

    /** 登录后拿到的完整 Cookie 串，请求时整组回带 */
    var cookieRaw: String
        get() = sp.getString(KEY_COOKIE_RAW, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_COOKIE_RAW, value).apply()
        }

    var uk: Long
        get() = sp.getLong(KEY_UK, 0L)
        set(value) {
            sp.edit().putLong(KEY_UK, value).apply()
        }

    var userName: String
        get() = sp.getString(KEY_USERNAME, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_USERNAME, value).apply()
        }

    // ---- 上次播放 ----
    var lastPath: String
        get() = sp.getString(KEY_LAST_PATH, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_LAST_PATH, value).apply()
        }

    var lastFolder: String
        get() = sp.getString(KEY_LAST_FOLDER, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_LAST_FOLDER, value).apply()
        }

    var lastTitle: String
        get() = sp.getString(KEY_LAST_TITLE, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_LAST_TITLE, value).apply()
        }

    /**
     * 上次播放时拿到的直链。首页封面要用它去抓一帧当海报，
     * 直链会过期，抓不到就退回落色块，不影响功能。
     */
    /** 用户按下的暂停：页面被系统重建后也要保持停着 */
    var pausedIntent: Boolean
        get() = sp.getBoolean("pausedIntent", false)
        set(v) = sp.edit().putBoolean("pausedIntent", v).apply()

    /** 上次播放的网盘文件 id：首页封面靠它重新换一次直链 */
    var lastFsId: Long
        get() = sp.getLong("lastFsId", 0L)
        set(v) = sp.edit().putLong("lastFsId", v).apply()

    var lastDlink: String
        get() = sp.getString(KEY_LAST_DLINK, "") ?: ""
        set(value) {
            sp.edit().putString(KEY_LAST_DLINK, value).apply()
        }

    fun hasAccount(): Boolean = bduss.isNotBlank()

    /** 恢复初始状态：所有设置、账号、目录、置顶、观看记录一次清空 */
    fun resetAll() {
        sp.edit().clear().apply()
    }

    fun logout() {
        sp.edit()
            .remove(KEY_BDUSS)
            .remove(KEY_STOKEN)
            .remove(KEY_COOKIE_RAW)
            .remove(KEY_BDSTOKEN)
            .remove(KEY_UK)
            .remove(KEY_USERNAME)
            .apply()
    }

    // ---- 通用键值，给 WatchLog 用 ----
    fun getLong(key: String, def: Long): Long = sp.getLong(key, def)
    fun putLong(key: String, value: Long) {
        sp.edit().putLong(key, value).apply()
    }

    fun remove(key: String) {
        sp.edit().remove(key).apply()
    }

    fun allKeys(): List<String> = sp.all.keys.toList()

    companion object {
        const val LAYOUT_CINEMA = 0
        const val LAYOUT_GRID = 1
        const val LAYOUT_LIST = 2

        const val MODE_SINGLE = 0
        const val MODE_TIME = 1

        private const val KEY_MODE = "mode"
        private const val KEY_LIMIT_MIN = "limit_minutes"
        private const val KEY_DAILY_MIN = "daily_minutes"
        private const val KEY_COOLDOWN = "cooldown_minutes"
        private const val KEY_PIN = "pin"
        private const val KEY_ROOT = "root_dir"
        private const val KEY_PAN_ROOT_NAME = "pan_root_name"
        private const val KEY_LOCAL_URI = "local_tree_uri"
        private const val KEY_LOCAL_NAME = "local_tree_name"
        private const val KEY_LOCAL_DOC = "local_root_doc"
        private const val KEY_LOCAL_TREE = "local_is_tree"
        private const val KEY_LAST_LOCAL = "last_local"
        private const val KEY_PLAYER_TEXTURE = "player_texture"
        private const val KEY_BDUSS = "bduss"
        private const val KEY_STOKEN = "stoken"
        private const val KEY_BDSTOKEN = "bdstoken"
        private const val KEY_COOKIE_RAW = "cookie_raw"
        private const val KEY_UK = "uk"
        private const val KEY_USERNAME = "user_name"
        private const val KEY_LAST_PATH = "last_path"
        private const val KEY_LAST_FOLDER = "last_folder"
        private const val KEY_LAST_DLINK = "last_dlink"
        private const val KEY_LAST_TITLE = "last_title"
        private const val KEY_PINS = "pins"
        private const val KEY_QUARK_COOKIE = "quark_cookie"
        private const val KEY_QUARK_NAME = "quark_name"
        private const val KEY_QUARK_ROOT = "quark_root_fid"
        private const val KEY_QUARK_ROOT_NAME = "quark_root_name"
        private const val KEY_QUARK_ROOT_PATH = "quark_root_path"
        private const val KEY_THEME = "theme"
        private const val KEY_HOME_LAYOUT = "home_layout"

        @Volatile
        private var instance: Prefs? = null

        fun get(context: Context): Prefs {
            val cached = instance
            if (cached != null) return cached
            synchronized(Prefs::class.java) {
                val again = instance
                if (again != null) return again
                val sp = context.applicationContext
                    .getSharedPreferences("kids_pan_player", Context.MODE_PRIVATE)
                val created = Prefs(sp)
                instance = created
                return created
            }
        }
    }
}