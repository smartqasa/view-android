package com.smartqasa.view.assist

import android.media.MediaDataSource
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CompletableDeferred

/** One producer on Dispatchers.IO. Android's decoder may seek back into earlier bytes. */
internal class ReplySource : MediaDataSource() {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var bytes = ByteArray(0)
    private var available = 0
    private var size = -1L
    private var closed = false
    val ready = CompletableDeferred<Unit>()

    fun receive(input: InputStream, length: Long) {
        // Keep the same strict upper bound for declared and chunked replies.
        check(length in -1L until LIMIT && length != 0L)
        val chunk = ByteArray(16 * 1024)
        lock.withLock {
            check(!closed)
            // Advertise a stream until EOF. A final size makes Android seek to
            // the tail to read tags before it plays even the first MP3 frame.
            bytes = ByteArray(if (length < 0) chunk.size else length.toInt())
        }
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            lock.withLock {
                check(!closed && n > 0)
                val end = available + n
                check(end < LIMIT && (length < 0 || end <= length))
                if (end > bytes.size) bytes = bytes.copyOf(bytes.size * 2)
                chunk.copyInto(bytes, available, 0, n)
                available = end
                changed.signalAll()
            }
            if (available == n) ready.complete(Unit)
        }
        lock.withLock {
            check(available > 0 && (length < 0 || length == available.toLong()))
            size = available.toLong()
            changed.signalAll()
        }
    }

    override fun getSize() = lock.withLock { size }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= LIMIT) return -1
        lock.withLock {
            while (!closed && position >= available) {
                if (this.size >= 0 && position >= this.size) return -1
                changed.await()
            }
            if (closed) throw IOException("Reply closed")
            val start = position.toInt()
            val count = minOf(size, available - start)
            bytes.copyInto(buffer, offset, start, start + count)
            return count
        }
    }

    override fun close() {
        lock.withLock {
            closed = true
            changed.signalAll()
        }
    }

    private companion object {
        const val LIMIT = 8L * 1024 * 1024
    }
}
