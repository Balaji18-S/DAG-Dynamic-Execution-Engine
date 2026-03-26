import React, { useState, useEffect, useCallback, useRef, useMemo } from 'react';
import {
  ReactFlow,
  Background,
  Controls,
  MiniMap,
  useNodesState,
  useEdgesState,
  MarkerType,
  BackgroundVariant, 
  Panel,
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import './index.css';
import FeatureNode from './FeatureNode';
import AnimatedEdge from './AnimatedEdge';
import { StatusPanel, MetricsPanel } from './Panels';
import { useToast, ToastContainer } from './ToastSystem';
import KeyboardShortcuts from './KeyboardShortcuts';
import ExecutionHistory from './ExecutionHistory';
import ObservabilityPanel from './ObservabilityPanel';

// -----------------------------------------------------------------------
// Constants
// -----------------------------------------------------------------------
const API_BASE = 'http://localhost:8000/api';

const NODE_TYPES = { featureNode: FeatureNode };
const EDGE_TYPES = { animatedEdge: AnimatedEdge };

// Layout: x positions per layer, y spread per node in layer
const LAYER_X     = [150, 480, 810, 1140];
const LAYER_Y_START = 100;
const Y_SPACING   = 160;

const LAYER_LABELS = [
  { label: 'SOURCE',    sub: 'Cricket data ingestion',  icon: '🏏' },
  { label: 'TRANSFORM', sub: 'Feature engineering',     icon: '⚙️' },
  { label: 'AGGREGATE', sub: 'Multi-signal scoring',    icon: '📊' },
  { label: 'DECISION',  sub: 'Match predictions',       icon: '🎯' },
];

// -----------------------------------------------------------------------
// helpers
// -----------------------------------------------------------------------
function buildInitialNodes(graphNodes) {
  const layerCounts = {};
  graphNodes.forEach(n => {
    layerCounts[n.layer] = (layerCounts[n.layer] || 0) + 1;
  });

  const layerCounters = {};
  return graphNodes.map(n => {
    const layer = n.layer;
    const idx = layerCounters[layer] ?? 0;
    layerCounters[layer] = idx + 1;
    const total = layerCounts[layer] || 1;
    const x = LAYER_X[layer] ?? (layer * 300 + 120);
    const y = LAYER_Y_START + idx * Y_SPACING - ((total - 1) * Y_SPACING) / 2 + 220;

    return {
      id: n.id,
      type: 'featureNode',
      position: { x, y },
      data: {
        featureId: n.id,
        label: n.label,
        layer: n.layer,
        state: 'PENDING',
        elapsedMs: null,
        cacheHit: false,
      },
    };
  });
}

function buildEdges(graphEdges) {
  return graphEdges.map(e => ({
    id: e.id,
    source: e.source,
    target: e.target,
    type: 'animatedEdge',
    animated: false,
    style: {
      stroke: 'rgba(61,74,100,0.30)',
      strokeWidth: 2,
    },
    markerEnd: {
      type: MarkerType.ArrowClosed,
      color: 'rgba(61,74,100,0.40)',
      width: 16,
      height: 16,
    },
  }));
}

function formatTime(ts) {
  const d = new Date(ts);
  return `${d.getHours().toString().padStart(2,'0')}:${d.getMinutes().toString().padStart(2,'0')}:${d.getSeconds().toString().padStart(2,'0')}`;
}

function makeLogEntry(type, data) {
  const ts = data.ts || Date.now();
  const time = formatTime(ts);

  if (type === 'execution_start') {
    return {
      dotClass: 'start',
      time,
      text: `Execution started for <strong>${data.data.models.join(', ')}</strong>`,
    };
  }
  if (type === 'execution_complete') {
    return {
      dotClass: 'done',
      time,
      text: `Completed in <strong>${data.data.elapsed_ms}ms</strong> — ${data.data.cache_hits} hits, ${data.data.cache_misses} misses`,
    };
  }
  if (type === 'feature_update') {
    const d = data.data;
    if (d.state === 'RUNNING') {
      return {
        dotClass: 'running',
        time,
        text: `<strong>${d.feature_id.replace(/_/g, ' ')}</strong> started computing`,
      };
    }
    if (d.cache_hit) {
      return {
        dotClass: 'cached',
        time,
        text: `<strong>${d.feature_id.replace(/_/g, ' ')}</strong> served from cache (${d.elapsed_ms}ms)`,
      };
    }
    if (d.state === 'COMPLETED') {
      return {
        dotClass: 'completed',
        time,
        text: `<strong>${d.feature_id.replace(/_/g, ' ')}</strong> completed (${d.elapsed_ms}ms)`,
      };
    }
  }
  return null;
}

// -----------------------------------------------------------------------
// App
// -----------------------------------------------------------------------
export default function App() {
  const [nodes, setNodes, onNodesChange] = useNodesState([]);
  const [edges, setEdges, onEdgesChange] = useEdgesState([]);
  const [graphData, setGraphData] = useState(null);
  const [selectedModels, setSelectedModels] = useState([]);
  const [isRunning, setIsRunning] = useState(false);
  const [log, setLog] = useState([]);
  const [featureStates, setFeatureStates] = useState({});
  const [metrics, setMetrics] = useState({
    elapsedMs: 0,
    featuresCompleted: 0,
    featuresTotal: 0,
    cacheHits: 0,
    cacheMisses: 0,
  });
  const [modelResults, setModelResults] = useState({});
  const [backendOk, setBackendOk] = useState(null); // null=unknown, true, false
  const [executionCount, setExecutionCount] = useState(0);
  const [showShortcuts, setShowShortcuts] = useState(false);
  const [executionHistory, setExecutionHistory] = useState([]);
  const sseRef = useRef(null);
  const flowRef = useRef(null);

  // Toast system
  const { toasts, addToast, removeToast } = useToast();

  // -----------------------------------------------------------------------
  // Load graph on mount
  // -----------------------------------------------------------------------
  useEffect(() => {
    fetch(`${API_BASE}/graph`)
      .then(r => r.json())
      .then(data => {
        setGraphData(data);
        setBackendOk(true);
        const initNodes = buildInitialNodes(data.nodes);
        const initEdges = buildEdges(data.edges);
        setNodes(initNodes);
        setEdges(initEdges);
        setSelectedModels(data.models || []);
        setMetrics(m => ({ ...m, featuresTotal: data.nodes.length }));
        addToast('success', 'Connected', `Loaded ${data.nodes.length} features, ${data.models.length} models`);
      })
      .catch(() => {
        setBackendOk(false);
        addToast('error', 'Connection Failed', 'Run python dashboard_server.py to start');
      });
  }, []);

  // -----------------------------------------------------------------------
  // Update a node's state/data
  // -----------------------------------------------------------------------
  const updateNodeState = useCallback((featureId, patch) => {
    setNodes(nds =>
      nds.map(n =>
        n.id === featureId ? { ...n, data: { ...n.data, ...patch } } : n
      )
    );
  }, []);

  // Update edge animated state when feature is RUNNING
  const updateEdgeAnimation = useCallback((featureId, animated) => {
    setEdges(eds =>
      eds.map(e =>
        e.target === featureId
          ? {
              ...e,
              animated,
              style: {
                ...e.style,
                stroke: animated ? 'var(--state-running)' : 'rgba(61,74,100,0.30)',
                strokeWidth: animated ? 2.5 : 2,
              },
              markerEnd: {
                ...e.markerEnd,
                color: animated ? 'var(--state-running)' : 'rgba(61,74,100,0.40)',
              },
            }
          : e
      )
    );
  }, []);

  // -----------------------------------------------------------------------
  // Handle SSE events
  // -----------------------------------------------------------------------
  const handleEvent = useCallback((evt) => {
    const { type, data, ts } = evt;

    if (type === 'connected') return;
    if (type === 'stream_end') return;

    if (type === 'execution_start') {
      // Reset all node states
      setNodes(nds => nds.map(n => ({
        ...n,
        data: { ...n.data, state: 'PENDING', elapsedMs: null, cacheHit: false }
      })));
      setEdges(eds => eds.map(e => ({
        ...e,
        animated: false,
        style: { ...e.style, stroke: 'rgba(61,74,100,0.30)', strokeWidth: 2 },
        markerEnd: { ...e.markerEnd, color: 'rgba(61,74,100,0.40)' },
      })));
      setFeatureStates({});
      setModelResults({});
      setMetrics(m => ({ ...m, elapsedMs: 0, featuresCompleted: 0, cacheHits: 0, cacheMisses: 0 }));
      addToast('warning', 'Execution Started', `Computing ${data.features.length} features across ${data.layers.length} layers`);
    }

    if (type === 'feature_update') {
      const { feature_id, state, elapsed_ms, cache_hit } = data;

      updateNodeState(feature_id, {
        state,
        elapsedMs: elapsed_ms || null,
        cacheHit: cache_hit,
      });

      // Animate incoming edges when RUNNING, stop when done
      if (state === 'RUNNING') {
        updateEdgeAnimation(feature_id, true);
      } else {
        updateEdgeAnimation(feature_id, false);
        if (state === 'COMPLETED' || cache_hit) {
          // Turn completed edges green / blue
          setEdges(eds => eds.map(e =>
            e.target === feature_id
              ? {
                  ...e,
                  style: {
                    ...e.style,
                    stroke: cache_hit ? 'var(--state-cached)' : 'var(--state-completed)',
                    strokeWidth: 2,
                  },
                  markerEnd: {
                    ...e.markerEnd,
                    color: cache_hit ? 'var(--state-cached)' : 'var(--state-completed)',
                  },
                }
              : e
          ));
        }
      }

      setFeatureStates(prev => ({
        ...prev,
        [feature_id]: { state, elapsedMs: elapsed_ms, cacheHit: cache_hit },
      }));

      // Toast for cache hits and completions
      if (cache_hit) {
        addToast('cached', 'Cache Hit', `${feature_id.replace(/_/g, ' ')} — ${elapsed_ms}ms`);
      }

      if (state === 'COMPLETED' || cache_hit) {
        setMetrics(m => ({ ...m, featuresCompleted: m.featuresCompleted + 1 }));
      }
    }

    if (type === 'execution_complete') {
      setIsRunning(false);
      setMetrics(m => ({
        ...m,
        elapsedMs: data.elapsed_ms,
        cacheHits: data.cache_hits,
        cacheMisses: data.cache_misses,
      }));
      setModelResults(data.model_results || {});
      setExecutionCount(c => {
        const newCount = c + 1;
        // Push to history (keep last 8 runs)
        setExecutionHistory(prev => [
          ...prev.slice(-7),
          {
            id: newCount,
            elapsedMs: data.elapsed_ms,
            cacheHits: data.cache_hits,
            cacheMisses: data.cache_misses,
            modelResults: data.model_results || {},
            ts: Date.now(),
          },
        ]);
        return newCount;
      });

      const modelCount = Object.keys(data.model_results || {}).length;
      const successCount = Object.values(data.model_results || {}).filter(s => s === 'SUCCESS').length;
      addToast(
        successCount === modelCount ? 'success' : 'warning',
        'Execution Complete',
        `${data.elapsed_ms}ms — ${data.cache_hits} cache hits, ${successCount}/${modelCount} models succeeded`
      );
    }

    // Append to log
    const entry = makeLogEntry(type, { data, ts });
    if (entry) {
      setLog(prev => [...prev, entry]);
    }
  }, [updateNodeState, updateEdgeAnimation, addToast]);

  // -----------------------------------------------------------------------
  // Trigger execution
  // -----------------------------------------------------------------------
  const handleRun = useCallback(() => {
    if (isRunning || selectedModels.length === 0) return;
    setIsRunning(true);
    setLog([]);

    fetch(`${API_BASE}/trigger`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ models: selectedModels }),
    }).then(() => {
      // Open SSE stream
      if (sseRef.current) sseRef.current.close();
      const es = new EventSource(`${API_BASE}/execute`);
      sseRef.current = es;

      es.onmessage = (e) => {
        try {
          const evt = JSON.parse(e.data);
          handleEvent(evt);
        } catch { /* ignore */ }
      };

      es.onerror = () => {
        es.close();
        setIsRunning(false);
      };
    }).catch(() => {
      setIsRunning(false);
      addToast('error', 'Execution Failed', 'Could not connect to backend');
    });
  }, [isRunning, selectedModels, handleEvent, addToast]);

  const handleReset = useCallback(() => {
    if (sseRef.current) sseRef.current.close();
    setIsRunning(false);
    setLog([]);
    setFeatureStates({});
    setModelResults({});
    setMetrics(m => ({ ...m, elapsedMs: 0, featuresCompleted: 0, cacheHits: 0, cacheMisses: 0 }));
    setNodes(nds => nds.map(n => ({
      ...n,
      data: { ...n.data, state: 'PENDING', elapsedMs: null, cacheHit: false }
    })));
    setEdges(eds => eds.map(e => ({
      ...e, animated: false,
      style: { stroke: 'rgba(61,74,100,0.30)', strokeWidth: 2 },
      markerEnd: { ...e.markerEnd, color: 'rgba(61,74,100,0.40)' },
    })));
    addToast('info', 'Reset', 'Execution state cleared');
  }, [addToast]);

  const toggleModel = useCallback((mid) => {
    setSelectedModels(prev =>
      prev.includes(mid) ? prev.filter(m => m !== mid) : [...prev, mid]
    );
  }, []);

  // -----------------------------------------------------------------------
  // Keyboard shortcuts
  // -----------------------------------------------------------------------
  useEffect(() => {
    const handleKeyDown = (e) => {
      // Don't trigger when typing in inputs
      if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return;

      if (e.key === ' ' && !e.ctrlKey && !e.metaKey) {
        e.preventDefault();
        handleRun();
      }
      if (e.key === 'r' && !e.ctrlKey && !e.metaKey) {
        e.preventDefault();
        handleReset();
      }
      if (e.key === '?') {
        setShowShortcuts(prev => !prev);
      }
      if (e.key === 'Escape') {
        setShowShortcuts(false);
      }
      if (e.key === 'f' && !e.ctrlKey && !e.metaKey) {
        e.preventDefault();
        if (flowRef.current) {
          flowRef.current.fitView({ padding: 0.28, duration: 400 });
        }
      }
    };

    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [handleRun, handleReset]);

  const modelDefs = useMemo(() => {
    if (!graphData) return [];
    const FEAT_MAP = {
      M1_player_predictor:  ['dream_team_score'],
      M2_match_analyzer:    ['win_probability'],
      M3_fantasy_optimizer: ['mom_probability', 'dream_team_score'],
    };
    return (graphData.models || []).map(m => ({
      id: m,
      label: m.replace(/^M\d_/, '').replace(/_/g,' '),
      features: FEAT_MAP[m] || [],
    }));
  }, [graphData]);

  // Compute distinct layers for graph labels
  const layerPositions = useMemo(() => {
    if (!graphData) return [];
    const layers = {};
    graphData.nodes.forEach(n => {
      if (!layers[n.layer]) layers[n.layer] = [];
      layers[n.layer].push(n);
    });
    return Object.keys(layers).map(l => ({
      layer: parseInt(l),
      x: LAYER_X[l] ?? (parseInt(l) * 300 + 120),
    }));
  }, [graphData]);

  // Compute running stats for the overlay
  const runningCount = useMemo(() => {
    return Object.values(featureStates).filter(f =>
      f.state === 'RUNNING' && !f.cacheHit
    ).length;
  }, [featureStates]);

  // Track elapsed time during execution
  const [liveElapsed, setLiveElapsed] = useState(0);
  const startTimeRef = useRef(null);

  // Stable ambient particle positions (computed once on mount)
  const ambientDots = useMemo(() => (
    Array.from({ length: 18 }, () => ({
      left:     `${Math.random() * 100}%`,
      top:      `${Math.random() * 100}%`,
      delay:    `${(Math.random() * 8).toFixed(2)}s`,
      duration: `${(6 + Math.random() * 8).toFixed(2)}s`,
      size:     `${(2 + Math.random() * 3).toFixed(1)}px`,
      opacity:  +(0.1 + Math.random() * 0.15).toFixed(3),
    }))
  ), []); // eslint-disable-line react-hooks/exhaustive-deps


  useEffect(() => {
    if (isRunning) {
      startTimeRef.current = Date.now();
      const tick = setInterval(() => {
        setLiveElapsed(Date.now() - startTimeRef.current);
      }, 100);
      return () => clearInterval(tick);
    } else {
      setLiveElapsed(0);
      startTimeRef.current = null;
    }
  }, [isRunning]);

  // -----------------------------------------------------------------------
  // Render
  // -----------------------------------------------------------------------
  return (
    <div className={`app-shell ${isRunning ? 'shell-running' : ''}`}>
      {/* ================================================================
          Header
          ================================================================ */}
      <header className="app-header">
        <div className="header-left">
          <div className="header-logo">
            <div className="logo-icon">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="white" strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round">
                <circle cx="12" cy="12" r="1.5"/>
                <circle cx="5" cy="6" r="1.5"/>
                <circle cx="19" cy="6" r="1.5"/>
                <circle cx="5" cy="18" r="1.5"/>
                <circle cx="19" cy="18" r="1.5"/>
                <line x1="5" y1="7.5" x2="11" y2="11"/>
                <line x1="19" y1="7.5" x2="13" y2="11"/>
                <line x1="12" y1="13.5" x2="5" y2="16.5"/>
                <line x1="12" y1="13.5" x2="19" y2="16.5"/>
              </svg>
            </div>
            <span className="header-title">Cricket Analytics Engine</span>
          </div>
          <div className="header-sep" />
          <span className="header-subtitle">Real-time Player & Match Prediction Pipeline</span>
          {executionCount > 0 && (
            <>
              <div className="header-sep" />
              <span className="header-run-count">
                {executionCount} run{executionCount !== 1 ? 's' : ''}
              </span>
            </>
          )}
          {isRunning && (
            <>
              <div className="header-sep" />
              <span className="header-elapsed">
                ⏱ {(liveElapsed / 1000).toFixed(1)}s
              </span>
            </>
          )}
        </div>

        <div className="header-right">
          {backendOk === false && (
            <span className="backend-warn">
              ⚠ Backend offline
            </span>
          )}
          {backendOk === true && !isRunning && (
            <span className="backend-ok">
              ● Connected
            </span>
          )}
          {isRunning
            ? <div className="live-badge"><div className="live-dot" />LIVE</div>
            : <div className="idle-badge">● IDLE</div>
          }
          <button
            className="btn btn-ghost shortcut-hint-btn"
            onClick={() => setShowShortcuts(prev => !prev)}
            title="Keyboard shortcuts (?)"
            id="shortcuts-btn"
          >
            ⌨
          </button>
          <button
            className="btn btn-ghost"
            onClick={handleReset}
            disabled={isRunning}
            id="reset-btn"
          >
            ↺ Reset
          </button>
          <button
            className="btn btn-primary"
            onClick={handleRun}
            disabled={isRunning || selectedModels.length === 0 || backendOk === false}
            id="run-btn"
          >
            {isRunning ? '⟳ Running…' : '▶ Execute'}
          </button>
        </div>
      </header>

      {/* ================================================================
          Graph Canvas
          ================================================================ */}
      {/* ================================================================
          Left Sidebar
          ================================================================ */}
      <aside className="sidebar">
        {/* Model Selector */}
        <div className="panel">
          <div className="panel-header">
            <span className="panel-icon">🏏</span>
            <span className="panel-title">Cricket Models</span>
            {selectedModels.length > 0 && (
              <span className="model-count-badge">{selectedModels.length} selected</span>
            )}
          </div>
          <div className="model-chips">
            {modelDefs.length === 0 ? (
              <div className="empty-hint"><span>Loading…</span></div>
            ) : (
              modelDefs.map(m => (
                <div
                  key={m.id}
                  className={`model-chip ${selectedModels.includes(m.id) ? 'selected' : ''}`}
                  onClick={() => !isRunning && toggleModel(m.id)}
                  style={{ cursor: isRunning ? 'not-allowed' : 'pointer' }}
                  id={`model-${m.id}`}
                >
                  <div className="chip-check">
                    {selectedModels.includes(m.id)
                      ? <span className="check-on">✓</span>
                      : <span className="check-off" />
                    }
                  </div>
                  <div className="chip-info">
                    <span className="chip-label">{m.label}</span>
                    <span className="chip-badge">{m.features.join(', ')}</span>
                  </div>
                </div>
              ))
            )}
          </div>
        </div>

        {/* Metrics */}
        <MetricsPanel metrics={metrics} modelResults={modelResults} />

        {/* Execution History */}
        <ExecutionHistory history={executionHistory} />

        {/* Observability — Micrometer + OpenTelemetry panel */}
        <ObservabilityPanel isRunning={isRunning} />

        {/* Status */}
        <StatusPanel log={log} featureStates={featureStates} />
      </aside>

      <main className="graph-area">
        {/* Ambient floating particles — stable positions via memo */}
        <div className="ambient-particles" aria-hidden="true">
          {ambientDots.map((dot, i) => (
            <div
              key={i}
              className="ambient-dot"
              style={{
                left: dot.left,
                top: dot.top,
                animationDelay: dot.delay,
                animationDuration: dot.duration,
                '--dot-size': dot.size,
                '--dot-opacity': dot.opacity,
              }}
            />
          ))}
        </div>

        <ReactFlow
          ref={flowRef}
          nodes={nodes}
          edges={edges}
          onNodesChange={onNodesChange}
          onEdgesChange={onEdgesChange}
          nodeTypes={NODE_TYPES}
          edgeTypes={EDGE_TYPES}
          fitView
          fitViewOptions={{ padding: 0.28 }}
          minZoom={0.3}
          maxZoom={2}
          proOptions={{ hideAttribution: true }}
        >
          <Background
            variant={BackgroundVariant.Dots}
            gap={28}
            size={1}
            color="rgba(255,255,255,0.04)"
          />
          <Controls
            style={{ bottom: 20, left: 20 }}
            showInteractive={false}
          />
          <MiniMap
            style={{ width: 200, height: 120, zIndex: 100 }}
            position="bottom-right"
            nodeColor={(n) => {
              const s = n.data?.cacheHit ? 'CACHED' : (n.data?.state || 'PENDING');
              return {
                PENDING:   '#3d4a64',
                RUNNING:   '#eab308',
                COMPLETED: '#22c55e',
                CACHED:    '#3b82f6',
                FAILED:    '#ef4444',
                CANCELLED: '#6b7280',
              }[s] || '#3d4a64';
            }}
          />

          {/* Layer labels overlaid on the graph */}
          <Panel position="bottom-center" className="layer-labels-panel">
            <div className="layer-labels-row">
              {layerPositions.map(lp => {
                const info = LAYER_LABELS[lp.layer] || { label: `LAYER ${lp.layer}`, sub: '', icon: '◇' };
                return (
                  <div key={lp.layer} className="layer-chip">
                    <span className="layer-chip-icon">{info.icon}</span>
                    <span className="layer-chip-label">{info.label}</span>
                    <span className="layer-chip-sub">{info.sub}</span>
                  </div>
                );
              })}
            </div>
          </Panel>

          {/* Stats bar overlay when running */}
          {isRunning && runningCount > 0 && (
            <Panel position="top-center" style={{ marginTop: 12 }}>
              <div className="stats-bar">
                <div className="stat-item">
                  <span className="stat-icon">⚡</span>
                  <span className="stat-label">Active</span>
                  <span className="stat-value" style={{ color: 'var(--state-running)' }}>
                    {runningCount}
                  </span>
                </div>
                <div className="stat-item">
                  <span className="stat-icon">✓</span>
                  <span className="stat-label">Done</span>
                  <span className="stat-value" style={{ color: 'var(--state-completed)' }}>
                    {metrics.featuresCompleted}
                  </span>
                </div>
                <div className="stat-item">
                  <span className="stat-icon">⏱</span>
                  <span className="stat-label">Elapsed</span>
                  <span className="stat-value">
                    {(liveElapsed / 1000).toFixed(1)}s
                  </span>
                </div>
                <div className="stat-item" style={{ borderRight: 'none' }}>
                  <span className="stat-icon">📊</span>
                  <span className="stat-label">Progress</span>
                  <span className="stat-value">
                    {metrics.featuresCompleted}/{metrics.featuresTotal}
                  </span>
                </div>
              </div>
            </Panel>
          )}

          {/* Connection status overlays */}
          {backendOk === null && (
            <div className="graph-overlay">
              <div className="overlay-spinner" />
              <span>Connecting to backend…</span>
            </div>
          )}
          {backendOk === false && (
            <div className="graph-overlay">
              <span className="overlay-icon">⚡</span>
              <span>
                Run <code className="overlay-code">python dashboard_server.py</code> to start the backend
              </span>
              <span className="overlay-hint">
                The backend serves the DAG structure and streams execution events via SSE
              </span>
            </div>
          )}
        </ReactFlow>
      </main>

      {/* Toast notifications */}
      <ToastContainer toasts={toasts} onDismiss={removeToast} />

      {/* Keyboard shortcuts panel */}
      <KeyboardShortcuts
        visible={showShortcuts}
        onClose={() => setShowShortcuts(false)}
      />
    </div>
  );
}
