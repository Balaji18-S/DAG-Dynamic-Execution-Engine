package com.engine.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics;
import io.micrometer.core.instrument.binder.system.ProcessorMetrics;
import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ExecutorService;

/**
 * ObservabilityConfig — Central bootstrap wiring Micrometer + OpenTelemetry.
 *
 * MICROMETER (Metrics):
 *   - Prometheas MeterRegistry for /metrics scrape endpoint compatibility.
 *   - JVM bindings: GC, Memory, Threads, CPU auto-wired on construction.
 *   - ExecutorService pool binding via monitorExecutor().
 *
 * OPENTELEMETRY (Tracing):
 *   - OTLP gRPC exporter → Jaeger / Tempo / Datadog (configurable via env).
 *   - 100% sampling rate for dev (use ParentBased + TraceIdRatio in prod).
 *   - Falls back to an in-memory/log exporter when no OTLP endpoint is set.
 *
 * Usage:
 *   ObservabilityConfig obs = new ObservabilityConfig();
 *   ExecutorService pool = obs.monitorExecutor(Executors.newFixedThreadPool(50), "worker_pool");
 *   ObservableFeatureExecutor exec = new ObservableFeatureExecutor(obs.registry(), obs.tracer());
 */
public class ObservabilityConfig {

    private static final Logger log = LoggerFactory.getLogger(ObservabilityConfig.class);

    /** Instrumentation scope name — appears as library.name in all spans. */
    public static final String INSTRUMENTATION_NAME = "com.engine.feature-execution";

    private final PrometheusMeterRegistry metricsRegistry;
    private final OpenTelemetry openTelemetry;
    private final Tracer tracer;

    public ObservabilityConfig() {
        this.metricsRegistry = buildMicrometerRegistry();
        this.openTelemetry  = buildOpenTelemetry();
        this.tracer          = openTelemetry.getTracer(INSTRUMENTATION_NAME, "1.0.0");

        log.info("[Observability] Micrometer + OpenTelemetry bootstrap complete.");
    }

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /** Returns the Micrometer MeterRegistry (Prometheus-compatible). */
    public MeterRegistry registry() {
        return metricsRegistry;
    }

    /** Raw Prometheus registry — call .scrape() to expose /metrics endpoint. */
    public PrometheusMeterRegistry prometheusRegistry() {
        return metricsRegistry;
    }

    /** Returns the OpenTelemetry Tracer for creating spans. */
    public Tracer tracer() {
        return tracer;
    }

    /**
     * Wrap an ExecutorService with Micrometer monitoring.
     *
     * Automatically emits metrics:
     *   executor.active.threads   — currently running tasks
     *   executor.queue.size       — tasks waiting in the thread-pool queue
     *   executor.completed.tasks  — total tasks finished
     *   executor.pool.size        — configured max pool size
     *
     * @param executor  The raw ExecutorService to wrap
     * @param poolName  Tag name used in all emitted metrics (e.g. "feature_worker_pool")
     * @return The original executor, now bound to the MeterRegistry
     */
    public ExecutorService monitorExecutor(ExecutorService executor, String poolName) {
        return ExecutorServiceMetrics.monitor(metricsRegistry, executor, poolName);
    }

    // -------------------------------------------------------------------------
    // Micrometer bootstrap
    // -------------------------------------------------------------------------

    private PrometheusMeterRegistry buildMicrometerRegistry() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);

        // Add common tags applied to ALL metrics emitted by this engine
        registry.config().commonTags(
            "application", "feature-execution-engine",
            "environment", System.getProperty("env", "development")
        );

        // Bind JVM and system metrics so they appear in the same scrape
        new JvmGcMetrics().bindTo(registry);
        new JvmMemoryMetrics().bindTo(registry);
        new JvmThreadMetrics().bindTo(registry);
        new ProcessorMetrics().bindTo(registry);

        log.info("[Observability] Micrometer Prometheus registry initialised (+ JVM bindings).");
        return registry;
    }

    // -------------------------------------------------------------------------
    // OpenTelemetry bootstrap
    // -------------------------------------------------------------------------

    private OpenTelemetry buildOpenTelemetry() {
        // Detect OTLP endpoint from environment; fallback to logging exporter
        String otlpEndpoint = System.getenv("OTEL_EXPORTER_OTLP_ENDPOINT");

        SpanExporter exporter;
        if (otlpEndpoint != null && !otlpEndpoint.isBlank()) {
            // Production path: ship spans to Jaeger / Datadog / Tempo via gRPC
            exporter = io.opentelemetry.exporter.otlp.trace.OtlpGrpcSpanExporter.builder()
                    .setEndpoint(otlpEndpoint)
                    .build();
            log.info("[Observability] OTel OTLP exporter → {}", otlpEndpoint);
        } else {
            // Dev path: print span summaries to stdout/logger
            exporter = LoggingSpanExporter.create();
            log.info("[Observability] OTel LoggingSpanExporter active (set OTEL_EXPORTER_OTLP_ENDPOINT for Jaeger).");
        }

        SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
                .setSampler(Sampler.alwaysOn())                              // 100% in dev
                .addSpanProcessor(BatchSpanProcessor.builder(exporter)        // async, batched
                        .setMaxExportBatchSize(512)
                        .build())
                .build();

        OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
                .setTracerProvider(tracerProvider)
                .build();

        // Register a JVM shutdown hook to flush pending spans
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("[Observability] Flushing OTel spans on shutdown...");
            sdk.close();
        }));

        return sdk;
    }
}
