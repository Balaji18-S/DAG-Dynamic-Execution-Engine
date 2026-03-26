package com.engine.execution;

import com.engine.cache.FeatureCache;
import com.engine.core.FeatureNode;
import com.engine.graph.FeatureGraph;
import com.engine.observability.ObservableFeatureExecutor;
import com.engine.planner.ExecutionPlanner;
import com.engine.registry.ModelRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.*;

/**
 * InstrumentedExecutionEngine — Drop-in replacement for ExecutionEngine with
 * full Micrometer + OpenTelemetry observability.
 *
 * Changes from the base ExecutionEngine:
 *  1. Planning phase wrapped in engine.planning.duration Timer.
 *  2. Each feature execution wrapped in ObservableFeatureExecutor for:
 *       - feature.cache.access counter (hit|miss)
 *       - feature.compute.duration timer
 *       - OTel child span with Span Links (DAG fan-in)
 *  3. Root OTel span "execute_models" wraps the entire request.
 *  4. ExecutorService bound to Micrometer for:
 *       - executor.active.threads
 *       - executor.queue.size
 *       - executor.completed.tasks
 *
 * All other execution semantics (layer-by-layer, cascade cancel, etc.) are
 * identical to the original ExecutionEngine.
 */
public class InstrumentedExecutionEngine {

    private static final Logger log = LoggerFactory.getLogger(InstrumentedExecutionEngine.class);

    private final FeatureGraph featureGraph;
    private final ModelRegistry modelRegistry;
    private final ExecutionPlanner planner;
    private final int threadPoolSize;
    private final ObservableFeatureExecutor observableExecutor;
    private final MeterRegistry metricsRegistry;

    public InstrumentedExecutionEngine(FeatureGraph featureGraph,
                                       ModelRegistry modelRegistry,
                                       int threadPoolSize,
                                       ObservableFeatureExecutor observableExecutor,
                                       MeterRegistry metricsRegistry) {
        this.featureGraph        = featureGraph;
        this.modelRegistry       = modelRegistry;
        this.planner             = new ExecutionPlanner(featureGraph, modelRegistry);
        this.threadPoolSize      = threadPoolSize;
        this.observableExecutor  = observableExecutor;
        this.metricsRegistry     = metricsRegistry;
    }

    // -------------------------------------------------------------------------
    // Main entry point
    // -------------------------------------------------------------------------

    /**
     * Execute inference for the given model IDs with full telemetry.
     *
     * @param modelIds  Models to evaluate (e.g. ["M1_similarity_ranker"])
     * @param payload   Request-level context (user_id, item_id, etc.)
     * @return          Per-model results with status and resolved features
     */
    public Map<String, ExecutionEngine.ModelResult> execute(List<String> modelIds,
                                                            Map<String, Object> payload) {
        // Clear span registry so DAG links start fresh each request
        observableExecutor.resetSpanRegistry();

        // ── Root OTel Span: "execute_models" ──────────────────────────────
        Span rootSpan = observableExecutor.startRootSpan(modelIds);

        try (Scope rootScope = rootSpan.makeCurrent()) {
            long startNs = System.nanoTime();

            // ── Phase 1+2: Plan with timing ────────────────────────────────
            ExecutionPlanner.ExecutionPlan plan;
            try {
                plan = observableExecutor.recordPlanning(() -> planner.plan(modelIds));
            } catch (Exception e) {
                // Planning failure is fatal — no features can run
                log.error("[InstrumentedEngine] Planning failed for models {}", modelIds, e);
                rootSpan.recordException(e);
                throw new RuntimeException("Planning failed", e);
            }

            List<List<String>> layers          = plan.getExecutionLayers();
            Map<String, List<String>> adjList  = plan.getAdjacencyList();

            // ── Worker pool (bound to Micrometer) ─────────────────────────
            ExecutorService rawPool     = Executors.newFixedThreadPool(threadPoolSize);
            ExecutorService workerPool  = metricsRegistry != null
                    ? io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics
                            .monitor(metricsRegistry, rawPool, "feature_worker_pool")
                    : rawPool;

            FeatureCache cache              = new FeatureCache();
            Set<String> failedFeatures      = ConcurrentHashMap.newKeySet();
            Set<String> cancelledFeatures   = ConcurrentHashMap.newKeySet();

            try {
                for (int layerIdx = 0; layerIdx < layers.size(); layerIdx++) {
                    List<String> layer = layers.get(layerIdx);

                    // Filter cancelled / already-cached features
                    List<String> ready = new ArrayList<>();
                    for (String fid : layer) {
                        if (cancelledFeatures.contains(fid)) {
                            log.info("[InstrumentedEngine] Layer {} | SKIP (cancelled): {}", layerIdx, fid);
                        } else if (cache.has(fid)) {
                            log.info("[InstrumentedEngine] Layer {} | CACHE HIT: {}", layerIdx, fid);
                            recordCacheHit(fid);
                        } else {
                            ready.add(fid);
                        }
                    }

                    if (ready.isEmpty()) continue;

                    log.info("[InstrumentedEngine] Layer {} | Launching {} feature(s): {}",
                            layerIdx, ready.size(), ready);

                    final int finalLayerIdx = layerIdx;

                    // Build observable tasks
                    List<Callable<FeatureResult>> tasks = new ArrayList<>();
                    for (String fid : ready) {
                        FeatureNode node          = featureGraph.getFeature(fid);
                        List<String> deps         = Arrays.asList(node.getDependencies());
                        tasks.add(() -> executeObservable(fid, finalLayerIdx, deps, cache, payload, rootSpan));
                    }

                    // Parallel execution — wait for entire layer to finish
                    List<Future<FeatureResult>> futures = workerPool.invokeAll(tasks);

                    // Process layer results
                    for (int i = 0; i < futures.size(); i++) {
                        String fid = ready.get(i);
                        try {
                            FeatureResult result = futures.get(i).get();
                            if (!result.success) {
                                failedFeatures.add(fid);
                                cascadeCancel(fid, adjList, cancelledFeatures);
                            }
                        } catch (ExecutionException e) {
                            failedFeatures.add(fid);
                            log.error("[InstrumentedEngine] Layer {} | EXCEPTION in {}: {}",
                                    layerIdx, fid, e.getCause().getMessage());
                            cascadeCancel(fid, adjList, cancelledFeatures);
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Execution interrupted", e);
            } finally {
                workerPool.shutdown();
            }

            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000;
            FeatureCache.CacheStats stats = cache.getStats();
            log.info("[InstrumentedEngine] Done. Elapsed={}ms cache={}", elapsedMs, stats);

            // Tag root span with summary attributes
            rootSpan.setAttribute("engine.elapsed_ms", elapsedMs);
            rootSpan.setAttribute("engine.cache_hits",  (long) stats.getHits());
            rootSpan.setAttribute("engine.cache_misses", (long) stats.getMisses());

            return evaluateModels(modelIds, cache);

        } finally {
            rootSpan.end(); // Always close the root span
        }
    }

    // -------------------------------------------------------------------------
    // Observable feature execution
    // -------------------------------------------------------------------------

    private FeatureResult executeObservable(String featureId,
                                            int layer,
                                            List<String> dependencies,
                                            FeatureCache cache,
                                            Map<String, Object> payload,
                                            Span parentSpan) {
        // Double-check cache (race-condition guard)
        if (cache.has(featureId)) {
            recordCacheHit(featureId);
            return new FeatureResult(true, cache.get(featureId), null);
        }

        FeatureNode node = featureGraph.getFeature(featureId);

        try {
            Object result = observableExecutor.executeFeature(
                    featureId,
                    false,          // not in cache (we checked above)
                    layer,
                    dependencies,
                    parentSpan,
                    () -> {
                        // Resolve deps and call the feature's compute function
                        Map<String, Object> context = cache.buildContext(payload, node.getDependencies());
                        Object computedResult       = node.compute(context);

                        // Store in shared cache immediately after compute
                        cache.put(featureId, computedResult);
                        return computedResult;
                    }
            );
            return new FeatureResult(true, result, null);

        } catch (Exception e) {
            node.setState(FeatureNode.State.FAILED);
            return new FeatureResult(false, null, e.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /** Record a cache hit on the pre-execution cache check (not via ObservableExecutor). */
    private void recordCacheHit(String featureId) {
        if (metricsRegistry != null) {
            metricsRegistry.counter(
                    "feature.cache.access",
                    "feature_id", featureId,
                    "result", "hit"
            ).increment();
        }
    }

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
                log.warn("[InstrumentedEngine] CANCELLED (cascade from {}): {}", failedId, fid);
                queue.addAll(adjacencyList.getOrDefault(fid, Collections.emptyList()));
            }
        }
    }

    private Map<String, ExecutionEngine.ModelResult> evaluateModels(List<String> modelIds,
                                                                     FeatureCache cache) {
        Map<String, ExecutionEngine.ModelResult> results = new LinkedHashMap<>();
        for (String modelId : modelIds) {
            List<String> required          = modelRegistry.getRequiredFeatures(modelId);
            Map<String, Object> features   = cache.getMultiple(required);
            List<String> failed            = new ArrayList<>();
            for (String fid : required) {
                if (!features.containsKey(fid)) failed.add(fid);
            }
            String status = failed.isEmpty() ? "SUCCESS"
                    : features.isEmpty()     ? "FAILED"
                    : "PARTIAL_FAILURE";
            String error = failed.isEmpty() ? null : "Failed deps: " + failed;
            results.put(modelId, new ExecutionEngine.ModelResult(modelId, status, features, error));
        }
        return results;
    }

    // ── Inner classes ──────────────────────────────────────────────────────────

    private static class FeatureResult {
        final boolean success;
        final Object  value;
        final String  error;
        FeatureResult(boolean success, Object value, String error) {
            this.success = success;
            this.value   = value;
            this.error   = error;
        }
    }
}
