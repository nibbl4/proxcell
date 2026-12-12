package com.nibbl4.proxcell.net

/**
 * Milliseconds for measuring durations: timeouts, deadlines, "seen in the last 5 minutes".
 *
 * Not the wall clock, which jumps when the user or the network changes the time and would then
 * expire every connection at once or none at all. `nanoTime` rather than `SystemClock` so the
 * classes using it stay testable on the JVM.
 */
fun monotonicMs(): Long = System.nanoTime() / 1_000_000
