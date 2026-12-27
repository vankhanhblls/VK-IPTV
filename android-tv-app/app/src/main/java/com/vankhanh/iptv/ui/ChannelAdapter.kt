package com.vankhanh.iptv.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.vankhanh.iptv.databinding.ItemChannelBinding
import com.vankhanh.iptv.model.Channel
import java.util.Locale

class ChannelAdapter(
    private val onSelect: (Channel) -> Unit,
    private val onToggleFavorite: (Channel) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.Holder>() {

    private var items: List<Channel> = emptyList()
    private var activeId: String? = null
    private var favoriteIds: Set<String> = emptySet()

    fun submit(channels: List<Channel>, currentChannelId: String?, favorites: Set<String>) {
        items = channels
        activeId = currentChannelId
        favoriteIds = favorites
        notifyDataSetChanged()
    }

    fun setActive(channelId: String?) {
        activeId = channelId
        notifyDataSetChanged()
    }

    fun setFavorites(favorites: Set<String>) {
        favoriteIds = favorites
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val ch = items[position]
        val isFav = favoriteIds.contains(ch.id)
        holder.binding.txtChno.text = if (isFav) "★ ${ch.chno.ifBlank { "${position + 1}" }}" else ch.chno.ifBlank { "${position + 1}" }
        holder.binding.txtChannelName.text = ch.name
        holder.binding.txtChannelGroup.text = ch.group
        holder.binding.txtChannelBadge.text = when {
            ch.licenseType == "clearkey" -> "CK"
            else -> ch.streamType.uppercase(Locale.ROOT).take(4)
        }

        ImageLoader.loadChannelLogo(
            url = ch.logo,
            fallbackLabel = ch.name,
            imageView = holder.binding.imgChannelLogo,
            fallbackView = holder.binding.txtLogoFallback
        )

        holder.binding.root.isSelected = ch.id == activeId
        holder.binding.root.setOnClickListener { onSelect(ch) }
        holder.binding.root.setOnLongClickListener {
            onToggleFavorite(ch)
            true
        }
        holder.binding.root.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.06f else 1.0f
            v.animate().scaleX(scale).scaleY(scale).setDuration(130).start()
            v.elevation = if (hasFocus) 12f else 0f
        }
    }

    override fun getItemCount(): Int = items.size

    class Holder(val binding: ItemChannelBinding) : RecyclerView.ViewHolder(binding.root)
}
