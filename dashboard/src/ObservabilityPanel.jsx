import React, { useState, useEffect, useRef, useMemo, useCallback } from 'react';

const API_BASE = 'http://localhost:8000/api';

// ── Colour palette ────────────────────────────────────────────────────────────
const COLORS = {
  planning:  '#a78bfa',   // purple  — engine.planning.duration
  compute:   '#34d399',   // green   — feature.compute.duration
  cache:     '#38bdf8',   // sky     — feature.cache.access (hit)
  miss:      '#f87171',   // red     — cache miss
  thread:    '#fb923c',   // orange  — executor
  span:      '#818cf8',   // indigo  — OTel span
};

// ── Mini bar (used in multiple sub-charts) ─────────────────────────────────────
function Bar({ value, max, color, label, sublabel, animated }) {
  const pct = max > 0 ? Math.max((value / max) * 100, 2) : 0;
  return (
    <div className="obs-bar-row">
      <span className="obs-bar-label" title={label}>{label}</span>
      <div className="obs-bar-track">
        <div
          className={`obs-bar-fill${animated ? ' obs-bar-animated' : ''}`}
          style={{ width: `${pct}%`, background: color }}
        />
      </div>
      <span className="obs-bar-value">{sublabel}</span>
    </div>
  );
}

// ── Gauge ring ────────────────────────────────────────────────────────────────
function GaugeRing({ value, max = 100, size = 54, color, label, sublabel }) {
  const pct = max > 0 ? Math.min((value / max) * 100, 100) : 0;
  const r   = (size - 6) / 2;
  const circ = 2 * Math.PI * r;
  const offset = circ - (pct / 100) * circ;

  return (
    <div className="obs-gauge-wrap" style={{ width: size, height: size }}>
      <svg width={size} height={size} style={{ transform: 'rotate(-90deg)' }}>
        <circle cx={size/2} cy={size/2} r={r} fill="none"
          stroke="rgba(255,255,255,0.05)" strokeWidth={5} />
        <circle cx={size/2} cy={size/2} r={r} fill="none"
          stroke={color} strokeWidth={5}
          strokeDasharray={circ} strokeDashoffset={offset}
          strokeLinecap="round"
          style={{ transition: 'stroke-dashoffset 0.6s ease', filter: `drop-shadow(0 0 4px ${color}66)` }}
        />
      </svg>
      <div className="obs-gauge-center">
        <span className="obs-gauge-val">{label}</span>
        <span className="obs-gauge-sub">{sublabel}</span>
      </div>
    </div>
  );
}

// ── Metric chip (KV pair) ─────────────────────────────────────────────────────
function Chip({ icon, label, value, color }) {
  return (
    <div className="obs-chip">
      <span className="obs-chip-icon">{icon}</span>
      <div className="obs-chip-body">
        <span className="obs-chip-label">{label}</span>
        <span className="obs-chip-value" style={{ color }}>{value}</span>
      </div>
    </div>
  );
}

// ── OTel Span timeline list ───────────────────────────────────────────────────
function SpanList({ spans }) {
  if (!spans || spans.length === 0) {
    return (
      <div className="obs-empty">
        <span>No spans yet — run an execution to generate traces</span>
      </div>
    );
  }
  const sorted = [...spans].reverse().slice(0, 12);
  const maxMs  = Math.max(...sorted.map(s => s.elapsed_ms || 0), 1);

  return (
    <div className="obs-span-list">
      {sorted.map((span, i) => {
        const pct   = Math.max((span.elapsed_ms / maxMs) * 100, 3);
        const color = span.status === 'cached' ? COLORS.cache
                    : span.status === 'success' ? COLORS.compute : COLORS.miss;
        const label = span.name.replace(/^(compute_|cache_hit_)/, '').replace(/_/g, ' ');
        return (
          <div key={i} className="obs-span-row">
            <div className="obs-span-meta">
              <span className="obs-span-layer" style={{ color: COLORS.span }}>
                L{span.layer}
              </span>
              <span className="obs-span-name" title={span.name}>{label}</span>
              {span.links && span.links.filter(Boolean).length > 0 && (
                <span className="obs-span-links" title="Span Links (fan-in edges)">
                  ⟶{span.links.filter(Boolean).length}
                </span>
              )}
            </div>
            <div className="obs-span-bar-row">
              <div className="obs-span-track">
                <div
                  className="obs-span-fill"
                  style={{ width: `${pct}%`, background: color,
                    boxShadow: `0 0 6px ${color}55` }}
                />
              </div>
              <span className="obs-span-ms" style={{ color }}>
                {span.elapsed_ms}ms
              </span>
            </div>
          </div>
        );
      })}
    </div>
  );
}

// ── Main ObservabilityPanel component ─────────────────────────────────────────
export default function ObservabilityPanel({ isRunning }) {
  const [metrics,    setMetrics]    = useState(null);
  const [spans,      setSpans]      = useState([]);
  const [activeTab,  setActiveTab]  = useState('metrics'); // 'metrics' | 'traces'
  const [autoRefresh, setAutoRefresh] = useState(true);
  const [lastFetch,  setLastFetch]  = useState(null);
  const intervalRef = useRef(null);

  const fetchData = useCallback(async () => {
    try {
      const [mRes, sRes] = await Promise.all([
        fetch(`${API_BASE}/metrics`),
        fetch(`${API_BASE}/spans`),
      ]);
      if (mRes.ok) {
        const m = await mRes.json();
        setMetrics(m);
      }
      if (sRes.ok) {
        const s = await sRes.json();
        setSpans(s.spans || []);
      }
      setLastFetch(Date.now());
    } catch { /* backend offline */ }
  }, []);

  useEffect(() => {
    fetchData();
  }, [fetchData]);

  useEffect(() => {
    if (autoRefresh) {
      intervalRef.current = setInterval(fetchData, isRunning ? 600 : 3000);
    } else {
      clearInterval(intervalRef.current);
    }
    return () => clearInterval(intervalRef.current);
  }, [autoRefresh, isRunning, fetchData]);

  // ── Derived data ──────────────────────────────────────────────────────────
  const summary = useMemo(() => {
    if (!metrics) return null;
    const features = metrics.features || [];
    const totalHits   = features.reduce((a, f) => a + (f.cache_hits   || 0), 0);
    const totalMisses = features.reduce((a, f) => a + (f.cache_misses || 0), 0);
    const hitRate     = (totalHits + totalMisses) > 0
      ? Math.round(totalHits / (totalHits + totalMisses) * 100) : 0;
    const maxAvg = Math.max(...features.map(f => f.avg_duration_ms || 0), 1);
    return { features, totalHits, totalMisses, hitRate, maxAvg };
  }, [metrics]);

  // ── Render ────────────────────────────────────────────────────────────────
  return (
    <div className="panel obs-panel">
      {/* Header */}
      <div className="panel-header obs-panel-header">
        <span className="panel-icon">🔬</span>
        <span className="panel-title">Observability</span>
        <div className="obs-tabs">
          <button
            className={`obs-tab ${activeTab === 'metrics' ? 'obs-tab-active' : ''}`}
            onClick={() => setActiveTab('metrics')}
            id="obs-tab-metrics"
          >
            Metrics
          </button>
          <button
            className={`obs-tab ${activeTab === 'traces' ? 'obs-tab-active' : ''}`}
            onClick={() => setActiveTab('traces')}
            id="obs-tab-traces"
          >
            Traces
          </button>
        </div>
        <button
          className={`obs-refresh-btn ${autoRefresh ? 'obs-refresh-active' : ''}`}
          onClick={() => setAutoRefresh(v => !v)}
          title={autoRefresh ? 'Auto-refresh ON' : 'Auto-refresh OFF'}
          id="obs-refresh-btn"
        >
          ⟳
        </button>
      </div>

      {/* Last fetch timestamp */}
      {lastFetch && (
        <div className="obs-last-fetch">
          Updated {Math.round((Date.now() - lastFetch) / 1000)}s ago
        </div>
      )}

      {!metrics && (
        <div className="obs-empty">
          <div className="overlay-spinner" style={{ width: 16, height: 16, borderWidth: 2 }} />
          <span>Waiting for backend data…</span>
        </div>
      )}

      {/* ── METRICS TAB ──────────────────────────────────────────────────── */}
      {metrics && activeTab === 'metrics' && summary && (
        <div className="obs-content">

          {/* KPI chips row */}
          <div className="obs-chips-row">
            <Chip icon="⏱" label="Plan latency"
              value={metrics.planning.count > 0 ? `${metrics.planning.avg_ms}ms` : '—'}
              color={COLORS.planning} />
            <Chip icon="⚡" label="Cache hit rate"
              value={`${summary.hitRate}%`}
              color={summary.hitRate > 50 ? COLORS.cache : COLORS.miss} />
            <Chip icon="🧵" label="Peak threads"
              value={metrics.executor?.peak_active_threads ?? '—'}
              color={COLORS.thread} />
          </div>

          {/* Executor gauges */}
          <div className="obs-section-header">
            <span style={{ color: COLORS.thread }}>⊞</span>
            executor.active.threads / executor.queue.size
          </div>
          <div className="obs-gauges-row">
            <div className="obs-gauge-group">
              <GaugeRing
                value={metrics.executor?.active_threads ?? 0}
                max={metrics.executor?.pool_size ?? 50}
                color={COLORS.thread}
                label={metrics.executor?.active_threads ?? 0}
                sublabel="active"
                size={58}
              />
              <GaugeRing
                value={metrics.executor?.peak_active_threads ?? 0}
                max={metrics.executor?.pool_size ?? 50}
                color="#f472b6"
                label={metrics.executor?.peak_active_threads ?? 0}
                sublabel="peak"
                size={58}
              />
              <GaugeRing
                value={metrics.executor?.queue_depth ?? 0}
                max={metrics.executor?.pool_size ?? 50}
                color={COLORS.span}
                label={metrics.executor?.queue_depth ?? 0}
                sublabel="queued"
                size={58}
              />
            </div>
            <div className="obs-gauge-label-row">
              <span style={{ color: COLORS.thread }}>Active</span>
              <span style={{ color: '#f472b6' }}>Peak</span>
              <span style={{ color: COLORS.span }}>Queued</span>
            </div>
          </div>

          {/* engine.planning.duration */}
          <div className="obs-section-header">
            <span style={{ color: COLORS.planning }}>⏳</span>
            engine.planning.duration
          </div>
          {metrics.planning.count > 0 ? (
            <div className="obs-chips-row obs-chips-small">
              <Chip icon="∑" label="Invocations"  value={metrics.planning.count}     color={COLORS.planning} />
              <Chip icon="μ" label="Avg latency"  value={`${metrics.planning.avg_ms}ms`} color={COLORS.planning} />
              <Chip icon="↑" label="Max latency"  value={`${metrics.planning.max_ms}ms`} color={COLORS.planning} />
            </div>
          ) : (
            <div className="obs-empty"><span>No planning data yet</span></div>
          )}

          {/* feature.cache.access */}
          <div className="obs-section-header">
            <span style={{ color: COLORS.cache }}>⚡</span>
            feature.cache.access (hit vs miss)
          </div>
          {summary.features.length > 0 ? (
            <div className="obs-bar-list">
              {summary.features.sort((a, b) => (b.cache_hits + b.cache_misses) - (a.cache_hits + a.cache_misses))
                .map((f) => {
                  const total = f.cache_hits + f.cache_misses;
                  const maxTotal = Math.max(...summary.features.map(x => x.cache_hits + x.cache_misses), 1);
                  const label = f.feature_id.replace(/_/g, ' ');
                  const hitSublabel = total > 0 ? `${f.cache_hits}H / ${f.cache_misses}M (${f.hit_rate}%)` : '—';
                  return (
                    <div key={f.feature_id} className="obs-cache-row">
                      <span className="obs-bar-label" title={f.feature_id}>{label}</span>
                      <div className="obs-cache-bar-track">
                        {/* Hit segment */}
                        <div className="obs-cache-bar-hit"
                          style={{ width: `${total > 0 ? (f.cache_hits / maxTotal) * 100 : 0}%`, background: COLORS.cache }} />
                        {/* Miss segment */}
                        <div className="obs-cache-bar-miss"
                          style={{ width: `${total > 0 ? (f.cache_misses / maxTotal) * 100 : 0}%`, background: COLORS.miss }} />
                      </div>
                      <span className="obs-bar-value" style={{ color: f.hit_rate > 50 ? COLORS.cache : COLORS.miss }}>
                        {hitSublabel}
                      </span>
                    </div>
                  );
              })}
            </div>
          ) : (
            <div className="obs-empty"><span>No cache data yet</span></div>
          )}

          {/* feature.compute.duration */}
          <div className="obs-section-header">
            <span style={{ color: COLORS.compute }}>⚙</span>
            feature.compute.duration (avg ms)
          </div>
          {summary.features.filter(f => f.compute_count > 0).length > 0 ? (
            <div className="obs-bar-list">
              {summary.features
                .filter(f => f.compute_count > 0)
                .sort((a, b) => b.avg_duration_ms - a.avg_duration_ms)
                .map((f) => (
                  <Bar key={f.feature_id}
                    label={f.feature_id.replace(/_/g, ' ')}
                    value={f.avg_duration_ms}
                    max={summary.maxAvg}
                    color={`linear-gradient(90deg, #059669, #34d399)`}
                    sublabel={`${f.avg_duration_ms}ms avg · ${f.max_duration_ms}ms max`}
                  />
                ))}
            </div>
          ) : (
            <div className="obs-empty"><span>No compute data yet</span></div>
          )}
        </div>
      )}

      {/* ── TRACES TAB ──────────────────────────────────────────────────── */}
      {activeTab === 'traces' && (
        <div className="obs-content">
          <div className="obs-section-header" style={{ marginTop: 0 }}>
            <span style={{ color: COLORS.span }}>◎</span>
            OpenTelemetry Spans (Span Links = DAG fan-in edges &quot;⟶&quot;)
          </div>
          <div className="obs-trace-legend">
            <span style={{ color: COLORS.compute }}>■ compute</span>
            <span style={{ color: COLORS.cache }}>■ cache hit</span>
            <span className="obs-trace-legend-hint">
              ⟶N = linked to N dependency spans
            </span>
          </div>
          <SpanList spans={spans} />

          {spans.length > 0 && (
            <div className="obs-jaeger-hint">
              <span style={{ color: COLORS.span }}>💡</span>
              <span>
                In production, set <code>OTEL_EXPORTER_OTLP_ENDPOINT</code> to your
                Jaeger/Datadog endpoint. Span Links render the true DAG shape.
              </span>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
