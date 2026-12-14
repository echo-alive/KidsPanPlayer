package com.kids.panplayer.ui

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.kids.panplayer.R
import com.kids.panplayer.data.LocalFiles
import com.kids.panplayer.data.PanFile
import com.kids.panplayer.data.isSubtitle
import com.kids.panplayer.data.isVideo
import com.kids.panplayer.databinding.ItemFileBinding
import com.kids.panplayer.util.Thumb
import com.kids.panplayer.util.ensureFocusable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.formatSize
import com.kids.panplayer.util.roundedCover

/**
 * 文件列表。一行一个条目：左边 16:9 封面 + 名字 + 信息。
 * 本地/U 盘里的视频会用首帧当封面（带磁盘缓存，滑过去就不再解码）；
 * 网盘的条目要逐个取直链，太重，保持图标占位。
 */
class FileAdapter(
    private val items: List<PanFile>,
    private val local: Boolean,
    /** 当前目录海报的缓存键：视频条目没有首帧时，用这张目录海报兜底缩略图 */
    private val dirKey: String? = null,
    private val onClick: (PanFile) -> Unit,
    private val onLongClick: ((PanFile) -> Unit)? = null
) : RecyclerView.Adapter<FileAdapter.Holder>() {

    class Holder(val binding: ItemFileBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemFileBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return Holder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val binding = holder.binding

        val icon = binding.ivIcon
        icon.setImageResource(
            when {
                item.isDir -> R.drawable.ic_folder
                item.isVideo() -> R.drawable.ic_video
                else -> R.drawable.ic_video
            }
        )
        // 文件夹用主题色一眼可辨；视频占位保持淡白，非视频再压暗一档
        val ctx = binding.root.context
        if (item.isDir) {
            val tv = android.util.TypedValue()
            ctx.theme.resolveAttribute(R.attr.kpAccent, tv, true)
            icon.setColorFilter(tv.data)
        } else {
            icon.setColorFilter(0xD9FFFFFF.toInt())
        }
        icon.alpha = if (!item.isDir && !item.isVideo()) 0.4f else 1f
        binding.tvName.text = item.name
        binding.tvMeta.text = when {
            item.isDir -> "文件夹"
            item.isVideo() -> {
                val heavy = heavyHint(item.name)
                val badge = episodeBadge(item.name)
                when {
                    // 4K / HDR / HEVC 这类文件在电视盒子和模拟器上大概率解不出来，提前标出来
                    heavy != null -> "$heavy · 可能放不了"
                    badge != null -> "$badge · ${formatSize(item.size)}"
                    else -> formatSize(item.size)
                }
            }
            item.isSubtitle() -> "字幕 · " + formatSize(item.size)
            local && !item.isVideo() -> formatSize(item.size) + " · 放不了"
            else -> formatSize(item.size)
        }

        bindCover(binding, item)

        // 复用同一个 View 时不要重复挂监听，否则焦点动画会被叠加触发
        if (binding.root.getTag(R.id.tag_focus_hooked) == null) {
            binding.root.setTag(R.id.tag_focus_hooked, true)
            binding.root.focusFx()
        }
        binding.root.setOnClickListener { onClick(item) }
        // 双保险：条目靠代码挂点击，老 ROM 上若漏写 focusable，这里补回来
        binding.root.ensureFocusable()
        // 长按（遥控器按住确认键）：文件夹可以置顶到首页
        binding.root.setOnLongClickListener {
            val handler = onLongClick
            if (handler == null) false else {
                handler(item)
                true
            }
        }
    }

    /** 从文件名里认出高规格文件（4K / HDR / HEVC / 多声道音轨） */
    private fun heavyHint(name: String): String? {
        val n = name.lowercase()
        val has4k = n.contains("2160") || n.contains("4k") || n.contains("uhd")
        val hasHdr = n.contains("hdr") || n.contains("dolby vision") || n.contains("dv")
        val hasHevc = n.contains("hevc") || n.contains("h265") || n.contains("h.265") || n.contains("x265")
        val tags = ArrayList<String>()
        if (has4k) tags.add("4K")
        if (hasHdr) tags.add("HDR")
        if (hasHevc) tags.add("H.265")
        return if (tags.size >= 2) tags.joinToString(" ") else null
    }

    /** 封面位图统一包一层自绘圆角，兼容 5.0 上 outline 裁剪失效的问题 */
    private fun setCover(cover: android.widget.ImageView, bmp: Bitmap?) {
        if (bmp == null) { cover.setImageDrawable(null); return }
        cover.setImageDrawable(cover.context.roundedCover(bmp))
    }

    /** 文件夹用约定海报、本地视频抓首帧；都没有就回退目录海报，再不行留类型图标 */
    private fun bindCover(binding: ItemFileBinding, item: PanFile) {
        val ctx = binding.root.context
        val cover = binding.ivCover
        val icon = binding.ivIcon
        setCover(cover, null)
        cover.tag = item.path

        // 当前目录的海报：视频条目没有首帧时拿它兜底
        val dirPoster: Bitmap? = dirKey?.let { Thumb.peek(it) }

        // 文件夹：海报图（进过这个目录、探测并缓存过）铺满封面位，centerCrop 裁切铺满
        if (item.isDir) {
            val poster = Thumb.peek(Thumb.dirKey(item.path))
            if (poster != null) {
                setCover(cover, poster)
                cover.visibility = android.view.View.VISIBLE
                icon.visibility = android.view.View.GONE
            } else {
                cover.visibility = android.view.View.GONE
                icon.visibility = android.view.View.VISIBLE
            }
            return
        }

        // 网盘视频逐个取直链抓首帧太重：直接用目录海报兜底，没有就图标占位
        if (!local) {
            if (dirPoster != null) {
                setCover(cover, dirPoster)
                cover.visibility = android.view.View.VISIBLE
                icon.visibility = android.view.View.GONE
            } else {
                cover.visibility = android.view.View.GONE
                icon.visibility = android.view.View.VISIBLE
            }
            return
        }

        if (!item.isVideo()) {
            cover.visibility = android.view.View.GONE
            icon.visibility = android.view.View.VISIBLE
            return
        }
        val src = if (item.path.startsWith("/")) {
            Thumb.Source.Local(item.path)
        } else {
            LocalFiles.uriOf(ctx, item.path)?.let { Thumb.Source.Doc(it) }
        }
        if (src == null) {
            applyFallback(cover, icon, dirPoster)
            return
        }
        cover.visibility = android.view.View.VISIBLE
        Thumb.peek(Thumb.keyOf(src))?.let {
            setCover(cover, it)
            icon.visibility = android.view.View.GONE
            return
        }
        Thumb.load(ctx, src) { bmp ->
            if (cover.tag == item.path) {
                when {
                    bmp != null -> {
                        setCover(cover, bmp)
                        cover.visibility = android.view.View.VISIBLE
                        icon.visibility = android.view.View.GONE
                    }
                    dirPoster != null -> {
                        setCover(cover, dirPoster)
                        cover.visibility = android.view.View.VISIBLE
                        icon.visibility = android.view.View.GONE
                    }
                    else -> {
                        cover.visibility = android.view.View.GONE
                        icon.visibility = android.view.View.VISIBLE
                    }
                }
            }
        }
    }

    /** 有目录海报就铺满，没有就退回类型图标 */
    private fun applyFallback(
        cover: android.widget.ImageView,
        icon: android.widget.ImageView,
        poster: Bitmap?
    ) {
        if (poster != null) {
            setCover(cover, poster)
            cover.visibility = android.view.View.VISIBLE
            icon.visibility = android.view.View.GONE
        } else {
            cover.visibility = android.view.View.GONE
            icon.visibility = android.view.View.VISIBLE
        }
    }

    /** 从文件名里抠出「第几集」 */
    private fun episodeBadge(name: String): String? {
        val patterns = listOf(
            Regex("(?i)s\\d{1,2}\\s*e(\\d{1,3})"),
            Regex("(?i)\\be(\\d{1,3})\\b"),
            Regex("第\\s*(\\d{1,3})\\s*[集话話期]"),
            Regex("\\[(\\d{1,3})\\]"),
            Regex("^\\s*(\\d{1,3})")
        )
        for (p in patterns) {
            val g = p.find(name)?.groupValues?.getOrNull(1)
            if (!g.isNullOrBlank()) {
                val n = g.toIntOrNull() ?: continue
                if (n in 1..999) return "第 $n 集"
            }
        }
        return null
    }
}