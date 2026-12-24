package com.alirezaiyan.vokab.server.shared

import java.util.concurrent.Executors

/**
 * Runs [action] for every item, [parallelism] at a time and started in order; returns when all are
 * done. For batches that mostly wait on a slow service. [action] handles its own failures.
 */
fun <T> Iterable<T>.forEachConcurrently(parallelism: Int, action: (T) -> Unit) {
    // close() waits for every submitted task
    Executors.newFixedThreadPool(parallelism, Thread.ofVirtual().factory()).use { pool ->
        forEach { item -> pool.execute { action(item) } }
    }
}
