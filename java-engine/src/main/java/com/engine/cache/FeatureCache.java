package com.engine.cache;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * FeatureCache - Thread-safe, request-scoped cache for computed feature results.
 *
 * Built on ConcurrentHashMap to guarantee:
 *   1. A feature is computed AT MOST ONCE per request (via computeIfAbsent).
 *   2. Multiple models referencing the same feature read from this cache.
 *   3. Downstream features always see resolved parent results.
 *   4. All operations are lock-free for reads, atomic for writes.
 *
 * Cache Statistics:
 *   Tracks hits, misses, and evictions for observability. Call getStats()
 *   at the end of a request to inspect cache efficiency.
 *
 * Usage in ExecutionEngine / ParallelExecutionEngine:
 *   - Before computing a feature, call computeIfAbsent(featureId, computeFunc).
 *   - If the feature was already computed, the cached result is returned instantly.
 *   - If not, computeFunc runs exactly ONCE, stores the result, and returns it.
 *   - Downstream features call get(parentId) to build their input context.
 */
public class FeatureCache {

    // The core thread-safe store
    private final ConcurrentHashMap<String, Object> store = new ConcurrentHashMap<>();

    // Statistics counters (atomic for thread safety)
    private final AtomicInteger hits   = new AtomicInteger(0);
    private final AtomicInteger misses = new AtomicInteger(0);
    private final AtomicInteger puts   = new AtomicInteger(0);

    // =====================================================================
    // Core Operations
    // =====================================================================

    /**
     * Atomic compute-if-absent: guarantees the compute function runs AT MOST ONCE.
     *
     * If the feature is already cached, returns the cached value (cache hit).
     * If not, executes computeFunc, stores the result, and returns it (cache miss).
     *
     * Thread safety: ConcurrentHashMap.computeIfAbsent is atomic -- if two threads
     * call this simultaneously for the same featureId, only one will execute
     * computeFunc; the other will wait and receive the computed result.
     *
     * @param featureId   The feature to compute or retrieve
     * @param computeFunc Function that produces the result (called at most once)
     * @return The computed or cached result
     */
    public Object computeIfAbsent(String featureId, Function<String, Object> computeFunc) {
        // We use a boolean array to detect hit vs miss inside the lambda
        final boolean[] wasMiss = {false};

        Object result = store.computeIfAbsent(featureId, key -> {
            wasMiss[0] = true;
            misses.incrementAndGet();
            puts.incrementAndGet();
            return computeFunc.apply(key);
        });

        if (!wasMiss[0]) {
            hits.incrementAndGet();
        }

        return result;
    }

    /**
     * Store a computed result explicitly.
     * Called by the execution engine after a successful compute.
     */
    public void put(String featureId, Object value) {
        Object existing = store.putIfAbsent(featureId, value);
        if (existing == null) {
            puts.incrementAndGet();
            misses.incrementAndGet(); // First write = was a miss
        }
        // If existing != null, the feature was already cached -- no-op (compute-once)
    }

    /**
     * Retrieve a cached result. Returns null if not yet computed.
     * Does NOT count as a hit/miss (use computeIfAbsent for tracked lookups).
     */
    public Object get(String featureId) {
        return store.get(featureId);
    }

    /**
     * Retrieve a cached result with hit tracking.
     * Returns null if not yet computed (counted as a miss).
     */
    public Object getTracked(String featureId) {
        Object result = store.get(featureId);
        if (result != null) {
            hits.incrementAndGet();
        } else {
            misses.incrementAndGet();
        }
        return result;
    }

    /**
     * Check if a feature result is already cached.
     */
    public boolean has(String featureId) {
        return store.containsKey(featureId);
    }

    /**
     * Get a read-only snapshot of all cached results.
     */
    public Map<String, Object> getAll() {
        return Collections.unmodifiableMap(new HashMap<>(store));
    }

    /**
     * Retrieve multiple features at once. Missing features are omitted.
     */
    public Map<String, Object> getMultiple(Collection<String> featureIds) {
        Map<String, Object> results = new LinkedHashMap<>();
        for (String fid : featureIds) {
            Object value = store.get(fid);
            if (value != null) {
                results.put(fid, value);
            }
        }
        return results;
    }

    /**
     * Build a context map for a feature by merging the payload with
     * all resolved dependency results from the cache.
     *
     * @param payload      The request-scoped context (user_id, item_id, etc.)
     * @param dependencies The dependency feature IDs whose results should be included
     * @return A merged context map ready for compute function invocation
     */
    public Map<String, Object> buildContext(Map<String, Object> payload, String[] dependencies) {
        Map<String, Object> context = new HashMap<>(payload);
        for (String dep : dependencies) {
            Object depResult = store.get(dep);
            if (depResult != null) {
                context.put(dep, depResult);
            }
        }
        return context;
    }

    // =====================================================================
    // Statistics & Observability
    // =====================================================================

    /**
     * Returns cache statistics as an immutable snapshot.
     */
    public CacheStats getStats() {
        return new CacheStats(
            store.size(),
            hits.get(),
            misses.get(),
            puts.get()
        );
    }

    /**
     * Number of cached entries.
     */
    public int size() {
        return store.size();
    }

    /**
     * Clear the cache and reset statistics (e.g., between requests).
     */
    public void clear() {
        store.clear();
        hits.set(0);
        misses.set(0);
        puts.set(0);
    }

    @Override
    public String toString() {
        return String.format("FeatureCache{entries=%d, hits=%d, misses=%d, keys=%s}",
                store.size(), hits.get(), misses.get(), store.keySet());
    }

    // =====================================================================
    // CacheStats - immutable snapshot of cache performance
    // =====================================================================

    public static class CacheStats {
        private final int entries;
        private final int hits;
        private final int misses;
        private final int puts;

        public CacheStats(int entries, int hits, int misses, int puts) {
            this.entries = entries;
            this.hits    = hits;
            this.misses  = misses;
            this.puts    = puts;
        }

        public int getEntries()  { return entries; }
        public int getHits()     { return hits; }
        public int getMisses()   { return misses; }
        public int getPuts()     { return puts; }

        /**
         * Hit rate as a percentage (0.0 to 100.0).
         * Returns 0.0 if no lookups have been made.
         */
        public double getHitRate() {
            int total = hits + misses;
            return total > 0 ? (hits * 100.0 / total) : 0.0;
        }

        @Override
        public String toString() {
            return String.format(
                "CacheStats{entries=%d, hits=%d, misses=%d, puts=%d, hitRate=%.1f%%}",
                entries, hits, misses, puts, getHitRate());
        }
    }
}
