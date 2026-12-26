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
package com.celzero.bravedns.service

import android.content.Context
import com.celzero.bravedns.util.Logger
import com.celzero.bravedns.util.Logger.LOG_TAG_VPN
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

/**
 * A user configured remote rule list (a "subscription"): an http(s) URL that is fetched
 * periodically, validated, and converted into Universal (everybody) domain BLOCK rules.
 */
data class RuleSubscription(
    val id: String,
    var name: String,
    var url: String,
    var enabled: Boolean = true,
    var status: String = STATUS_IDLE,
    var lastCheckedTs: Long = 0L,
    var lastSuccessTs: Long = 0L,
    var ruleCount: Int = 0,
    var rejectedCount: Int = 0,
    var lastError: String = "",
    var etag: String = "",
    var lastModified: String = ""
) {
    companion object {
        const val STATUS_IDLE = "idle"
        const val STATUS_UPDATING = "updating"
        const val STATUS_OK = "ok"
        const val STATUS_ERROR = "error"
        const val STATUS_DISABLED = "disabled"
    }
}

/**
 * Persists subscriptions in `filesDir/rule_subscriptions/subs.json` and keeps, for every
 * subscription, the list of domains that were last imported under its own id (`<id>.json`).
 * Keeping the per-subscription index is what allows an update to replace exactly the rules
 * that came from that URL (and nothing else) without adding columns to the Room schema.
 */
object RuleSubscriptionStore {
    private const val TAG = "RuleSubscriptionStore"
    private const val DIR_NAME = "rule_subscriptions"
    private const val SUBS_FILE = "subs.json"

    private val gson = Gson()

    private fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, DIR_NAME)
        if (!d.exists()) {
            try {
                d.mkdirs()
            } catch (_: Exception) {
            }
        }
        return d
    }

    private fun subsFile(ctx: Context): File = File(dir(ctx), SUBS_FILE)

    fun domainsFile(ctx: Context, id: String): File = File(dir(ctx), "$id.json")

    @Synchronized
    fun load(ctx: Context): MutableList<RuleSubscription> {
        val f = subsFile(ctx)
        if (!f.exists()) return mutableListOf()
        return try {
            val type = object : TypeToken<MutableList<RuleSubscription>>() {}.type
            val list: MutableList<RuleSubscription>? = gson.fromJson(f.readText(), type)
            list ?: mutableListOf()
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG; load: ${e.message}", e)
            mutableListOf()
        }
    }

    @Synchronized
    fun save(ctx: Context, list: List<RuleSubscription>) {
        try {
            subsFile(ctx).writeText(gson.toJson(list))
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG; save: ${e.message}", e)
        }
    }

    fun find(ctx: Context, id: String): RuleSubscription? = load(ctx).firstOrNull { it.id == id }

    fun upsert(ctx: Context, sub: RuleSubscription) {
        val list = load(ctx)
        val idx = list.indexOfFirst { it.id == sub.id }
        if (idx >= 0) list[idx] = sub else list.add(sub)
        save(ctx, list)
    }

    fun remove(ctx: Context, id: String) {
        val list = load(ctx).filterNot { it.id == id }.toMutableList()
        save(ctx, list)
    }

    fun loadDomains(ctx: Context, id: String): List<String> {
        val f = domainsFile(ctx, id)
        if (!f.exists()) return emptyList()
        return try {
            val type = object : TypeToken<List<String>>() {}.type
            val l: List<String>? = gson.fromJson(f.readText(), type)
            l ?: emptyList()
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG; loadDomains($id): ${e.message}", e)
            emptyList()
        }
    }

    fun saveDomains(ctx: Context, id: String, domains: List<String>) {
        try {
            domainsFile(ctx, id).writeText(gson.toJson(domains))
        } catch (e: Exception) {
            Logger.e(LOG_TAG_VPN, "$TAG; saveDomains($id): ${e.message}", e)
        }
    }

    fun deleteDomains(ctx: Context, id: String) {
        try {
            domainsFile(ctx, id).delete()
        } catch (_: Exception) {
        }
    }
}
