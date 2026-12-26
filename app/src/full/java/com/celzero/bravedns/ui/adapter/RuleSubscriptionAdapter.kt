/*
 * Copyright 2026 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.celzero.bravedns.ui.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.celzero.bravedns.R
import com.celzero.bravedns.databinding.ItemRuleSubscriptionBinding
import com.celzero.bravedns.service.RuleSubscription
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RuleSubscriptionAdapter(
    private val onClick: (RuleSubscription) -> Unit,
    private val onLongClick: (RuleSubscription) -> Unit
) : ListAdapter<RuleSubscription, RuleSubscriptionAdapter.VH>(DIFF) {

    companion object {
        private val DIFF =
            object : DiffUtil.ItemCallback<RuleSubscription>() {
                override fun areItemsTheSame(
                    oldItem: RuleSubscription,
                    newItem: RuleSubscription
                ): Boolean = oldItem.id == newItem.id

                override fun areContentsTheSame(
                    oldItem: RuleSubscription,
                    newItem: RuleSubscription
                ): Boolean =
                    oldItem.name == newItem.name &&
                        oldItem.url == newItem.url &&
                        oldItem.status == newItem.status &&
                        oldItem.ruleCount == newItem.ruleCount &&
                        oldItem.lastSuccessTs == newItem.lastSuccessTs &&
                        oldItem.lastError == newItem.lastError &&
                        oldItem.enabled == newItem.enabled
            }

        private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    }

    inner class VH(val b: ItemRuleSubscriptionBinding) : RecyclerView.ViewHolder(b.root) {
        init {
            b.root.setOnClickListener { adapterPosition.takeIf { it >= 0 }?.let { onClick(getItem(it)) } }
            b.root.setOnLongClickListener {
                adapterPosition.takeIf { it >= 0 }?.let { onLongClick(getItem(it)) }
                true
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b =
            ItemRuleSubscriptionBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val sub = getItem(position)
        val ctx = holder.b.root.context
        holder.b.risName.text = sub.name
        holder.b.risUrl.text = sub.url

        val statusText =
            when (sub.status) {
                RuleSubscription.STATUS_OK ->
                    ctx.getString(R.string.rs_status_ok, sub.ruleCount)
                RuleSubscription.STATUS_ERROR ->
                    ctx.getString(R.string.rs_status_error, sub.lastError)
                RuleSubscription.STATUS_UPDATING -> ctx.getString(R.string.rs_status_updating)
                else -> ctx.getString(R.string.rs_status_idle)
            }
        holder.b.risStatus.text = statusText

        val updated =
            if (sub.lastSuccessTs > 0L) {
                ctx.getString(
                    R.string.rs_last_updated,
                    dateFormat.format(Date(sub.lastSuccessTs))
                )
            } else {
                ctx.getString(R.string.rs_never_updated)
            }
        holder.b.risMeta.text = updated

        val color =
            when (sub.status) {
                RuleSubscription.STATUS_OK ->
                    ContextCompat.getColor(ctx, R.color.accentGood)
                RuleSubscription.STATUS_ERROR ->
                    ContextCompat.getColor(ctx, R.color.accentBad)
                else -> ContextCompat.getColor(ctx, R.color.accentInfo)
            }
        holder.b.risStatus.setTextColor(color)
    }
}
