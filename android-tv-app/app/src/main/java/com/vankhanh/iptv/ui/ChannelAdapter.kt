package com.vankhanh.iptv.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.vankhanh.iptv.databinding.ItemChannelBinding
import com.vankhanh.iptv.model.Channel

class ChannelAdapter(
    private val onSelect: (Channel) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.Holder>() {

    private var items: List<Channel> = emptyList()
    private var activeId: String? = null

    fun submit(channels: List<Channel>, currentChannelId: String?) {
        items = channels
        activeId = currentChannelId
        notifyDataSetChanged()
    }

    fun setActive(channelId: String?) {
        activeId = channelId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val ch = items[position]
        holder.binding.txtChno.text = ch.chno.ifBlank { "${position + 1}" }
        holder.binding.txtChannelName.text = ch.name
        holder.binding.txtChannelGroup.text = ch.group
        holder.binding.txtChannelBadge.text = when {
            ch.licenseType == "clearkey" -> "CK"
            else -> ch.streamType.uppercase().take(4)
        }
        holder.binding.root.isSelected = ch.id == activeId
        holder.binding.root.setOnClickListener { onSelect(ch) }
    }

    override fun getItemCount(): Int = items.size

    class Holder(val binding: ItemChannelBinding) : RecyclerView.ViewHolder(binding.root)
}
