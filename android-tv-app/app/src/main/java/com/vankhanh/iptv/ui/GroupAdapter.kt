package com.vankhanh.iptv.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.vankhanh.iptv.databinding.ItemGroupBinding

class GroupAdapter(
    private val onSelect: (String) -> Unit
) : RecyclerView.Adapter<GroupAdapter.Holder>() {

    private var groups: List<String> = emptyList()
    private var activeGroup: String = "ALL"

    fun submit(list: List<String>, selected: String) {
        groups = list
        activeGroup = selected
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemGroupBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val grp = groups[position]
        holder.binding.txtGroupChip.text = if (grp == "ALL") "Tất cả" else grp
        holder.binding.txtGroupChip.isSelected = grp == activeGroup
        holder.binding.txtGroupChip.setOnClickListener { onSelect(grp) }
    }

    override fun getItemCount(): Int = groups.size

    class Holder(val binding: ItemGroupBinding) : RecyclerView.ViewHolder(binding.root)
}
