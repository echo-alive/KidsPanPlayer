package com.kids.panplayer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.kids.panplayer.databinding.ItemPinBinding
import com.kids.panplayer.util.ensureFocusable
import com.kids.panplayer.util.focusFx

/**
 * 首页「快捷入口」里的一排置顶文件夹。
 * 点一下直接进到那个文件夹；长按可以取消置顶（遥控器长按确认键）。
 */
class PinAdapter(
    private val items: List<String>,
    private val label: (String) -> String,
    private val onClick: (String) -> Unit,
    private val onLongClick: (String) -> Unit
) : RecyclerView.Adapter<PinAdapter.Holder>() {

    class Holder(val binding: ItemPinBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemPinBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        binding.root.focusFx()
        return Holder(binding)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val key = items[position]
        holder.binding.tvPinName.text = label(key)
        holder.binding.root.setOnClickListener { onClick(key) }
        holder.binding.root.ensureFocusable()
        holder.binding.root.setOnLongClickListener {
            onLongClick(key)
            true
        }
    }
}
