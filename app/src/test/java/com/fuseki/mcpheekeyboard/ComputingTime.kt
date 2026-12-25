package com.fuseki.mcpheekeyboard

/**
 * How long this thread computes, for tests with a time limit: unlike the clock it does not go on while other
 * programs have the processor. The Android library that the tests are compiled against lacks these classes.
 */
internal object ComputingTime {
    private val threads: Any = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    private val spent = Class.forName("java.lang.management.ThreadMXBean").getMethod("getCurrentThreadCpuTime")

    fun nanosOf(work: () -> Unit): Long {
        val before = spent.invoke(threads) as Long
        work()
        return spent.invoke(threads) as Long - before
    }

    /** The least of [rounds]: a program on the same core slows down the others. */
    fun leastNanosOf(rounds: Int, work: () -> Unit): Long = (1..rounds).minOf { nanosOf(work) }
}
