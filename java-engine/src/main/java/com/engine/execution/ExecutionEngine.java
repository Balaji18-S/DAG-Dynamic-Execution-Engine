package com.engine.execution;

import com.engine.cache.FeatureCache;
import com.engine.core.FeatureNode;
import com.engine.graph.FeatureGraph;
import com.engine.planner.ExecutionPlanner;
import com.engine.registry.ModelRegistry;

import java.util.*;
import java.util.concurrent.*;

/**
 * ExecutionEngine - Drives layer-by-layer parallel feature computation.
 *
 * Uses an ExecutorService thread pool to execute all features within a
 * single layer concurrently via invokeAll(). Layers execute sequentially
 * to respect dependency ordering.
 *
 * FeatureCache Integration:
 *   - cache.has()          : Skip already-computed features (compute-once)
 *   - cache.buildContext() : Merge payload + resolved dependency results
 *   - cache.put()          : Store result via putIfAbsent (thread-safe, no duplicates)
 *   - cache.getStats()     : Report hit/miss statistics after execution
 *
 * Guarantees:
 *   - Each feature is computed at most ONCE (via FeatureCache + ConcurrentHashMap)
 *   - All features in a layer run in parallel
 *   - Failed features cascade CANCELLED to downstream nodes
 *   - Partial results are returned even if some branches fail
 */
public class ExecutionEngine {

    private final FeatureGraph featureGraph;
    private final ModelRegistry modelRegistry;
    private final ExecutionPlanner planner;
    private final int threadPoolSize;

    public ExecutionEngine(FeatureGraph featureGraph,
                           ModelRegistry modelRegistry,
                           int threadPoolSize) {
        this.featureGraph = featureGraph;
        this.modelRegistry = modelRegistry;
        this.planner = new ExecutionPlanner(featureGraph, modelRegistry);
        this.threadPoolSize = threadPoolSize;
    }

    /**
     * Execute inference for the given models.
     * Returns a map of {modelId -> ModelResult} with per-model status and features.
     */
    public Map<String, ModelResult> execute(List<String> modelIds, Map<String, Object> payload) {
        long startTime = System.nanoTime();

        // 1. Plan
        ExecutionPlanner.ExecutionPlan plan = planner.plan(modelIds);
        List<List<String>> layers = plan.getExecutionLayers();
        Map<String, List<String>> adjacencyList = plan.getAdjacencyList();

        // 2. Execute layer by layer
        FeatureCache cache = new FeatureCache();
        Set<String> failedFeatures = ConcurrentHashMap.newKeySet();
        Set<String> cancelledFeatures = ConcurrentHashMap.newKeySet();

        ExecutorService executor = Executors.newFixedThreadPool(threadPoolSize);

        try {
            for (int layerIdx = 0; layerIdx < layers.size(); layerIdx++) {
                List<String> layer = layers.get(layerIdx);

                // Filter out cancelled features
                List<String> ready = new ArrayList<>();
                for (String fid : layer) {
                    if (cancelledFeatures.contains(fid)) {
                        System.out.printf("[Engine] Layer %d | SKIP (cancelled): %s%n", layerIdx, fid);
                    } else if (cache.has(fid)) {
                        // Already computed by a prior layer or shared dependency -- skip
                        System.out.printf("[Engine] Layer %d | CACHE HIT: %s%n", layerIdx, fid);
                    } else {
                        ready.add(fid);
                    }
                }

                if (ready.isEmpty()) {
                    System.out.printf("[Engine] Layer %d | All features resolved or skipped.%n", layerIdx);
                    continue;
                }

                System.out.printf("[Engine] Layer %d | Launching %d feature(s): %s%n",
                        layerIdx, ready.size(), ready);

                // Build callable tasks for this layer
                List<Callable<FeatureResult>> tasks = new ArrayList<>();
                for (String fid : ready) {
                    tasks.add(() -> executeFeature(fid, cache, payload));
                }

                // Execute all tasks in parallel and wait for completion
                List<Future<FeatureResult>> futures = executor.invokeAll(tasks);

                // Process results
                for (int i = 0; i < futures.size(); i++) {
                    String fid = ready.get(i);
                    try {
                        FeatureResult result = futures.get(i).get();
                        if (result.success) {
                            System.out.printf("[Engine] Layer %d | COMPLETED: %s%n", layerIdx, fid);
                        } else {
                            failedFeatures.add(fid);
                            System.out.printf("[Engine] Layer %d | FAILED: %s -> %s%n",
                                    layerIdx, fid, result.error);
                            cascadeCancel(fid, adjacencyList, cancelledFeatures);
                        }
                    } catch (ExecutionException e) {
                        failedFeatures.add(fid);
                        System.out.printf("[Engine] Layer %d | EXCEPTION: %s -> %s%n",
                                layerIdx, fid, e.getCause().getMessage());
                        cascadeCancel(fid, adjacencyList, cancelledFeatures);
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Execution interrupted", e);
        } finally {
            executor.shutdown();
        }

        long elapsedMs = (System.nanoTime() - startTime) / 1_000_000;

        // Print cache statistics
        FeatureCache.CacheStats stats = cache.getStats();
        System.out.printf("[Engine] Cache stats: %s%n", stats);
        System.out.printf("[Engine] Total elapsed: %d ms%n", elapsedMs);

        // 3. Evaluate each model independently
        return evaluateModels(modelIds, cache);
    }

    /**
     * Execute a single feature.
     * Uses cache.buildContext() to resolve dependencies, cache.put() to store result.
     */
    private FeatureResult executeFeature(String featureId, FeatureCache cache,
                                         Map<String, Object> payload) {
        // Double-check: skip if already computed (race condition guard)
        if (cache.has(featureId)) {
            System.out.printf("[Engine] COMPUTE-ONCE: %s already cached, skipping.%n", featureId);
            return new FeatureResult(true, cache.get(featureId), null);
        }

        FeatureNode node = featureGraph.getFeature(featureId);

        try {
            // Use cache.buildContext to merge payload + resolved dependency results
            Map<String, Object> context = cache.buildContext(payload, node.getDependencies());

            Object result = node.compute(context);

            // putIfAbsent: if two threads computed this simultaneously, first-write wins
            cache.put(featureId, result);

            return new FeatureResult(true, result, null);

        } catch (Exception e) {
            node.setState(FeatureNode.State.FAILED);
            return new FeatureResult(false, null, e.getMessage());
        }
    }

    /**
     * BFS cascade cancellation from a failed feature to all downstream nodes.
     */
    private void cascadeCancel(String failedId,
                               Map<String, List<String>> adjacencyList,
                               Set<String> cancelledFeatures) {
        Queue<String> queue = new LinkedList<>(
                adjacencyList.getOrDefault(failedId, Collections.emptyList()));
        while (!queue.isEmpty()) {
            String fid = queue.poll();
            if (cancelledFeatures.add(fid)) {
                FeatureNode node = featureGraph.getFeature(fid);
                node.setState(FeatureNode.State.CANCELLED);
                System.out.printf("[Engine] CANCELLED (cascade from %s): %s%n", failedId, fid);
                queue.addAll(adjacencyList.getOrDefault(fid, Collections.emptyList()));
            }
        }
    }

    /**
     * Evaluate each model using cached features. Supports partial failure.
     */
    private Map<String, ModelResult> evaluateModels(List<String> modelIds, FeatureCache cache) {
        Map<String, ModelResult> results = new LinkedHashMap<>();

        for (String modelId : modelIds) {
            List<String> requiredFeatures = modelRegistry.getRequiredFeatures(modelId);

            // Batch-retrieve all features this model needs from the cache
            Map<String, Object> modelFeatures = cache.getMultiple(requiredFeatures);
            List<String> failedDeps = new ArrayList<>();

            for (String fid : requiredFeatures) {
                if (!modelFeatures.containsKey(fid)) {
                    failedDeps.add(fid);
                }
            }

            String status;
            String error = null;
            if (failedDeps.isEmpty()) {
                status = "SUCCESS";
            } else if (!modelFeatures.isEmpty()) {
                status = "PARTIAL_FAILURE";
                error = "Failed dependencies: " + failedDeps;
            } else {
                status = "FAILED";
                error = "All dependencies failed: " + failedDeps;
            }

            results.put(modelId, new ModelResult(modelId, status, modelFeatures, error));
            System.out.printf("[Engine] Model %s: %s%n", modelId, status);
        }

        return results;
    }

    // ---- Inner classes ----

    private static class FeatureResult {
        final boolean success;
        final Object value;
        final String error;

        FeatureResult(boolean success, Object value, String error) {
            this.success = success;
            this.value = value;
            this.error = error;
        }
    }

    /**
     * Per-model result returned after execution.
     */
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

        public String getModelId()               { return modelId; }
        public String getStatus()                 { return status; }
        public Map<String, Object> getFeatures()  { return features; }
        public String getError()                  { return error; }

        @Override
        public String toString() {
            return String.format("ModelResult{model='%s', status='%s', features=%s, error=%s}",
                    modelId, status, features.keySet(), error);
        }
    }
}
