package com.phairplay.airplay

import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Single-client slot for the AirPlay RTSP listener.
 *
 * A sender that closes its control connection and immediately reconnects used to
 * race its own worker's teardown: the accept loop saw the old socket (peer-closed,
 * so `isClosed` is still false) and answered 503 before the worker reached
 * `finally`. Claiming under one lock lets the new connection wait out that
 * teardown instead of failing.
 */
internal class ClientSlotGate(private val graceMs: Long = 250L) {

    private val lock = ReentrantLock()
    private val released = lock.newCondition()

    @Volatile
    var owner: Socket? = null
        private set

    private var worker: Thread? = null

    /** Takes the slot for [socket]; false only when a genuinely live session still owns it. */
    fun claim(socket: Socket): Boolean {
        lock.lock()
        try {
            var remainingNanos = TimeUnit.MILLISECONDS.toNanos(graceMs)
            while (true) {
                val current = owner
                if (current == null || current.isClosed) {
                    owner = socket
                    return true
                }
                if (worker?.isAlive == false) {
                    owner = null
                    worker = null
                    continue
                }
                if (remainingNanos <= 0L) return false
                remainingNanos = released.awaitNanos(remainingNanos)
            }
        } finally {
            lock.unlock()
        }
    }

    fun bindWorker(worker: Thread) {
        lock.lock()
        try {
            this.worker = worker
        } finally {
            lock.unlock()
        }
    }

    /** Releases the slot only if [socket] still owns it, waking any waiter. */
    fun release(socket: Socket) {
        lock.lock()
        try {
            if (owner === socket) {
                owner = null
                worker = null
            }
            released.signalAll()
        } finally {
            lock.unlock()
        }
    }

    /** Clears the slot (stop) and returns the socket that owned it, if any. */
    fun clear(): Socket? {
        lock.lock()
        try {
            val previous = owner
            owner = null
            worker = null
            released.signalAll()
            return previous
        } finally {
            lock.unlock()
        }
    }
}
