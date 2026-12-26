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
import com.celzero.bravedns.database.CustomDomain
import com.celzero.bravedns.service.DomainRulesManager.DomainType
import com.celzero.bravedns.service.DomainRulesManager.Status
import com.celzero.bravedns.util.Constants
import com.celzero.bravedns.util.Logger
import com.celzero.bravedns.util.Logger.LOG_TAG_VPN
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Outcome of one refresh attempt, surfaced in the UI. */
data class RuleRefreshResult(
    val id: String,
    val ok: Boolean,
    val message: String,
    val ruleCount: Int = 0
)

/**
 * Downloads, validates and applies remote rule lists.
 *
 * Formats understood (auto-detected per line): hosts files (`0.0.0.0 ads.example.com`),
 * bare domain-per-line lists, and adblock-style `||ads.example.com^` lines. Comments start
 * with `#` or `!`.
 *
 * Validation is deliberately conservative: a download is only applied when it parses into at
 * least one valid domain, when the rejected/total ratio stays under [MAX_INVALID_RATIO], and
 * when the rule count does not collapse compared to the previous successful import. Any
 * failure leaves the previously imported rules untouched (last-good-wins).
 */
object RuleSubscriptionManager {
    private const val TAG = "RuleSubscriptionMgr"

    private const val CONNECT_TIMEOUT_SEC = 20L
    private const val READ_TIMEOUT_SEC = 90L
    private const val MAX_BODY_BYTES = 48L * 1024L * 1024L
    private const val MAX_RULES_PER_SOURCE = 200_000
    private const val MAX_INVALID_RATIO = 0.5
    private const val SHRINK_GUARD_RATIO = 0.5
    private const val MAX_LINE_LEN = 1024

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .writeTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun newId(): String = UUID.randomUUID().toString()

    /** Refreshes every enabled subscription; returns one result per attempted source. */
    suspend fun refreshAll(ctx: Context): List<RuleRefreshResult> = withContext(Dispatchers.IO) {
        val subs = RuleSubscriptionStore.load(ctx)
        val results = ArrayList<RuleRefreshResult>(subs.size)
        for (s in subs) {
            if (!s.enabled) {
                results.add(RuleRefreshResult(s.id, true, "disabled", s.ruleCount))
                continue
            }
            results.add(refreshOne(ctx, s))
        }
        RuleSubscriptionStore.save(ctx, subs)
        results
    }

    /** Fetches, validates and (on success) applies a single subscription. */
    suspend fun refreshOne(ctx: Context, sub: RuleSubscription): RuleRefreshResult =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            sub.lastCheckedTs = now
            sub.status = RuleSubscription.STATUS_UPDATING
            try {
                val reqBuilder = Request.Builder()
                    .url(sub.url)
                    .header("User-Agent", "RethinkDNS/custom-rules-subscription")
                    .header("Accept", "text/plain, text/*, */*")
                if (sub.etag.isNotEmpty()) reqBuilder.header("If-None-Match", sub.etag)
                if (sub.lastModified.isNotEmpty()) {
                    reqBuilder.header("If-Modified-Since", sub.lastModified)
                }

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 304) {
                        sub.status = RuleSubscription.STATUS_OK
                        sub.lastSuccessTs = now
                        sub.lastError = ""
                        RuleSubscriptionStore.upsert(ctx, sub)
                        return@withContext RuleRefreshResult(
                            sub.id, true, "not modified", sub.ruleCount
                        )
                    }
                    if (!resp.isSuccessful) {
                        return@withContext fail(ctx, sub, "HTTP ${resp.code}")
                    }
                    val body = resp.body?.string() ?: ""
                    if (body.isBlank()) {
                        return@withContext fail(ctx, sub, "empty response")
                    }
                    if (body.length > MAX_BODY_BYTES) {
                        return@withContext fail(ctx, sub, "response too large")
                    }
                    if (looksLikeHtml(body)) {
                        return@withContext fail(ctx, sub, "response is HTML, not a rule list")
                    }

                    val stats = parseDomains(body)
                    if (stats.domains.isEmpty()) {
                        return@withContext fail(ctx, sub, "no valid rules found")
                    }
                    val total = stats.accepted + stats.rejected
                    if (total > 20 && stats.rejected.toDouble() / total > MAX_INVALID_RATIO) {
                        return@withContext fail(
                            ctx, sub, "too many invalid lines (${stats.rejected}/$total)"
                        )
                    }

                    val prev = RuleSubscriptionStore.loadDomains(ctx, sub.id)
                    if (prev.size >= 20 &&
                        stats.domains.size < (prev.size * SHRINK_GUARD_RATIO).toInt()
                    ) {
                        return@withContext fail(
                            ctx,
                            sub,
                            "rule count dropped ${prev.size} -> ${stats.domains.size}, kept previous"
                        )
                    }

                    val applied =
                        try {
                            applyRules(ctx, sub, stats.domains, prev)
                        } catch (e: Exception) {
                            Logger.e(LOG_TAG_VPN, "$TAG; apply failed: ${e.message}", e)
                            return@withContext fail(ctx, sub, "failed to apply: ${e.message}")
                        }

                    sub.ruleCount = stats.domains.size
                    sub.rejectedCount = stats.rejected
                    sub.status = RuleSubscription.STATUS_OK
                    sub.lastSuccessTs = now
                    sub.lastError = ""
                    resp.header("ETag")?.let { sub.etag = it }
                    resp.header("Last-Modified")?.let { sub.lastModified = it }
                    RuleSubscriptionStore.upsert(ctx, sub)
                    Logger.i(
                        LOG_TAG_VPN,
                        "$TAG; refreshed ${sub.url}: ${stats.domains.size} rules (${stats.rejected} rejected, applied=$applied)"
                    )
                    RuleRefreshResult(sub.id, true, "ok", stats.domains.size)
                }
            } catch (e: Exception) {
                fail(ctx, sub, e.message ?: e.javaClass.simpleName)
            }
        }

    private fun fail(ctx: Context, sub: RuleSubscription, msg: String): RuleRefreshResult {
        sub.status = RuleSubscription.STATUS_ERROR
        sub.lastError = msg
        RuleSubscriptionStore.upsert(ctx, sub)
        Logger.w(LOG_TAG_VPN, "$TAG; refresh failed for ${sub.url}: $msg")
        return RuleRefreshResult(sub.id, false, msg, sub.ruleCount)
    }

    private fun looksLikeHtml(body: String): Boolean {
        val head = body.take(2048).lowercase()
        return head.contains("<html") || head.contains("<!doctype html")
    }

    data class ParseStats(val domains: List<String>, val accepted: Int, val rejected: Int)

    private fun extractDomain(rawLine: String): String? {
        var line = rawLine
        val hash = line.indexOf('#')
        if (hash >= 0) line = line.substring(0, hash)
        val bang = line.indexOf('!')
        if (bang >= 0) line = line.substring(0, bang)
        line = line.trim()
        if (line.isEmpty()) return null

        var cand = line
        // hosts format: "<ip> <domain> [aliases...]"
        if (!cand.startsWith("||")) {
            val parts = cand.split(' ', '\t', ',', ';').filter { it.isNotEmpty() }
            if (parts.size >= 2 && isIpLike(parts[0])) {
                cand = parts[1]
            } else if (parts.size == 1) {
                cand = parts[0]
            } else {
                return null
            }
        }

        cand = cand.removePrefix("||")
        cand = cand.substringBefore('^')
        cand = cand.substringBefore('/')
        cand = cand.trim().trimStart('.')
        if (cand.startsWith("*.")) cand = cand.removePrefix("*.")
        cand = cand.trimEnd('.', '|')
        cand = cand.lowercase()
        if (cand.isEmpty()) return null
        return cand
    }

    private fun isIpLike(s: String): Boolean {
        if (s == "::" || s == "::1") return true
        val first = s.firstOrNull() ?: return false
        if (!first.isDigit()) return false
        return s.all { it.isDigit() || it == '.' || it == ':' }
    }

    fun parseDomains(body: String): ParseStats {
        val seen = LinkedHashSet<String>(4096)
        var rejected = 0
        for (line in body.lineSequence()) {
            if (line.length > MAX_LINE_LEN) {
                rejected++
                continue
            }
            if (line.isBlank()) continue
            val d = extractDomain(line) ?: continue
            if (!DomainRulesManager.isValidDomain(d)) {
                rejected++
                continue
            }
            if (seen.size >= MAX_RULES_PER_SOURCE) break
            seen.add(d)
        }
        return ParseStats(seen.toList(), seen.size, rejected)
    }

    private suspend fun applyRules(
        ctx: Context,
        sub: RuleSubscription,
        domains: List<String>,
        previous: List<String>
    ): Int {
        val ts = System.currentTimeMillis()
        val newRules = domains.map { mkRule(it, ts) }
        val oldRules = previous
            .filterNot { domains.contains(it) }
            .map { mkRule(it, ts) }
        DomainRulesManager.bulkUpsertDomains(newRules, oldRules)
        RuleSubscriptionStore.saveDomains(ctx, sub.id, domains)
        return newRules.size
    }

    private fun mkRule(domain: String, ts: Long): CustomDomain {
        return CustomDomain(
            domain,
            Constants.UID_EVERYBODY,
            "",
            DomainType.DOMAIN.id,
            Status.BLOCK.id,
            "",
            "",
            ts,
            Constants.INIT_TIME_MS,
            CustomDomain.getCurrentVersion()
        )
    }

    /** Adds a subscription (persisted), returning the stored object. */
    fun add(ctx: Context, url: String, name: String): RuleSubscription {
        val trimmed = url.trim()
        val sub = RuleSubscription(
            id = newId(),
            name = if (name.isBlank()) hostOf(trimmed) else name.trim(),
            url = trimmed
        )
        RuleSubscriptionStore.upsert(ctx, sub)
        return sub
    }

    fun hostOf(url: String): String {
        return try {
            val u = java.net.URI(url)
            u.host ?: url
        } catch (_: Exception) {
            url
        }
    }

    fun isSupportedUrl(url: String): Boolean {
        val u = url.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) return false
        return try {
            java.net.URI(u).host?.isNotEmpty() == true
        } catch (_: Exception) {
            false
        }
    }

    /** Removes a subscription and every rule that was imported from it. */
    suspend fun deleteOne(ctx: Context, sub: RuleSubscription) = withContext(Dispatchers.IO) {
        val prev = RuleSubscriptionStore.loadDomains(ctx, sub.id)
        if (prev.isNotEmpty()) {
            val ts = System.currentTimeMillis()
            val oldRules = prev.map { mkRule(it, ts) }
            try {
                DomainRulesManager.bulkUpsertDomains(emptyList(), oldRules)
            } catch (e: Exception) {
                Logger.e(LOG_TAG_VPN, "$TAG; delete rules failed: ${e.message}", e)
            }
        }
        RuleSubscriptionStore.deleteDomains(ctx, sub.id)
        RuleSubscriptionStore.remove(ctx, sub.id)
    }
}
