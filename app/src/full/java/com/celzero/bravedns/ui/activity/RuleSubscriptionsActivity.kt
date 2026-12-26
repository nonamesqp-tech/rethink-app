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
package com.celzero.bravedns.ui.activity

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.celzero.bravedns.R
import com.celzero.bravedns.databinding.ActivityRuleSubscriptionsBinding
import com.celzero.bravedns.databinding.DialogAddRuleSubscriptionBinding
import com.celzero.bravedns.service.PersistentState
import com.celzero.bravedns.service.RuleSubscription
import com.celzero.bravedns.service.RuleSubscriptionManager
import com.celzero.bravedns.service.RuleSubscriptionStore
import com.celzero.bravedns.ui.BaseActivity
import com.celzero.bravedns.ui.adapter.RuleSubscriptionAdapter
import com.celzero.bravedns.util.Themes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.androidbroadcast.vbpd.viewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manage remote rule-list subscriptions: add a URL, see the last refresh state, refresh now,
 * or remove a source (which also removes the rules it previously imported).
 */
class RuleSubscriptionsActivity : BaseActivity(R.layout.activity_rule_subscriptions) {

    private val b by viewBinding(ActivityRuleSubscriptionsBinding::bind)
    private val persistentState by inject<PersistentState>()

    private lateinit var adapter: RuleSubscriptionAdapter
    private var busy = false
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        theme.applyStyle(Themes.getCurrentTheme(isDarkThemeOn(), persistentState.theme), true)
        super.onCreate(savedInstanceState)

        b.rsToolbar.setNavigationOnClickListener { finish() }
        adapter =
            RuleSubscriptionAdapter(
                onClick = { sub -> showDetails(sub) },
                onLongClick = { sub -> confirmDelete(sub) }
            )
        b.rsList.layoutManager = LinearLayoutManager(this)
        b.rsList.adapter = adapter
        b.rsAddFab.setOnClickListener { showAddDialog() }
        b.rsRefreshAll.setOnClickListener { refreshAll() }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun Context.isDarkThemeOn(): Boolean {
        return resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private fun reload() {
        val subs = RuleSubscriptionStore.load(this)
        adapter.submitList(subs.toList())
        b.rsEmpty.visibility = if (subs.isEmpty()) View.VISIBLE else View.GONE
        val active = subs.count { it.enabled }
        val rules = subs.sumOf { it.ruleCount }
        b.rsSummary.text = getString(R.string.rs_summary, active, subs.size, rules)
    }

    private fun refreshAll() {
        if (busy) return
        busy = true
        toast(getString(R.string.rs_refreshing))
        lifecycleScope.launch {
            val results =
                withContext(Dispatchers.IO) {
                    RuleSubscriptionManager.refreshAll(applicationContext)
                }
            busy = false
            reload()
            val ok = results.count { it.ok }
            val failed = results.count { !it.ok }
            toast(getString(R.string.rs_refresh_done, ok, failed))
        }
    }

    private fun showAddDialog() {
        val db = DialogAddRuleSubscriptionBinding.inflate(layoutInflater)
        db.darHint.text = getString(R.string.rs_format_hint)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rs_add_title)
            .setView(db.root)
            .setNegativeButton(R.string.lbl_cancel, null)
            .setPositiveButton(R.string.rs_add) { _, _ ->
                val url = db.darUrl.text?.toString()?.trim().orEmpty()
                val name = db.darName.text?.toString()?.trim().orEmpty()
                if (!RuleSubscriptionManager.isSupportedUrl(url)) {
                    toast(getString(R.string.rs_invalid_url))
                    return@setPositiveButton
                }
                val sub = RuleSubscriptionManager.add(this, url, name)
                toast(getString(R.string.rs_added))
                reload()
                lifecycleScope.launch {
                    val r =
                        withContext(Dispatchers.IO) {
                            RuleSubscriptionManager.refreshOne(applicationContext, sub)
                        }
                    reload()
                    toast(
                        if (r.ok) getString(R.string.rs_fetch_ok, r.ruleCount)
                        else getString(R.string.rs_fetch_failed, r.message)
                    )
                }
            }
            .show()
    }

    private fun showDetails(sub: RuleSubscription) {
        val status =
            when (sub.status) {
                RuleSubscription.STATUS_OK -> getString(R.string.rs_status_ok, sub.ruleCount)
                RuleSubscription.STATUS_ERROR -> getString(R.string.rs_status_error, sub.lastError)
                RuleSubscription.STATUS_UPDATING -> getString(R.string.rs_status_updating)
                else -> getString(R.string.rs_status_idle)
            }
        val updated =
            if (sub.lastSuccessTs > 0L) dateFormat.format(Date(sub.lastSuccessTs))
            else getString(R.string.rs_never_updated)
        val msg =
            getString(
                R.string.rs_details_msg,
                sub.url,
                status,
                updated,
                sub.rejectedCount
            )
        MaterialAlertDialogBuilder(this)
            .setTitle(sub.name)
            .setMessage(msg)
            .setNeutralButton(R.string.rs_delete) { _, _ -> confirmDelete(sub) }
            .setNegativeButton(R.string.rs_refresh_now) { _, _ -> refreshOne(sub) }
            .setPositiveButton(R.string.rs_close, null)
            .show()
    }

    private fun refreshOne(sub: RuleSubscription) {
        lifecycleScope.launch {
            toast(getString(R.string.rs_refreshing))
            val r =
                withContext(Dispatchers.IO) {
                    RuleSubscriptionManager.refreshOne(
                        applicationContext,
                        RuleSubscriptionStore.find(applicationContext, sub.id) ?: sub
                    )
                }
            reload()
            toast(
                if (r.ok) getString(R.string.rs_fetch_ok, r.ruleCount)
                else getString(R.string.rs_fetch_failed, r.message)
            )
        }
    }

    private fun confirmDelete(sub: RuleSubscription) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rs_delete_title)
            .setMessage(getString(R.string.rs_delete_confirm, sub.name, sub.ruleCount))
            .setNegativeButton(R.string.lbl_cancel, null)
            .setPositiveButton(R.string.rs_delete) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        RuleSubscriptionManager.deleteOne(applicationContext, sub)
                    }
                    reload()
                    toast(getString(R.string.rs_deleted))
                }
            }
            .show()
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
