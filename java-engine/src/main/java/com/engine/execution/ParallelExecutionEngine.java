package com.engine.execution;

import com.engine.cache.FeatureCache;
import com.engine.core.FeatureNode;
import com.engine.graph.FeatureGraph;
import com.engine.planner.ExecutionPlanner;
import com.engine.registry.ModelRegistry;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ParallelExecutionEngine - Maximum-concurrency feature execution using
 * CompletableFuture and ExecutorService.
 *
 * KEY DIFFERENCE from the layer-by-layer ExecutionEngine:
 *   Layer-based:    Feature waits for ALL features in its layer to complete.
 *   This engine:    Feature fires INSTANTLY when its own dependencies complete.
 *
 * This yields optimal parallelism -- no unnecessary blocking. A feature
 * deep in the graph can start while other independent branches of the
 * same "layer" are still running.
 *
 * Thread Safety Guarantees:
 *   1. FeatureCache uses ConcurrentHashMap -- lock-free reads, atomic writes.
 *   2. Each feature gets exactly ONE CompletableFuture (wired at plan time).
 *   3. Futures are built on the main thread (topological order) then executed on the pool.
 *   4. Cascade cancellation uses ConcurrentHashMap.newKeySet() for safe concurrent access.
 *
 * Execution Flow:
 *   1. Planner produces execution_layers via Reverse BFS + Kahn's.
 *   2. We iterate layers in order and build a CompletableFuture per feature:
 *        - Root features: CompletableFuture.supplyAsync on the pool.
 *        - Dependent features: allOf(dep futures).thenApplyAsync(compute).
 *   3. All futures are wired before any execution starts (no recursive computeIfAbsent).
 *   4. We wait on the futures of ALL features, then collect per-model results.
 */
public class ParallelExecutionEngine {

    private final FeatureGraph featureGraph;
    private final ModelRegistry modelRegistry;
    private final ExecutionPlanner planner;
    private final int threadPoolSize;

    public ParallelExecutionEngine(FeatureGraph featureGraph,
                                   ModelRegistry modelRegistry,
                                   int threadPoolSize) {
        this.featureGraph = featureGraph;
        this.modelRegistry = modelRegistry;
        this.planner = new ExecutionPlanner(featureGraph, modelRegistry);
        this.threadPoolSize = threadPoolSize;
    }

    /**
     * Execute inference for the given models with maximum parallelism.
     *
     * @param modelIds The models to run
     * @param payload  Request-scoped context data (user_id, item_id, etc.)
     * @return Per-model results with status, features, and errors
     */
    public Map<String, ModelResult> execute(List<String> modelIds, Map<String, Object> payload) {

        long startTime = System.nanoTime();

        // 1. Plan -- build minimal required feature set and layers
        ExecutionPlanner.ExecutionPlan plan = planner.plan(modelIds);
        List<List<String>> layers = plan.getExecutionLayers();
        Map<String, List<String>> adjacencyList = plan.getAdjacencyList();

        System.out.printf("[ParallelEngine] Layers: %s%n", layers);

        // 2. Shared state
        FeatureCache cache = new FeatureCache();
        Set<String> cancelledFeatures = ConcurrentHashMap.newKeySet();
        AtomicInteger completedCount = new AtomicInteger(0);

        // Thread pool
        ExecutorService executor = Executors.newFixedThreadPool(threadPoolSize, r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            t.setName("feature-worker-" + t.threadId());
            return t;
        });

        // 3. Build CompletableFuture graph (single-threaded, topological order)
        //    Because we iterate in layer order, all dependency futures are guaranteed
        //    to exist before we create a dependent future.
        Map<String, CompletableFuture<Object>> futures = new HashMap<>();

        for (List<String> layer : layers) {
            for (String fid : layer) {
                FeatureNode node = featureGraph.getFeature(fid);
                String[] deps = node.getDependencies();

                CompletableFuture<Object> future;

                if (deps.length == 0) {
                    // ====== ROOT FEATURE ======
                    future = CompletableFuture.supplyAsync(() ->
                        computeFeature(fid, node, cache, cancelledFeatures,
                                       adjacencyList, payload, completedCount),
                        executor
                    ).exceptionally(ex -> {
                        handleFailure(fid, ex, cancelledFeatures, adjacencyList);
                        return null;
                    });
                } else {
                    // ====== DEPENDENT FEATURE ======
                    CompletableFuture<?>[] depFutures = new CompletableFuture[deps.length];
                    for (int i = 0; i < deps.length; i++) {
                        depFutures[i] = futures.get(deps[i]);
                        if (depFutures[i] == null) {
                            // Dependency not in graph (should not happen after planning)
                            depFutures[i] = CompletableFuture.completedFuture(null);
                        }
                    }

                    future = CompletableFuture.allOf(depFutures)
                        .thenApplyAsync(ignored ->
                            computeFeature(fid, node, cache, cancelledFeatures,
                                           adjacencyList, payload, completedCount),
                            executor
                        ).exceptionally(ex -> {
                            handleFailure(fid, ex, cancelledFeatures, adjacencyList);
                            return null;
                        });
                }

                futures.put(fid, future);
            }
        }

        // 4. Wait for ALL futures to settle
        try {
            CompletableFuture.allOf(
                futures.values().toArray(new CompletableFuture[0])
            ).get(30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            System.err.println("[ParallelEngine] TIMEOUT -- some features did not complete.");
        } catch (Exception e) {
            // Expected if some branches failed
        }

        executor.shutdown();
        try { executor.awaitTermination(5, TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }

        long elapsedMs = (System.nanoTime() - startTime) / 1_000_000;

        // Print cache statistics
        FeatureCache.CacheStats stats = cache.getStats();
        System.out.printf("[ParallelEngine] Cache stats: %s%n", stats);
        System.out.printf("[ParallelEngine] Completed %d/%d features in %d ms.%n",
                completedCount.get(), plan.getMinimalRequiredSet().size(), elapsedMs);

        // 5. Evaluate each model independently
        return evaluateModels(modelIds, cache);
    }

    /**
     * Execute a single feature's compute function.
     * Checks cancellation and cache before computing.
     */
    private Object computeFeature(String featureId, FeatureNode node,
                                   FeatureCache cache,
                                   Set<String> cancelledFeatures,
                                   Map<String, List<String>> adjacencyList,
                                   Map<String, Object> payload,
                                   AtomicInteger completedCount) {
        // Skip if cancelled
        if (cancelledFeatures.contains(featureId)) {
            System.out.printf("[ParallelEngine] SKIP (cancelled): %s%n", featureId);
            return null;
        }

        // Compute-once guarantee via FeatureCache
        if (cache.has(featureId)) {
            System.out.printf("[ParallelEngine] CACHE HIT: %s (thread: %s)%n",
                    featureId, Thread.currentThread().getName());
            return cache.getTracked(featureId);
        }

        // Check all dependencies have cached results
        for (String dep : node.getDependencies()) {
            if (!cache.has(dep)) {
                System.out.printf("[ParallelEngine] SKIP %s -- dependency '%s' missing.%n",
                        featureId, dep);
                cancelledFeatures.add(featureId);
                node.setState(FeatureNode.State.CANCELLED);
                // Cascade cancel downstream
                cascadeCancel(featureId, cancelledFeatures, adjacencyList);
                return null;
            }
        }

        // Build context: merge payload + resolved dependency results from cache
        Map<String, Object> context = cache.buildContext(payload, node.getDependencies());

        // Execute
        System.out.printf("[ParallelEngine] COMPUTING: %s (thread: %s)%n",
                featureId, Thread.currentThread().getName());

        Object result = node.compute(context);
        cache.put(featureId, result);
        completedCount.incrementAndGet();

        System.out.printf("[ParallelEngine] COMPLETED: %s -> %s (thread: %s)%n",
                featureId, summarizeResult(result), Thread.currentThread().getName());

        return result;
    }

    /**
     * Handle a failed feature: log and cascade cancellation.
     */
    private void handleFailure(String featureId, Throwable ex,
                               Set<String> cancelledFeatures,
                               Map<String, List<String>> adjacencyList) {
        System.err.printf("[ParallelEngine] FAILED: %s -> %s%n",
                featureId, ex.getMessage());
        cascadeCancel(featureId, cancelledFeatures, adjacencyList);
    }

    /**
     * BFS cascade cancellation to all downstream features.
     */
    private void cascadeCancel(String failedId,
                               Set<String> cancelledFeatures,
                               Map<String, List<String>> adjacencyList) {
        Queue<String> queue = new LinkedList<>(
                adjacencyList.getOrDefault(failedId, Collections.emptyList()));
        while (!queue.isEmpty()) {
            String downstream = queue.poll();
            if (cancelledFeatures.add(downstream)) {
                try {
                    featureGraph.getFeature(downstream).setState(FeatureNode.State.CANCELLED);
                } catch (Exception ignored) {}
                System.out.printf("[ParallelEngine] CANCELLED (cascade from %s): %s%n",
                        failedId, downstream);
                queue.addAll(adjacencyList.getOrDefault(downstream, Collections.emptyList()));
            }
        }
    }

    /**
     * Evaluate each model independently. Supports partial failure.
     */
    private Map<String, ModelResult> evaluateModels(List<String> modelIds, FeatureCache cache) {
        Map<String, ModelResult> results = new LinkedHashMap<>();

        for (String modelId : modelIds) {
            List<String> requiredFeatures = modelRegistry.getRequiredFeatures(modelId);

            // Batch-retrieve all features this model needs from the cache
            Map<String, Object> modelFeatures = cache.getMultiple(requiredFeatures);
            List<String> missingDeps = new ArrayList<>();

            for (String fid : requiredFeatures) {
                if (!modelFeatures.containsKey(fid)) {
                    missingDeps.add(fid);
                }
            }

            String status;
            String error = null;
            if (missingDeps.isEmpty()) {
                status = "SUCCESS";
            } else if (!modelFeatures.isEmpty()) {
                status = "PARTIAL_FAILURE";
                error = "Missing dependencies: " + missingDeps;
            } else {
                status = "FAILED";
                error = "All dependencies failed: " + missingDeps;
            }

            results.put(modelId, new ModelResult(modelId, status, modelFeatures, error));
            System.out.printf("[ParallelEngine] Model %s: %s%n", modelId, status);
        }

        return results;
    }

    private String summarizeResult(Object result) {
        if (result instanceof double[]) {
            double[] arr = (double[]) result;
            return String.format("double[%d]{%.3f, ...}", arr.length, arr.length > 0 ? arr[0] : 0);
        }
        String s = String.valueOf(result);
        return s.length() > 60 ? s.substring(0, 57) + "..." : s;
    }

    // =====================================================================
    // Result class
    // =====================================================================

    public static class ModelResult {
        private final String modelId;
        private final String status;
        private final Map<String, Object> features;
        private final String error;

        public ModelResult(String modelId, String status,
                           Map<String, Object> features, String error) {
            this.modelId = modelId;
            this.status = status;
            this.features = features;
            this.error = error;
        }

        public String getModelId()              { return modelId; }
        public String getStatus()                { return status; }
        public Map<String, Object> getFeatures() { return features; }
        public String getError()                 { return error; }

        @Override
        public String toString() {
            return String.format("ModelResult{model='%s', status='%s', features=%s, error=%s}",
                    modelId, status, features.keySet(), error);
        }
    }
}
