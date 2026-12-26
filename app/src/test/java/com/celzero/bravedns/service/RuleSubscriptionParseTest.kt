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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM checks for the rule-subscription parser and URL helpers. */
class RuleSubscriptionParseTest {

    @Test
    fun hostsFormatIsUnderstood() {
        val body = """
            # comment line
            127.0.0.1 ads.example.com
            0.0.0.0\t tracker.test
            0.0.0.0 dbl.example.org alias.example.org
        """.trimIndent()
        val s = RuleSubscriptionManager.parseDomains(body)
        assertEquals(3, s.domains.size)
        assertTrue(s.domains.contains("ads.example.com"))
        assertTrue(s.domains.contains("tracker.test"))
        assertTrue(s.domains.contains("dbl.example.org"))
        assertEquals(0, s.rejected)
    }

    @Test
    fun adblockStyleIsUnderstood() {
        val s = RuleSubscriptionManager.parseDomains("||ads.foo.com^\n||banner.bar.net^")
        assertEquals(listOf("ads.foo.com", "banner.bar.net"), s.domains)
    }

    @Test
    fun plainDomainListAndDedup() {
        val s = RuleSubscriptionManager.parseDomains(
            "a.com\nA.com\n  b.example.org.  \n#x\n!y\n"
        )
        assertEquals(listOf("a.com", "b.example.org"), s.domains)
    }

    @Test
    fun invalidLinesAreRejectedNotApplied() {
        val s = RuleSubscriptionManager.parseDomains("http://x/y\ntrailing_slash.com/x\n@@||ok.com^")
        assertEquals(0, s.domains.size)
        assertTrue(s.rejected >= 2)
    }

    @Test
    fun wildcardPrefixIsStripped() {
        val s = RuleSubscriptionManager.parseDomains("*.tracker.example.com")
        assertEquals(listOf("tracker.example.com"), s.domains)
    }

    @Test
    fun blankBodyYieldsNothing() {
        val s = RuleSubscriptionManager.parseDomains("   \n\n")
        assertEquals(0, s.domains.size)
        assertEquals(0, s.rejected)
    }

    @Test
    fun urlSupportCheck() {
        assertTrue(RuleSubscriptionManager.isSupportedUrl("https://example.com/list.txt"))
        assertTrue(RuleSubscriptionManager.isSupportedUrl(" http://192.168.0.15:8799/test-hosts.txt "))
        assertFalse(RuleSubscriptionManager.isSupportedUrl("ftp://example.com/x"))
        assertFalse(RuleSubscriptionManager.isSupportedUrl("example.com/list.txt"))
    }

    @Test
    fun hostExtraction() {
        assertEquals("example.com", RuleSubscriptionManager.hostOf("https://example.com/a/b.txt"))
        assertEquals("192.168.0.15", RuleSubscriptionManager.hostOf("http://192.168.0.15:8799/x"))
    }
}
