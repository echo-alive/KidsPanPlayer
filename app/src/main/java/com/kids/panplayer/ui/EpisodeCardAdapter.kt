package com.kids.panplayer.ui

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.kids.panplayer.R
import com.kids.panplayer.data.Episode
import com.kids.panplayer.databinding.ItemEpisodeCardBinding
import com.kids.panplayer.util.dp
import com.kids.panplayer.util.ensureFocusable
import com.kids.panplayer.util.focusFx
import com.kids.panplayer.util.roundedCover

/**
 * 播放器选集横向卡片条。
 * 封面统一用当前目录海报兜底（网盘/夸克拿不到单集首帧，逐个提首帧在电视上会卡）；
 * 没有海报就退化成类型图标。
 */
class EpisodeCardAdapter(
    private val items: List<Episode>,
    private val currentIndex: Int,
    private val dirPoster: Bitmap?,
    private val onClick: (Int) -> Unit
) : RecyclerView.Adapter<EpisodeCardAdapter.Holder>() {

    class Holder(val binding: ItemEpisodeCardBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemEpisodeCardBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        // 横向条里卡片固定宽，避免被拉满整行
        val lp = binding.root.layoutParams
        lp.width = parent.context.dp(200)
        binding.root.layoutParams = lp
        return Holder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val ep = items[position]
        val binding = holder.binding

        binding.tvName.text = ep.title
        binding.tvMeta.visibility = View.GONE
        binding.tvBadge.text = "第 ${position + 1} 集"
        binding.tvBadge.visibility = View.VISIBLE

        val isCurrent = position == currentIndex
        binding.ivPlay.visibility = if (isCurrent) View.VISIBLE else View.GONE
        // 当前集常驻主题色描边高亮，其余用普通行背景
        binding.root.setBackgroundResource(
            if (isCurrent) R.drawable.bg_episode_current else R.drawable.bg_row
        )

        if (dirPoster != null) {
            binding.ivCover.setImageDrawable(binding.ivCover.context.roundedCover(dirPoster))
            binding.ivCover.visibility = View.VISIBLE
            binding.ivIcon.visibility = View.GONE
        } else {
            binding.ivCover.visibility = View.GONE
            binding.ivIcon.visibility = View.VISIBLE
        }

        binding.root.setTag(R.id.tag_focus_hooked, true)
        binding.root.focusFx()
        binding.root.setOnClickListener { onClick(holder.bindingAdapterPosition) }
        binding.root.ensureFocusable()
    }
}
