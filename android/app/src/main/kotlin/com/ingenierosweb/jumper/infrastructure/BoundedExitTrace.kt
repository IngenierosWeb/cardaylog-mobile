package com.ingenierosweb.jumper.infrastructure

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Cancellation is not a captured trace and must not advance the durable exit marker. */
internal object BoundedExitTrace {
    data class Capture(val bytes: ByteArray, val truncated: Boolean)
    fun read(input: InputStream, maxBytes: Int, active: () -> Boolean): Capture? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var remaining = maxBytes
        while (remaining > 0) {
            if (!active()) return null
            val count = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (count < 0) break
            output.write(buffer, 0, count)
            remaining -= count
        }
        if (!active()) return null
        val truncated = remaining == 0 && input.read() >= 0
        if (!active()) return null
        return Capture(output.toByteArray(), truncated)
    }
}
