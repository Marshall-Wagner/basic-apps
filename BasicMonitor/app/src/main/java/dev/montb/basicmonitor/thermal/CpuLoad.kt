package dev.montb.basicmonitor.thermal

import android.os.Process
import java.util.concurrent.atomic.AtomicLong

/**
 * Keeps every CPU core busy with [threads] threads, counting the work done, until [stop].
 *
 * Each step mixes four integer chains (xorshift) and two floating-point chains, so it keeps several
 * of the core's units busy at once: closer to the heat of real heavy work than one simple loop.
 * The work counted is this app's own unit; the speed it gives only means something against
 * another run of this same loop (see ThermalModel).
 */
class CpuLoad(private val threads: Int) {

    private val done = AtomicLong()
    @Volatile private var running = false
    // Written once per batch so the compiler can't decide the loop's results are unused.
    @Volatile private var sink = 0L

    /** Loop steps done so far, all threads together. */
    val work: Long get() = done.get()

    fun start() {
        if (running) return
        running = true
        repeat(threads) { n ->
            Thread({ spin(n + 1L) }, "thermal-load-$n").apply { isDaemon = true; start() }
        }
    }

    /** Threads finish their current batch (about a millisecond) and end. */
    fun stop() {
        running = false
    }

    private fun spin(seed: Long) {
        // A notch below normal priority so the screen stays responsive, but well above
        // "background", which Android would move to its slow cores and so measure the wrong thing.
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_LESS_FAVORABLE) }
        var a = seed
        var b = seed + 0x9E3779B9L
        var c = seed * 31 + 7
        var d = seed * 131 + 11
        var x = 1.0 + seed / 100.0
        var y = 0.5
        while (running) {
            repeat(BATCH) {
                a = a xor (a shl 13); a = a xor (a ushr 7); a = a xor (a shl 17)
                b = b xor (b shl 13); b = b xor (b ushr 7); b = b xor (b shl 17)
                c = c xor (c shl 13); c = c xor (c ushr 7); c = c xor (c shl 17)
                d = d xor (d shl 13); d = d xor (d ushr 7); d = d xor (d shl 17)
                // Both settle near a fixed value (1.0 and 0.5), so they never overflow or go denormal.
                x = x * 0.999999 + 0.000001
                y = y * 1.000001 - 0.0000005
            }
            done.addAndGet(BATCH.toLong())
            sink = a xor b xor c xor d xor x.toRawBits() xor y.toRawBits()
        }
    }

    private companion object {
        const val BATCH = 200_000
    }
}
