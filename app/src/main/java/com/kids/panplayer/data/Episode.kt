package com.kids.panplayer.data

/** 一集动画 */
data class Episode(
    val fsId: Long,
    val path: String,
    val name: String,
    val size: Long
) {
    val title: String
        get() = if (name.contains('.')) name.substringBeforeLast('.') else name
}

fun PanFile.toEpisode(): Episode = Episode(fsId, path, name, size)

/**
 * 当前播放列表。BrowseActivity 选好后放进来，PlayerActivity 直接取，
 * 免得每次进播放页都要重新请求一次网盘列表。
 */
object PlaylistHolder {
    var folder: String = "/"
    var episodes: MutableList<Episode> = mutableListOf()
    var startIndex: Int = 0

    /** true 表示这批来自本地/U 盘，播放时直接吃 content:// 地址，不去找网盘取流 */
    var local: Boolean = false

    /** true 表示这批来自夸克网盘（取流走 Quark.playUrl） */
    var quark: Boolean = false

    fun set(
        folder: String,
        list: List<Episode>,
        startIndex: Int,
        local: Boolean = false,
        quark: Boolean = false
    ) {
        this.folder = folder
        this.episodes = list.toMutableList()
        this.startIndex = startIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        this.local = local
        this.quark = quark
    }

    fun clear() {
        episodes = mutableListOf()
        startIndex = 0
        local = false
        quark = false
    }
}