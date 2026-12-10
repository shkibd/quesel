package org.quesel.ml

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/**
 * One model cache: values by key, each created at most once and shared by the callers that ask
 * while it is being created. No monitor is held while [create] runs, so a loader that takes the
 * ONNX, stamp or Runtime lock cannot deadlock against this cache; [values] is the teardown read.
 */
internal class ModelCache<T : Any> {
    private val lock = Any()
    private val values = HashMap<String, T>()
    private val loading = HashMap<String, CompletableFuture<Any>>()

    /** The cached value for [key], or the one [create] makes; callers of a key wait for one load. */
    @Suppress("UNCHECKED_CAST")
    fun get(key: String, create: () -> T): T {
        var wait: CompletableFuture<Any>? = null
        var lead: CompletableFuture<Any>? = null
        synchronized(lock) {
            values[key]?.let { return it }
            val pending = loading[key]
            if (pending != null) wait = pending
            else {
                val created = CompletableFuture<Any>()
                loading[key] = created
                lead = created
            }
        }
        wait?.let {
            return try {
                it.get() as T
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
        val mine = checkNotNull(lead) { "no cached load to lead" }
        return try {
            val made = create()
            synchronized(lock) {
                values[key] = made
                loading.remove(key)
            }
            mine.complete(made)
            made
        } catch (t: Throwable) {
            synchronized(lock) { loading.remove(key) }
            mine.completeExceptionally(t)
            throw t
        }
    }

    fun count(): Int = synchronized(lock) { values.size }

    /** The values currently cached; the caller closes them after an unload swap. */
    fun values(): List<T> = synchronized(lock) {
        if (values.isEmpty()) emptyList() else ArrayList(values.values)
    }
}
