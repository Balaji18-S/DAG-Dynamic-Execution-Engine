import React, { useMemo } from 'react';

/**
 * ExecutionHistory — Premium history panel showing the last N execution runs
 * with mini sparkline bars, timings and cache rates.
 */
export default function ExecutionHistory({ history }) {
  if (!history || history.length === 0) return null;

  // Build sparkline values (elapsedMs)
  const maxMs = Math.max(...history.map(h => h.elapsedMs || 0), 1);

  return (
    <div className="panel history-panel">
      <div className="panel-header">
        <span className="panel-icon">📈</span>
        <span className="panel-title">Run History</span>
        <span className="history-count-badge">{history.length} run{history.length !== 1 ? 's' : ''}</span>
      </div>

      {/* Sparkline bars */}
      <div className="history-sparkline">
        {history.map((run, i) => {
          const pct = Math.max((run.elapsedMs / maxMs) * 100, 4);
          const isLatest = i === history.length - 1;
          return (
            <div
              key={run.id}
              className={`spark-bar-wrap ${isLatest ? 'latest' : ''}`}
              title={`Run #${run.id} — ${run.elapsedMs}ms`}
            >
              <div
                className="spark-bar"
                style={{
                  height: `${pct}%`,
                  background: isLatest
                    ? 'var(--gradient-primary)'
                    : 'rgba(255,255,255,0.1)',
                  boxShadow: isLatest ? '0 0 8px rgba(99,102,241,0.4)' : 'none',
                }}
              />
            </div>
          );
        })}
      </div>

      {/* Last run summary row */}
      {(() => {
        const latest = history[history.length - 1];
        const hitRate = latest.cacheHits + latest.cacheMisses > 0
          ? Math.round((latest.cacheHits / (latest.cacheHits + latest.cacheMisses)) * 100)
          : 0;
        const allSuccess = Object.values(latest.modelResults || {}).every(s => s === 'SUCCESS');
        return (
          <div className="history-latest">
            <div className="history-row">
              <span className="history-label">⏱ Last run</span>
              <span className="history-value warn">{latest.elapsedMs}ms</span>
            </div>
            <div className="history-row">
              <span className="history-label">⚡ Cache rate</span>
              <span className="history-value blue">{hitRate}%</span>
            </div>
            <div className="history-row">
              <span className="history-label">🤖 Models</span>
              <span className={`history-value ${allSuccess ? 'good' : 'danger'}`}>
                {allSuccess ? '✓ all passed' : '⚠ partial fail'}
              </span>
            </div>
            <div className="history-row">
              <span className="history-label">🔢 Total runs</span>
              <span className="history-value">{history.length}</span>
            </div>
          </div>
        );
      })()}
    </div>
  );
}
