package com.engine.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ObservableFeatureExecutor — Wraps feature execution with full telemetry.
 *
 * ┌─────────────────────────────────────────────────────────────────────┐
 * │  Metric                   │ Type    │ Tags                          │
 * ├─────────────────────────────────────────────────────────────────────┤
 * │  feature.cache.access     │ Counter │ feature_id, result=hit|miss   │
 * │  feature.compute.duration │ Timer   │ feature_id, status            │
 * │  feature.compute.errors   │ Counter │ feature_id                    │
 * │  engine.planning.duration │ Timer   │ status=success|error          │
 * └─────────────────────────────────────────────────────────────────────┘
 *
 * OTel Tracing:
 *   - Each feature execution creates a child Span under the root inference span.
 *   - Span Links are added from a feature's span to all its dependency spans,
 *     enabling fan-in DAG visualization in Jaeger / Datadog.
 *   - Exceptions are recorded on the span with full stack trace.
 *
 * Thread Safety:
 *   - spanRegistry (ConcurrentHashMap<featureId, SpanContext>) is safe for
 *     concurrent reads/writes across parallel feature threads.
 *   - MeterRegistry is thread-safe by design (atomic counters/timers).
 */
public class ObservableFeatureExecutor {

    private static final Logger log = LoggerFactory.getLogger(ObservableFeatureExecutor.class);

    // OTel attribute keys (typed for compile-time safety)
    static final AttributeKey<String> ATTR_FEATURE_ID     = AttributeKey.stringKey("feature.id");
    static final AttributeKey<String> ATTR_EXEC_STATUS     = AttributeKey.stringKey("execution.status");
    static final AttributeKey<Boolean> ATTR_CACHE_HIT      = AttributeKey.booleanKey("feature.cache_hit");
    static final AttributeKey<Long>    ATTR_ELAPSED_MS     = AttributeKey.longKey("feature.elapsed_ms");
    static final AttributeKey<Long>    ATTR_LAYER          = AttributeKey.longKey("feature.layer");

    private final MeterRegistry metricsRegistry;
    private final Tracer tracer;

    /**
     * Shared span registry: featureId → completed SpanContext.
     * Populated after each feature's span ends; read by downstream features
     * to add Span Links (fan-in DAG visualization).
     */
    private final Map<String, SpanContext> spanRegistry = new ConcurrentHashMap<>();

    public ObservableFeatureExecutor(MeterRegistry metricsRegistry, Tracer tracer) {
        this.metricsRegistry = metricsRegistry;
        this.tracer          = tracer;
    }

    // -------------------------------------------------------------------------
    // Planning telemetry
    // -------------------------------------------------------------------------

    /**
     * Wrap the planning phase (sub-graph extraction + topological sort) in a Timer.
     *
     * Metric: engine.planning.duration   tags: status=success|error
     */
    public <T> T recordPlanning(Callable<T> planningLogic) throws Exception {
        Timer planTimer = metricsRegistry.timer("engine.planning.duration");
        try {
            T result = planTimer.recordCallable(planningLogic);
            // On success, add a tagged sample so Prometheus can filter by status
            metricsRegistry.timer("engine.planning.duration", "status", "success")
                           .record(java.time.Duration.ZERO);   // already recorded above; tag it
            log.debug("[Observability] Planning phase recorded (status=success)");
            return result;
        } catch (Exception e) {
            metricsRegistry.timer("engine.planning.duration", "status", "error")
                           .record(java.time.Duration.ZERO);
            log.error("[Observability] Planning phase failed", e);
            throw e;
        }
    }

    // -------------------------------------------------------------------------
    // Feature execution telemetry
    // -------------------------------------------------------------------------

    /**
     * Execute a single feature with full observability wiring.
     *
     * What this method does, step by step:
     *  1. Cache metric   — increment feature.cache.access (hit or miss)
     *  2. OTel span      — create a child span "compute_<featureId>"
     *  3. Span Links     — link to each completed dependency span (DAG fan-in)
     *  4. Execution timer— wrap computeLogic in feature.compute.duration Timer
     *  5. Status attrs   — tag span with success/failure + elapsed_ms
     *  6. Error handling — recordException + error counter on failure
     *
     * @param featureId     Unique feature identifier (e.g. "user_embedding")
     * @param inCache       Whether this feature is already computed (cache hit)
     * @param layer         The execution layer index (for span attributes)
     * @param dependencies  List of dependency feature IDs (for Span Links)
     * @param parentSpan    The root inference span (to set OTel parent context)
     * @param computeLogic  Callable that performs the actual computation
     * @return              The result of computeLogic (or null if inCache)
     */
    public Object executeFeature(
            String featureId,
            boolean inCache,
            int layer,
            List<String> dependencies,
            Span parentSpan,
            Callable<Object> computeLogic) throws Exception {

        // ── Step 1: Cache Metrics ──────────────────────────────────────────
        Counter cacheCounter = metricsRegistry.counter(
                "feature.cache.access",
                "feature_id", featureId,
                "result",     inCache ? "hit" : "miss"
        );
        cacheCounter.increment();

        if (inCache) {
            log.debug("[Observability] Cache HIT  → {} (skipping compute)", featureId);
            return null;   // Caller retrieves actual value from FeatureCache
        }

        log.debug("[Observability] Cache MISS → {} (will compute, layer {})", featureId, layer);

        // ── Step 2: Build OTel Span ────────────────────────────────────────
        var spanBuilder = tracer.spanBuilder("compute_" + featureId)
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(ATTR_FEATURE_ID, featureId)
                .setAttribute(ATTR_LAYER, (long) layer)
                .setAttribute(ATTR_CACHE_HIT, false);

        // ── Step 3: Add Span Links for DAG fan-in (the OTel "secret") ──────
        // A standard trace tree has one parent. Our DAG can have multiple
        // upstream spans (fan-in). Span Links encode these extra edges,
        // allowing Jaeger to render the true DAG shape.
        for (String depId : dependencies) {
            SpanContext depCtx = spanRegistry.get(depId);
            if (depCtx != null && depCtx.isValid()) {
                spanBuilder.addLink(depCtx,
                        Attributes.of(AttributeKey.stringKey("dependency.id"), depId));
            }
        }

        // Set parent context so this span is a child of the root inference span
        if (parentSpan != null) {
            spanBuilder.setParent(Context.current().with(parentSpan));
        }

        Span span = spanBuilder.startSpan();

        // ── Step 4: Execution Timer ────────────────────────────────────────
        Timer execTimer = metricsRegistry.timer(
                "feature.compute.duration",
                "feature_id", featureId
        );

        try (Scope scope = span.makeCurrent()) {
            log.info("[Observability] Computing feature: {} (layer {})", featureId, layer);

            long t0 = System.nanoTime();
            Object result = execTimer.recordCallable(computeLogic);
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000;

            // ── Step 5: Success path ──────────────────────────────────────
            span.setAttribute(ATTR_EXEC_STATUS, "success");
            span.setAttribute(ATTR_ELAPSED_MS, elapsedMs);
            span.setStatus(StatusCode.OK);

            // Register the completed span so downstream features can link to it
            spanRegistry.put(featureId, span.getSpanContext());

            log.info("[Observability] Feature {} completed in {}ms", featureId, elapsedMs);
            return result;

        } catch (Exception e) {
            // ── Step 6: Error path ────────────────────────────────────────
            span.recordException(e);
            span.setAttribute(ATTR_EXEC_STATUS, "failed");
            span.setStatus(StatusCode.ERROR, e.getMessage());

            // Specific failure counter (useful for error-rate alerts)
            metricsRegistry.counter(
                    "feature.compute.errors",
                    "feature_id", featureId
            ).increment();

            log.error("[Observability] Feature {} FAILED: {}", featureId, e.getMessage(), e);
            throw e;

        } finally {
            span.end();   // ← Closes span, ships it to the exporter
        }
    }

    // -------------------------------------------------------------------------
    // Root span factory
    // -------------------------------------------------------------------------

    /**
     * Start the root "execute_models" span for an entire inference request.
     * All feature child spans are parented under this span.
     *
     * Usage:
     *   Span root = executor.startRootSpan(modelIds);
     *   try { ... } finally { root.end(); }
     */
    public Span startRootSpan(List<String> modelIds) {
        return tracer.spanBuilder("execute_models")
                .setSpanKind(SpanKind.SERVER)
                .setAttribute(AttributeKey.stringArrayKey("model.ids"), modelIds)
                .startSpan();
    }

    /**
     * Clear the span registry between execution runs.
     * Must be called before each new inference request.
     */
    public void resetSpanRegistry() {
        spanRegistry.clear();
    }

    /**
     * Expose the span registry (for testing / debugging only).
     */
    public Map<String, SpanContext> getSpanRegistry() {
        return java.util.Collections.unmodifiableMap(spanRegistry);
    }
}
