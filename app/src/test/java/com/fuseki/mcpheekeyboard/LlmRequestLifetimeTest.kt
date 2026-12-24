package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.llm.LlmClient
import com.fuseki.mcpheekeyboard.llm.LlmConfig
import com.fuseki.mcpheekeyboard.llm.LlmResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** An AI request ends with its answer, with Cancel, or with its connection. Time alone never ends it. */
class LlmRequestLifetimeTest {

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    @After
    fun tearDown() = server.close()

    /** `timeoutSeconds` is an entry of older settings files. */
    private fun config(port: Int = server.localPort) = LlmConfig.parseJson(
        """{"endpointUrl":"http://127.0.0.1:$port/v1/chat/completions","model":"m","timeoutSeconds":5}""",
    )

    /** Reads every request completely, then hands its connection to [answer] and closes it. */
    private fun serve(answer: (Socket) -> Unit) {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrElse { return@thread }
                thread(isDaemon = true) {
                    socket.use {
                        val input = DataInputStream(it.getInputStream())
                        val header = StringBuilder()
                        while (!header.endsWith("\r\n\r\n")) header.append(input.readByte().toInt().toChar())
                        val length = Regex("(?i)content-length: (\\d+)").find(header)!!.groupValues[1].toInt()
                        input.readFully(ByteArray(length))
                        answer(it)
                    }
                }
            }
        }
    }

    private fun Socket.send(body: String, bodyHeader: String = "Content-Length: ${body.length}") {
        getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n$bodyHeader\r\n\r\n$body".toByteArray())
        getOutputStream().flush()
    }

    private fun completion(text: String) = """{"model":"m","choices":[{"message":{"content":"$text"}}]}"""

    @Test
    fun aSlowModelIsWaitedFor() = runBlocking {
        serve {
            Thread.sleep(5_500)
            it.send(completion("done"))
        }
        val result = LlmClient.runRawPrompt(config(), "p")
        assertEquals("$result", "done", (result as? LlmResult.Success)?.outputText)
    }

    @Test
    fun cancelEndsTheConnectionAtOnce() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val closedByPhone = CompletableDeferred<Boolean>()
        serve {
            asked.complete(Unit)
            closedByPhone.complete(runCatching { it.getInputStream().read() }.getOrDefault(-1) == -1)
        }
        val request = async(Dispatchers.Default) { LlmClient.runRawPrompt(config(), "p") }
        withTimeout(10_000) { asked.await() }
        withTimeout(2_000) { request.cancelAndJoin() }
        assertTrue(withTimeout(2_000) { closedByPhone.await() })
    }

    @Test
    fun aConnectionThatEndsBeforeTheAnswerIsReportedAsLost() = runBlocking {
        val firstChunk = completion("all but the last chunk")
        serve { it.send("${firstChunk.length.toString(16)}\r\n$firstChunk\r\n", bodyHeader = "Transfer-Encoding: chunked") }
        val result = LlmClient.runRawPrompt(config(), "p") as LlmResult.Error
        assertEquals("$result", "LLM_CONNECTION_LOST", result.code)
        assertTrue(result.userMessage, result.userMessage.startsWith("The connection to 127.0.0.1:${server.localPort} ended after "))
        assertTrue(result.userMessage, result.userMessage.endsWith("Nothing was changed."))
        assertTrue(result.retryable)
    }

    @Test
    fun aServerThatIsNotThereIsReportedAsNothingSent() = runBlocking {
        val port = server.localPort
        server.close()
        val result = LlmClient.runRawPrompt(config(port), "p") as LlmResult.Error
        assertEquals("LLM_NETWORK_ERROR", result.code)
        assertEquals("No connection to 127.0.0.1:$port (ConnectException). Nothing was sent.", result.userMessage)
    }

    /** The screens cannot run here. Without a time limit every place that asks a model must offer to stop it. */
    @Test
    fun everyPlaceThatAsksAModelOffersCancel() {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/fuseki/mcpheekeyboard")
        val asks = Regex("""(\w+Job) = \w*[sS]cope\.launch \{\s+val \w+ = LlmClient\.(\w+)\(""")
        val places = src.walk().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            assertEquals(file.name, asks.findAll(text).count(), Regex("""LlmClient\.(runAction|runRawPrompt|testConnection)\(""").findAll(text).count())
            asks.findAll(text).map { it.groupValues[1] to it.groupValues[2] }
        }.toSet()
        assertEquals(
            setOf("aiJob" to "runAction", "wordChooserAiJob" to "runRawPrompt", "aiTestJob" to "testConnection"),
            places,
        )

        val service = src.resolve("KeyboardService.kt").readText()
        val panel = src.resolve("ui/McpheePanelView.kt").readText()
        for ((job, cancel) in listOf("aiJob" to "onAiCancel", "wordChooserAiJob" to "onCancelContextualSynonyms")) {
            val body = service.substringAfter("override fun $cancel()").substringBefore("\n    }\n")
            assertTrue(cancel, "$job?.cancel()" in body)
            assertTrue(cancel, Regex("""makeMiniBtn\("Cancel"[^\n]*\{ listener\?\.$cancel\(\) }""").containsMatchIn(panel))
        }
        val settings = src.resolve("SettingsActivity.kt").readText()
        assertTrue("aiTestJob?.cancel()" in settings.substringAfter("buttonTestAi.setOnClickListener").substringBefore("LlmClient."))
        assertTrue("""buttonTestAi.text = "Cancel"""" in settings)
    }

    /** With its answer unwanted, its Cancel is gone from the screen too: nothing else would end the request. */
    @Test
    fun aSynonymRequestEndsWhereverItsAnswerIsDropped() {
        val service = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
            .resolve("com/fuseki/mcpheekeyboard/KeyboardService.kt").readText()
        val dropping = service.split("\n    }\n").filter { "wordChooserTarget = null" in it }
        assertTrue("${dropping.size}", dropping.size > 1)
        for (body in dropping) assertTrue(body.takeLast(400), "wordChooserAiJob?.cancel()" in body)
    }

    @Test
    fun aLongAnswerArrivesComplete() = runBlocking {
        val long = "word ".repeat(100_000).trim()
        serve { it.send(completion(long)) }
        val result = LlmClient.runRawPrompt(config(), "p")
        assertEquals("$result".take(200), long.length, (result as? LlmResult.Success)?.outputText?.length)
    }
}
