package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McPheeInitInfo
import com.fuseki.mcpheekeyboard.mcphee.McPheeRuntimeHolder
import com.fuseki.mcpheekeyboard.mcphee.RuntimeInitController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class McPheeRuntimeControllerTest {

    private data class FakeEngine(val id: Int, val initMs: Long = 10L)

    @Test
    fun setupExceptionPublishesErrorStateInsteadOfEscapingUncaught() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val logged = CompletableDeferred<Throwable>()
        try {
            val controller = RuntimeInitController<String, FakeEngine>(
                scope = scope,
                createAndInit = { throw IllegalStateException("prefs unavailable in locked storage") },
                initDurationOf = { it.initMs },
                closeEngine = {},
                onErrorLog = { err -> logged.complete(err) },
            )
            controller.ensureStarted("standard")
            withTimeout(2_000L) { logged.await() }
            val state = withTimeout(2_000L) {
                controller.state.first { it.status == McPheeRuntimeHolder.Status.ERROR }
            }
            assertEquals("MCPHEE_INIT_FAILED", state.errorCode)
            assertTrue(state.errorMessage.orEmpty().contains("prefs unavailable"))
            assertNull(controller.engineOrNull())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun overlappingRetryDiscardsAndClosesObsoleteCompletion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CountDownLatch(1)
        val firstClosed = CompletableDeferred<Unit>()
        val closedIds = CopyOnWriteArrayList<Int>()
        val callCount = AtomicInteger(0)

        try {
            val controller = RuntimeInitController<String, FakeEngine>(
                scope = scope,
                createAndInit = {
                    val attempt = callCount.incrementAndGet()
                    if (attempt == 1) {
                        firstEntered.complete(Unit)
                        // Simulate non-cancellable blocking init work finishing after retry() already succeeded.
                        releaseFirst.await(2, TimeUnit.SECONDS)
                        FakeEngine(1) to McPheeInitInfo(version = "old")
                    } else {
                        FakeEngine(2) to McPheeInitInfo(version = "new")
                    }
                },
                initDurationOf = { it.initMs },
                closeEngine = { eng ->
                    closedIds.add(eng.id)
                    if (eng.id == 1) firstClosed.complete(Unit)
                },
                onErrorLog = {},
            )

            controller.ensureStarted("standard")
            withTimeout(2_000L) { firstEntered.await() }

            // Retry while attempt 1 is still in progress: attempt 2 must become READY first.
            controller.retry("standard")
            val ready = withTimeout(2_000L) {
                controller.state.first { it.status == McPheeRuntimeHolder.Status.READY }
            }
            assertEquals("new", ready.info?.version)
            assertEquals(2, controller.engineOrNull()?.id)

            // Release obsolete attempt 1: its stale engine must be closed and never replace engine 2.
            releaseFirst.countDown()
            withTimeout(2_000L) { firstClosed.await() }
            assertEquals(2, controller.engineOrNull()?.id)
            assertEquals("new", controller.state.value.info?.version)
            assertTrue(1 in closedIds)
        } finally {
            releaseFirst.countDown()
            scope.cancel()
        }
    }

    @Test
    fun overlappingRetryIgnoresObsoleteFailureAfterNewerReady() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val firstThrew = CompletableDeferred<Unit>()
        val callCount = AtomicInteger(0)
        val loggedErrors = AtomicInteger(0)

        try {
            val controller = RuntimeInitController<String, FakeEngine>(
                scope = scope,
                createAndInit = {
                    val attempt = callCount.incrementAndGet()
                    if (attempt == 1) {
                        firstEntered.complete(Unit)
                        while (!releaseFirst.isCompleted) {
                            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L)
                        }
                        firstThrew.complete(Unit)
                        throw RuntimeException("stale failure")
                    } else {
                        FakeEngine(2) to McPheeInitInfo(version = "ok")
                    }
                },
                initDurationOf = { it.initMs },
                closeEngine = {},
                onErrorLog = { loggedErrors.incrementAndGet() },
            )

            controller.ensureStarted("standard")
            withTimeout(2_000L) { firstEntered.await() }
            controller.retry("standard")

            val ready = withTimeout(2_000L) {
                controller.state.first { it.status == McPheeRuntimeHolder.Status.READY }
            }
            assertEquals("ok", ready.info?.version)

            releaseFirst.complete(Unit)
            withTimeout(2_000L) { firstThrew.await() }
            // Wait until the cancelled attempt's coroutine finishes its catch block cleanly by scheduling a follow-up check.
            val settle = CompletableDeferred<Unit>()
            scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.join() }
            settle.complete(Unit)
            assertEquals(McPheeRuntimeHolder.Status.READY, controller.state.value.status)
            assertEquals(2, controller.engineOrNull()?.id)
            assertEquals(0, loggedErrors.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backupRulesExcludeSharedPrefsAndDeviceProtectedStorage() {
        val resXmlDir = listOf(
            File("src/main/res/xml"),
            File("app/src/main/res/xml"),
        ).first { it.isDirectory }

        val backupRules = File(resXmlDir, "backup_rules.xml").readText()
        val dataExtraction = File(resXmlDir, "data_extraction_rules.xml").readText()

        for (required in listOf(
            """domain="database" path="." """,
            """domain="device_database" path="." """,
            """domain="sharedpref" path="." """,
            """domain="device_sharedpref" path="." """,
            """domain="file" path="settings.json" """,
        ).map { it.trim() }) {
            assertTrue("backup_rules.xml missing $required", backupRules.contains(required))
            assertTrue("data_extraction_rules.xml missing $required", dataExtraction.contains(required))
        }
    }
}
