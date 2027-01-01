/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.ui.settings

import com.nasphoto.tv.data.MediaCache
import com.nasphoto.tv.data.SettingsStore
import com.nasphoto.tv.data.fn.FnOsProbeResult
import com.nasphoto.tv.data.fn.FnOsStats
import com.nasphoto.tv.data.fn.FnOsTwoFactorChallenge
import com.nasphoto.tv.data.mediaIdentityKey
import com.nasphoto.tv.data.model.NasAccount
import com.nasphoto.tv.data.model.NasConnection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SettingsProbeTest {
    private val store = SettingsStore
    private val connection = NasConnection(
        host = "nas.invalid",
        accounts = listOf(NasAccount("a", "one"), NasAccount("b", "two")),
        activeAccountId = "a",
    )
    private val challenge = FnOsProbeResult(false, twoFactor = FnOsTwoFactorChallenge())
    private val success = FnOsProbeResult(true, latencyMs = 42, stats = FnOsStats(12, 3))
    private val sessions = ArrayDeque<NasTestSession>()
    private var closed = 0
    private val feedback = SettingsFeedback { sessions.removeFirst() }
    private val actions = SettingsActions(store, feedback) {}

    @Before
    fun prepare() {
        store.reset()
        store.updateNas { connection }
    }

    @After
    fun cleanup() {
        feedback.release()
        MediaCache.clear()
        store.reset()
    }

    /** 模拟关闭后仍有迟到回调，测试不依赖网络或计时器。 */
    private fun enqueue(
        verify: suspend (String) -> Unit = {},
        stat: suspend () -> FnOsStats = { FnOsStats(5, 1) },
        test: suspend () -> FnOsProbeResult,
    ) {
        sessions.addLast(NasTestSession(store.nas, test, verify, stat, { true }, { closed++ }))
    }

    @Test
    fun oldSuccessDoesNotClearNewBusyStateAfterSwitchingBack() = runBlocking {
        val old = CompletableDeferred<FnOsProbeResult>()
        enqueue { old.await() }
        val first = launch(start = CoroutineStart.UNDISPATCHED) { feedback.runNasTest(store) }
        feedback.runNasTest(store) // 重复确认不会创建会话
        actions.switchAccount("b")
        assertFalse(feedback.nasTesting)
        assertEquals(1, closed)
        actions.switchAccount("a")
        val fresh = CompletableDeferred<FnOsProbeResult>()
        enqueue { fresh.await() }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { feedback.runNasTest(store) }
        old.complete(success)
        first.join()
        assertTrue(feedback.nasTesting)
        assertNull(feedback.nasTestDetail)
        assertFalse(store.nas.connected)
        fresh.complete(success.copy(latencyMs = 18))
        second.join()
        assertEquals(18, store.nasLatencyMs)
        assertEquals(2, closed)
    }

    @Test
    fun lateFailureAndChallengeCannotReplaceAnotherAccountsResult() = runBlocking {
        for (result in listOf(FnOsProbeResult(false, error = "旧错误"), challenge)) {
            val late = CompletableDeferred<FnOsProbeResult>()
            enqueue { late.await() }
            val first = launch(start = CoroutineStart.UNDISPATCHED) { feedback.runNasTest(store) }
            actions.cycleAccount()
            enqueue { success }
            feedback.runNasTest(store)
            late.complete(result)
            first.join()
            assertTrue(store.nas.connected)
            assertEquals(42, store.nasLatencyMs)
            assertEquals(true, feedback.nasTestOk)
            assertNull(feedback.nasTestError)
            assertNull(feedback.twoFactor)
        }
    }

    @Test
    fun externalCredentialChangeRejectsProbeEvenWithoutUiInvalidation() = runBlocking {
        enqueue {
            store.updateActiveAccount { it.copy(password = "changed") }
            success
        }
        feedback.runNasTest(store)
        assertNull(feedback.nasTestOk)
        assertNull(store.nasLatencyMs)
        assertEquals(1, closed)
    }

    @Test
    fun canceledCodeDoesNotFetchStatsOrDismissNewChallenge() = runBlocking {
        val accepted = CompletableDeferred<Unit>()
        enqueue(verify = { accepted.await() }, stat = { error("已取消，不能继续读取") }) { challenge }
        feedback.runNasTest(store)
        val first = launch(start = CoroutineStart.UNDISPATCHED) { feedback.submitTwoFactor(store, "123456") }
        feedback.cancelTwoFactor()
        assertEquals(1, closed)
        assertFalse(feedback.twoFactorBusy)
        enqueue { challenge }
        feedback.runNasTest(store)
        accepted.complete(Unit)
        first.join()
        assertNotNull(feedback.twoFactor)
        assertNull(feedback.twoFactorError)
        assertNull(feedback.nasTestOk)
    }

    @Test
    fun lateStatsAfterCodeVerificationCannotConnectAnotherAccount() = runBlocking {
        val stats = CompletableDeferred<FnOsStats>()
        enqueue(stat = { stats.await() }) { challenge }
        feedback.runNasTest(store)
        val first = launch(start = CoroutineStart.UNDISPATCHED) { feedback.submitTwoFactor(store, "123456") }
        actions.switchAccount("b")
        stats.complete(FnOsStats(500, 100))
        first.join()
        assertFalse(store.nas.connected)
        assertNull(feedback.nasTestDetail)
        assertNull(feedback.twoFactor)
        assertEquals(1, closed)
    }

    @Test
    fun wrongCodeCanRetryUntilScreenIsClosed() = runBlocking {
        enqueue(verify = { if (it == "000000") error("动态码错误") }) { challenge }
        feedback.runNasTest(store)
        feedback.submitTwoFactor(store, "000000")
        assertEquals("动态码错误", feedback.twoFactorError)
        assertEquals(0, closed)
        feedback.submitTwoFactor(store, "123456")
        assertEquals(true, feedback.nasTestOk)
        assertTrue(store.nas.connected)
        assertNull(feedback.twoFactorError)
        assertEquals(1, closed)
        enqueue { feedback.release(); challenge }
        feedback.runNasTest(store)
        assertNull(feedback.twoFactor)
        assertEquals(2, closed)
    }

    @Test
    fun panelsReadOnlyMediaOwnedByTheCurrentConnection() {
        MediaCache.update(
            emptyList(), emptyList(), emptyList(), 20, 12,
            ownerAccountId = "a", ownerIdentityKey = connection.mediaIdentityKey(),
        )
        assertEquals(20, store.currentMediaCache()?.photoCount)
        actions.switchAccount("b")
        assertNull(store.currentMediaCache())
        actions.switchAccount("a")
        actions.setPassword("changed")
        assertNull(store.currentMediaCache())
    }
}
