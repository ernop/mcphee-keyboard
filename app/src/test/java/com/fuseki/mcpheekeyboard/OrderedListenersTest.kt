package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.knowledge.OrderedListeners
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** A name imported on one thread and a word saved on another must not leave the engines with the older lists. */
class OrderedListenersTest {
    private val state = AtomicReference("none")
    private val listeners = OrderedListeners(state::get)

    @Test(timeout = 10_000)
    fun aListenerStillAtWorkOnOneChangeIsGivenTheNextAfterIt() {
        val atWork = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val applied = AtomicReference<String>()
        listeners.add {
            if (it == "first") {
                atWork.countDown()
                finish.await()
            }
            applied.set(it)
        }
        fun change(to: String) = thread {
            state.set(to)
            listeners.tell()
        }
        val first = change("first")
        atWork.await()
        val second = change("second")
        while (second.state != Thread.State.BLOCKED) Thread.onSpinWait()
        assertEquals("none", applied.get())
        finish.countDown()
        listOf(first, second).forEach { it.join() }
        assertEquals("second", applied.get())
    }

    @Test
    fun whoeverIsLateToTellTellsTheNewestState() {
        val given = ArrayList<String>()
        listeners.add { given += it }
        state.set("first") // Saved, but its thread has not told anyone yet.
        state.set("second")
        listeners.tell()
        listeners.tell() // The turn of the first one's thread.
        assertEquals(listOf("none", "second", "second"), given)
    }

    @Test
    fun aListenerThatFailsKeepsNoOtherFromTheChange() {
        val given = ArrayList<String>()
        listeners.add { check(it == "none") }
        listeners.add { given += it }
        state.set("first")
        listeners.tell()
        assertEquals(listOf("none", "first"), given)
    }
}
