package com.engine.observability;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * LoggingSpanExporter — A development-time SpanExporter that writes span
 * summaries to SLF4J instead of shipping to a remote collector.
 *
 * This is used automatically when no OTEL_EXPORTER_OTLP_ENDPOINT is set,
 * making it possible to inspect traces without running Jaeger.
 *
 * Output format (one line per span):
 *   [OTel Span] trace=<traceId> span=<spanId> name=<name> dur=<ms>ms status=<OK|ERROR>
 */
public class LoggingSpanExporter implements SpanExporter {

    private static final Logger log = LoggerFactory.getLogger(LoggingSpanExporter.class);

    private final AtomicBoolean isShutdown = new AtomicBoolean(false);

    public static LoggingSpanExporter create() {
        return new LoggingSpanExporter();
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        if (isShutdown.get()) {
            return CompletableResultCode.ofFailure();
        }

        for (SpanData span : spans) {
            long durationMs = (span.getEndEpochNanos() - span.getStartEpochNanos()) / 1_000_000;
            String traceId  = span.getTraceId().substring(0, 8) + "…";  // abbreviated
            String spanId   = span.getSpanId().substring(0, 8) + "…";

            log.info("[OTel Span] trace={} span={} parent={} name='{}' dur={}ms status={} attribs={}",
                    traceId,
                    spanId,
                    span.getParentSpanId().equals("0000000000000000") ? "root" : span.getParentSpanId().substring(0, 8) + "…",
                    span.getName(),
                    durationMs,
                    span.getStatus().getStatusCode(),
                    span.getAttributes().asMap().size()
            );

            // Print events (e.g. recorded exceptions) at WARN level
            span.getEvents().forEach(event ->
                log.warn("[OTel Event] span={} event='{}' attribs={}",
                    spanId, event.getName(), event.getAttributes().asMap())
            );
        }

        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode flush() {
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
        isShutdown.set(true);
        return CompletableResultCode.ofSuccess();
    }
}
