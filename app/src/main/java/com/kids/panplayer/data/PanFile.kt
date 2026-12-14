package com.kids.panplayer.data

/** 网盘里的一个条目（文件或文件夹） */
data class PanFile(
    val fsId: Long,
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val mtime: Long
)

private val VIDEO_EXT = setOf(
    "mp4", "mkv", "avi", "mov", "m4v", "webm", "ts", "flv",
    "wmv", "rmvb", "rm", "mpg", "mpeg", "3gp", "m3u8"
)

private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "bmp")

/** 文件夹海报约定名（不含扩展名）：放一张同名图就当这个目录的封面 */
private val POSTER_NAMES = setOf("poster", "cover", "folder", "album", "thumb")

fun PanFile.isVideo(): Boolean {
    if (isDir) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    return VIDEO_EXT.contains(ext)
}

fun PanFile.isImage(): Boolean {
    if (isDir) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    return IMAGE_EXT.contains(ext)
}

/** 这张图是不是约定好的目录海报 */
fun PanFile.isPoster(): Boolean {
    if (!isImage()) return false
    val stem = name.substringBeforeLast('.', "").lowercase().trim()
    return stem in POSTER_NAMES
}

fun PanFile.isSubtitle(): Boolean {
    if (isDir) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext == "srt" || ext == "ass" || ext == "ssa" || ext == "vtt"
}

/**
 * 自然排序：第 2 集排在第 10 集前面。
 * 网盘返回的顺序是按名字字典序的，"第10集" 会跑到 "第2集" 前面，所以必须自己排。
 */
fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var si = i
            while (si < a.length && a[si].isDigit()) si++
            var sj = j
            while (sj < b.length && b[sj].isDigit()) sj++
            val na = a.substring(i, si).trimStart('0')
            val nb = b.substring(j, sj).trimStart('0')
            val cmp = if (na.length != nb.length) na.length - nb.length else na.compareTo(nb)
            if (cmp != 0) return cmp
            i = si
            j = sj
        } else {
            val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (cmp != 0) return cmp
            i++
            j++
        }
    }
    return (a.length - i) - (b.length - j)
}