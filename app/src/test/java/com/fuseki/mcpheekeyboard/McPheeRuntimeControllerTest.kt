package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.OrderedListeners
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
import org.w3c.dom.Element
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.xml.parsers.DocumentBuilderFactory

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
                onBuilt = {},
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

    /** A word saved, or a contact read, in the seconds in which the checker still loads. */
    @Test
    fun aChangeMadeWhileTheEngineLoadsIsInTheReadyEngine() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val words = CopyOnWriteArrayList(listOf("saved before"))
        val listeners = OrderedListeners { words.toList() }
        val loading = CompletableDeferred<Unit>()
        val loaded = CompletableDeferred<Unit>()
        try {
            lateinit var controller: RuntimeInitController<String, AtomicReference<List<String>>>
            val listener = { known: List<String> -> controller.builtEngineOrNull()?.set(known) ?: Unit }
            fun save(word: String) {
                words += word
                listeners.tell()
            }
            controller = RuntimeInitController(
                scope = scope,
                createAndInit = {
                    loading.complete(Unit)
                    loaded.await()
                    AtomicReference(emptyList<String>()) to McPheeInitInfo(version = "1")
                },
                onBuilt = {
                    listeners.add(listener)
                    save("just before ready")
                },
                initDurationOf = { 0L },
                closeEngine = {},
                onErrorLog = {},
            )
            controller.ensureStarted("standard")
            withTimeout(2_000L) { loading.await() }
            save("while loading")
            loaded.complete(Unit)
            withTimeout(2_000L) { controller.state.first { it.status == McPheeRuntimeHolder.Status.READY } }
            save("when ready")
            assertEquals(
                listOf("saved before", "while loading", "just before ready", "when ready"),
                controller.engineOrNull()?.get(),
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun anEngineThatCannotBeCompletedIsClosedAndReported() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val closedIds = CopyOnWriteArrayList<Int>()
        val logged = CompletableDeferred<Throwable>()
        try {
            val controller = RuntimeInitController<String, FakeEngine>(
                scope = scope,
                createAndInit = { FakeEngine(1) to McPheeInitInfo(version = "1") },
                onBuilt = { throw IllegalStateException("no words") },
                initDurationOf = { it.initMs },
                closeEngine = { closedIds.add(it.id) },
                onErrorLog = { logged.complete(it) },
            )
            controller.ensureStarted("standard")
            withTimeout(2_000L) { logged.await() }
            assertEquals(McPheeRuntimeHolder.Status.ERROR, controller.state.value.status)
            assertEquals(listOf(1), closedIds.toList())
            assertNull(controller.builtEngineOrNull())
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
                onBuilt = {},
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
            withTimeout(2_000L) {
                scope.coroutineContext[kotlinx.coroutines.Job]?.children?.toList()?.forEach { it.join() }
            }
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
        val releaseFirst = CountDownLatch(1)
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
                        try {
                            releaseFirst.await(2, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                        }
                        firstThrew.complete(Unit)
                        throw RuntimeException("stale failure")
                    } else {
                        FakeEngine(2) to McPheeInitInfo(version = "ok")
                    }
                },
                onBuilt = {},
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

            releaseFirst.countDown()
            withTimeout(2_000L) { firstThrew.await() }
            withTimeout(2_000L) {
                scope.coroutineContext[kotlinx.coroutines.Job]?.children?.toList()?.forEach { it.join() }
            }
            assertEquals(McPheeRuntimeHolder.Status.READY, controller.state.value.status)
            assertEquals(2, controller.engineOrNull()?.id)
            assertEquals(0, loggedErrors.get())
        } finally {
            releaseFirst.countDown()
            scope.cancel()
        }
    }

    @Test
    fun backupRulesExcludeAllPrivateStorageIncludingClipboardImages() {
        val mainDir = listOf(
            File("src/main"),
            File("app/src/main"),
        ).first { it.isDirectory }
        val resXmlDir = File(mainDir, "res/xml")
        val manifestText = File(mainDir, "AndroidManifest.xml").readText()
        assertTrue(
            "AndroidManifest.xml must disable allowBackup",
            manifestText.contains("""android:allowBackup="false""""),
        )

        val requiredExcludes = setOf(
            "root" to ".",
            "device_root" to ".",
            "file" to ".",
            "device_file" to ".",
            "database" to ".",
            "device_database" to ".",
            "sharedpref" to ".",
            "device_sharedpref" to ".",
            "external" to ".",
        )

        fun parseExcludes(parent: Element): Set<Pair<String, String>> {
            val nodes = parent.getElementsByTagName("exclude")
            val out = LinkedHashSet<Pair<String, String>>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                out.add(el.getAttribute("domain") to el.getAttribute("path"))
            }
            return out
        }

        val dbf = DocumentBuilderFactory.newInstance()
        val backupDoc = dbf.newDocumentBuilder().parse(File(resXmlDir, "backup_rules.xml"))
        val backupExcludes = parseExcludes(backupDoc.documentElement)
        for (req in requiredExcludes) {
            assertTrue("backup_rules.xml missing exclude $req", req in backupExcludes)
        }

        val extractionDoc = dbf.newDocumentBuilder().parse(File(resXmlDir, "data_extraction_rules.xml"))
        for (section in listOf("cloud-backup", "device-transfer")) {
            val sectionEl = extractionDoc.getElementsByTagName(section).item(0) as Element
            val sectionExcludes = parseExcludes(sectionEl)
            for (req in requiredExcludes) {
                assertTrue("data_extraction_rules.xml <$section> missing exclude $req", req in sectionExcludes)
            }
        }
    }
}
