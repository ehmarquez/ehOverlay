package com.ehmarquez.ehoverlay

import java.util.ArrayDeque

/** Rolling in-memory history, capped to the last [windowMs] (1 hour). */
class TempHistory(private val windowMs: Long = 60 * 60 * 1000L) {
    private val samples = ArrayDeque<TempSample>()

    @Synchronized
    fun add(s: TempSample) {
        samples.addLast(s)
        val cutoff = s.time - windowMs
        while (samples.isNotEmpty() && samples.first().time < cutoff) samples.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<TempSample> = samples.toList()

    @Synchronized
    fun clear() = samples.clear()
}
