import React, { useMemo, useRef, useEffect } from 'react';

const STATE_DOT_COLORS = {
  PENDING:   'var(--text-muted)',
  RUNNING:   'var(--state-running)',
  COMPLETED: 'var(--state-completed)',
  CACHED:    'var(--state-cached)',
  FAILED:    'var(--state-failed)',
  CANCELLED: 'var(--state-cancelled)',
};

// ---------------------------------------------------------------------------
// Donut Chart — Animated SVG ring for cache hit rate
// ---------------------------------------------------------------------------
function DonutChart({ value, size = 64, strokeWidth = 5 }) {
  const radius = (size - strokeWidth) / 2;
  const circumference = 2 * Math.PI * radius;
  const offset = circumference - (value / 100) * circumference;

  return (
    <div className="donut-chart" style={{ width: size, height: size }}>
      <svg width={size} height={size}>
        {/* Background ring */}
        <circle
          cx={size / 2}
          cy={size / 2}
          r={radius}
          fill="none"
          stroke="rgba(255,255,255,0.04)"
          strokeWidth={strokeWidth}
        />
        {/* Foreground ring */}
        <circle
          cx={size / 2}
          cy={size / 2}
          r={radius}
          fill="none"
          stroke="url(#donutGradient)"
          strokeWidth={strokeWidth}
          strokeDasharray={circumference}
          strokeDashoffset={offset}
          strokeLinecap="round"
          style={{
            transition: 'stroke-dashoffset 0.8s cubic-bezier(0.4, 0, 0.2, 1)',
            filter: 'drop-shadow(0 0 4px rgba(59,130,246,0.4))',
          }}
        />
        <defs>
          <linearGradient id="donutGradient" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stopColor="#3b82f6" />
            <stop offset="100%" stopColor="#22d3ee" />
          </linearGradient>
        </defs>
      </svg>
      <div className="donut-label">
        <span className="donut-label-value">{value}%</span>
        <span className="donut-label-sub">Hit Rate</span>
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------
// Timeline Bar — Premium Gantt chart of feature execution
// ---------------------------------------------------------------------------
function ExecutionTimeline({ featureStates }) {
  const entries = Object.entries(featureStates);
  if (entries.length === 0) return null;

  const maxMs = Math.max(...entries.map(([, info]) => info.elapsedMs || 0), 1);

  return (
    <div className="timeline-section">
      <div className="panel-header" style={{ marginBottom: 10 }}>
        <span className="panel-icon">⏱</span>
        <span className="panel-title">Execution Timeline</span>
        <span style={{
          marginLeft: 'auto',
          fontSize: 9,
          fontFamily: 'JetBrains Mono, monospace',
          color: 'var(--text-dimmed)',
        }}>
          max {maxMs}ms
        </span>
      </div>
      <div className="timeline-chart">
        {entries.map(([fid, info]) => {
          const displayState = info.cacheHit ? 'CACHED' : (info.state || 'PENDING');
          const pct = info.elapsedMs ? Math.max((info.elapsedMs / maxMs) * 100, 8) : 4;
          const barColor = {
            COMPLETED: 'linear-gradient(90deg, #059669, #22c55e)',
            CACHED:    'linear-gradient(90deg, #2563eb, #3b82f6)',
            RUNNING:   'linear-gradient(90deg, #d97706, #eab308)',
            FAILED:    'linear-gradient(90deg, #dc2626, #ef4444)',
          }[displayState] || 'var(--text-muted)';

          return (
            <div className="timeline-row" key={fid}>
              <span className="timeline-label" title={fid}>
                {fid.replace(/_/g, ' ')}
              </span>
              <div className="timeline-bar-track">
                <div
                  className={`timeline-bar-fill ${displayState === 'RUNNING' ? 'animating' : ''}`}
                  style={{ width: `${pct}%`, background: barColor }}
                />
              </div>
              <span className="timeline-ms">
                {info.elapsedMs != null ? `${info.elapsedMs}ms` : '—'}
              </span>
            </div>
          );
        })}
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------
// Status Panel — execution log + feature states + timeline
// ---------------------------------------------------------------------------
export function StatusPanel({ log, featureStates }) {
  const logEndRef = useRef(null);

  useEffect(() => {
    if (logEndRef.current) {
      logEndRef.current.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    }
  }, [log.length]);

  const sortedFeatures = useMemo(() => {
    return Object.entries(featureStates).sort(([, a], [, b]) => {
      const order = { RUNNING: 0, COMPLETED: 1, CACHED: 2, PENDING: 3, FAILED: 4, CANCELLED: 5 };
      const stA = a.cacheHit ? 'CACHED' : (a.state || 'PENDING');
      const stB = b.cacheHit ? 'CACHED' : (b.state || 'PENDING');
      return (order[stA] ?? 9) - (order[stB] ?? 9);
    });
  }, [featureStates]);

  // Compute state summary counts
  const stateCounts = useMemo(() => {
    const counts = { RUNNING: 0, COMPLETED: 0, CACHED: 0, FAILED: 0, PENDING: 0 };
    Object.values(featureStates).forEach(info => {
      const st = info.cacheHit ? 'CACHED' : (info.state || 'PENDING');
      counts[st] = (counts[st] || 0) + 1;
    });
    return counts;
  }, [featureStates]);

  const totalFeatures = sortedFeatures.length;

  return (
    <div className="panel panel-status">
      <div className="panel-header">
        <span className="panel-icon">📋</span>
        <span className="panel-title">Execution Log</span>
        {log.length > 0 && (
          <span className="log-count-badge">{log.length}</span>
        )}
      </div>

      {/* State summary mini-badges */}
      {totalFeatures > 0 && (
        <div style={{
          display: 'flex',
          gap: 6,
          marginBottom: 12,
          flexWrap: 'wrap',
        }}>
          {stateCounts.RUNNING > 0 && (
            <span style={{
              fontSize: 9,
              padding: '2px 7px',
              borderRadius: 6,
              background: 'rgba(234,179,8,0.1)',
              color: 'var(--state-running)',
              fontWeight: 600,
              fontFamily: 'JetBrains Mono, monospace',
              border: '1px solid rgba(234,179,8,0.15)',
            }}>
              ◎ {stateCounts.RUNNING} running
            </span>
          )}
          {stateCounts.COMPLETED > 0 && (
            <span style={{
              fontSize: 9,
              padding: '2px 7px',
              borderRadius: 6,
              background: 'rgba(34,197,94,0.1)',
              color: 'var(--state-completed)',
              fontWeight: 600,
              fontFamily: 'JetBrains Mono, monospace',
              border: '1px solid rgba(34,197,94,0.15)',
            }}>
              ✓ {stateCounts.COMPLETED} done
            </span>
          )}
          {stateCounts.CACHED > 0 && (
            <span style={{
              fontSize: 9,
              padding: '2px 7px',
              borderRadius: 6,
              background: 'rgba(59,130,246,0.1)',
              color: 'var(--state-cached)',
              fontWeight: 600,
              fontFamily: 'JetBrains Mono, monospace',
              border: '1px solid rgba(59,130,246,0.15)',
            }}>
              ⚡ {stateCounts.CACHED} cached
            </span>
          )}
          {stateCounts.FAILED > 0 && (
            <span style={{
              fontSize: 9,
              padding: '2px 7px',
              borderRadius: 6,
              background: 'rgba(239,68,68,0.1)',
              color: 'var(--state-failed)',
              fontWeight: 600,
              fontFamily: 'JetBrains Mono, monospace',
              border: '1px solid rgba(239,68,68,0.15)',
            }}>
              ✗ {stateCounts.FAILED} failed
            </span>
          )}
        </div>
      )}

      {/* Feature state rows */}
      {sortedFeatures.length > 0 ? (
        <div className="feature-rows" style={{ marginBottom: 14 }}>
          {sortedFeatures.map(([fid, info]) => {
            const displayState = info.cacheHit ? 'CACHED' : (info.state || 'PENDING');
            const dotColor = STATE_DOT_COLORS[displayState] || STATE_DOT_COLORS.PENDING;
            return (
              <div className="feature-row" key={fid}>
                <div
                  className={`fr-state-dot ${displayState === 'RUNNING' ? 'pulsing' : ''}`}
                  style={{ background: dotColor, color: dotColor }}
                />
                <span className="fr-name" title={fid}>{fid.replace(/_/g, ' ')}</span>
                {info.elapsedMs !== undefined && info.elapsedMs !== null && (
                  <span className="fr-time">{info.elapsedMs}ms</span>
                )}
                {info.cacheHit && (
                  <span className="fr-cache-badge">⚡ HIT</span>
                )}
                {displayState === 'RUNNING' && (
                  <div className="spinner" style={{
                    width: 8,
                    height: 8,
                    borderTopColor: 'var(--state-running)',
                    borderRightColor: 'var(--state-running)',
                  }} />
                )}
              </div>
            );
          })}
        </div>
      ) : (
        <div className="empty-hint" style={{ marginBottom: 14 }}>
          <span className="empty-icon">🔬</span>
          <span>Select models and click <strong>Execute</strong></span>
        </div>
      )}

      {/* Execution timeline */}
      <ExecutionTimeline featureStates={featureStates} />

      {/* Event log */}
      <div className="status-log">
        {log.length === 0 ? (
          <div className="log-entry">
            <div className="log-dot pending" />
            <span className="log-text" style={{ color: 'var(--text-dimmed)' }}>
              Waiting for execution events…
            </span>
          </div>
        ) : (
          [...log].reverse().slice(0, 50).map((entry, i) => (
            <div className="log-entry" key={i}>
              <div className={`log-dot ${entry.dotClass}`} />
              <span className="log-text" dangerouslySetInnerHTML={{ __html: entry.text }} />
              <span className="log-time">{entry.time}</span>
            </div>
          ))
        )}
        <div ref={logEndRef} />
      </div>
    </div>
  );
}

// ---------------------------------------------------------------------------
// Metrics Panel — stats cards + donut chart + model results
// ---------------------------------------------------------------------------
export function MetricsPanel({ metrics, modelResults }) {
  const hitRate = metrics.cacheHits + metrics.cacheMisses > 0
    ? Math.round(metrics.cacheHits / (metrics.cacheHits + metrics.cacheMisses) * 100)
    : 0;

  const progressPct = metrics.featuresTotal > 0
    ? Math.round((metrics.featuresCompleted / metrics.featuresTotal) * 100)
    : 0;

  const hasExecution = metrics.elapsedMs > 0 || metrics.featuresCompleted > 0;

  return (
    <div className="panel">
      <div className="panel-header">
        <span className="panel-icon">📊</span>
        <span className="panel-title">Metrics</span>
        {hasExecution && (
          <span style={{
            marginLeft: 'auto',
            fontSize: 9,
            fontFamily: 'JetBrains Mono, monospace',
            color: progressPct === 100 ? 'var(--state-completed)' : 'var(--text-dimmed)',
            fontWeight: 600,
          }}>
            {progressPct === 100 ? '✓ Complete' : `${progressPct}%`}
          </span>
        )}
      </div>

      {/* Animated progress bar */}
      {metrics.featuresTotal > 0 && (
        <div className="exec-progress" style={{ marginBottom: 14 }}>
          <div className="exec-progress-header">
            <span className="exec-progress-label">
              Execution Progress
            </span>
            <span className="exec-progress-pct">{progressPct}%</span>
          </div>
          <div className="exec-progress-track">
            <div
              className="exec-progress-fill"
              style={{ width: `${progressPct}%` }}
            />
          </div>
          <div className="exec-progress-sub">
            {metrics.featuresCompleted} of {metrics.featuresTotal} features
          </div>
        </div>
      )}

      {/* Metrics cards grid */}
      <div className="metrics-grid">
        <div className={`metric-card ${metrics.elapsedMs > 0 ? 'highlight' : ''}`}>
          <div className="metric-label">Total Time</div>
          <div className="metric-value warn">
            {metrics.elapsedMs > 0 ? metrics.elapsedMs : '—'}
            {metrics.elapsedMs > 0 && <span className="metric-unit">ms</span>}
          </div>
          <div className="metric-sub">wall clock</div>
        </div>

        <div className="metric-card">
          <div className="metric-label">Features</div>
          <div className="metric-value good">
            {metrics.featuresCompleted > 0 ? metrics.featuresCompleted : '—'}
            {metrics.featuresCompleted > 0 && (
              <span className="metric-unit">/ {metrics.featuresTotal}</span>
            )}
          </div>
          <div className="metric-sub">completed</div>
        </div>

        <div className="metric-card">
          <div className="metric-label">Cache Hits</div>
          <div className="metric-value blue">
            {metrics.cacheHits > 0 || metrics.cacheMisses > 0 ? metrics.cacheHits : '—'}
          </div>
          <div className="metric-sub">
            {metrics.cacheMisses > 0 ? `${metrics.cacheMisses} misses` : 'no data'}
          </div>
        </div>

        <div className="metric-card">
          <div className="metric-label">Hit Rate</div>
          {(metrics.cacheHits + metrics.cacheMisses > 0) ? (
            <DonutChart value={hitRate} size={56} strokeWidth={4} />
          ) : (
            <>
              <div className="metric-value">—</div>
              <div className="metric-sub">no data</div>
            </>
          )}
        </div>
      </div>

      {/* Model results */}
      {Object.keys(modelResults).length > 0 && (
        <div className="model-results">
          <div className="panel-header" style={{ marginBottom: 8, marginTop: 10 }}>
            <span className="panel-icon">🤖</span>
            <span className="panel-title">Model Results</span>
          </div>
          {Object.entries(modelResults).map(([mid, status]) => (
            <div className="model-result-row" key={mid}>
              <span className="model-result-name">{mid.replace(/_/g, ' ')}</span>
              <span className={`model-result-badge result-${status.toLowerCase()}`}>
                {status === 'SUCCESS' ? '✓ ' : status === 'FAILED' ? '✗ ' : ''}{status}
              </span>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
