import React, { memo, useState, useEffect, useRef } from 'react';
import { Handle, Position } from '@xyflow/react';

const STATE_COLORS = {
  PENDING:   '#3d4a64',
  RUNNING:   '#eab308',
  COMPLETED: '#22c55e',
  CACHED:    '#3b82f6',
  FAILED:    '#ef4444',
  CANCELLED: '#6b7280',
};

const STATE_ICONS = {
  PENDING:   '○',
  COMPLETED: '✓',
  CACHED:    '⚡',
  FAILED:    '✗',
  CANCELLED: '⊘',
};

const STATE_LABELS = {
  PENDING:   'Waiting for dependencies',
  RUNNING:   'Computing feature…',
  COMPLETED: 'Successfully computed',
  CACHED:    'Served from cache',
  FAILED:    'Execution failed',
  CANCELLED: 'Cancelled by upstream',
};

const LAYER_LABELS = ['Source', 'Transform', 'Aggregate'];
const LAYER_ICONS  = ['◉', '◈', '◆'];
const LAYER_COLORS = ['#22d3ee', '#a78bfa', '#fb923c'];

// ── Animated SVG progress ring ─────────────────────────────
function ProgressRing({ color, size = 22 }) {
  const r = (size - 3) / 2;
  const circ = 2 * Math.PI * r;
  const [dashOffset, setDashOffset] = useState(circ);

  useEffect(() => {
    // Animate ring sweeping around in a loop
    let start = null;
    let handle;
    const PERIOD = 1600; // ms per full rotation sweep

    function tick(ts) {
      if (!start) start = ts;
      const elapsed = (ts - start) % PERIOD;
      // Goes from full gap → full fill → full gap  (ease in-out)
      const progress = elapsed / PERIOD;
      // Triangle wave: 0→0.5 fill up, 0.5→1 fill down
      const fill = progress < 0.5 ? progress * 2 : 2 - progress * 2;
      setDashOffset(circ * (1 - fill * 0.8 - 0.1)); // keep 10%–90% range
      handle = requestAnimationFrame(tick);
    }
    handle = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(handle);
  }, [circ]);

  return (
    <svg
      width={size}
      height={size}
      style={{ transform: 'rotate(-90deg)', display: 'block' }}
    >
      {/* Background ring */}
      <circle
        cx={size / 2} cy={size / 2} r={r}
        fill="none"
        stroke={`${color}18`}
        strokeWidth={2}
      />
      {/* Animated arc */}
      <circle
        cx={size / 2} cy={size / 2} r={r}
        fill="none"
        stroke={color}
        strokeWidth={2}
        strokeLinecap="round"
        strokeDasharray={circ}
        strokeDashoffset={dashOffset}
        style={{ filter: `drop-shadow(0 0 3px ${color})` }}
      />
    </svg>
  );
}

// ── Tooltip safe-position hook ─────────────────────────────
function useTooltipSide(nodeRef) {
  const [side, setSide] = useState('top'); // 'top' | 'bottom'
  useEffect(() => {
    if (!nodeRef.current) return;
    const rect = nodeRef.current.getBoundingClientRect();
    const spaceAbove = rect.top;
    setSide(spaceAbove < 160 ? 'bottom' : 'top');
  }, [nodeRef]);
  return side;
}

function FeatureNode({ data }) {
  const { label, featureId, state = 'PENDING', elapsedMs, layer, cacheHit } = data;
  const [hovered, setHovered] = useState(false);
  const nodeRef = useRef(null);
  const tooltipSide = useTooltipSide(nodeRef);

  const displayState = cacheHit ? 'CACHED' : state;
  const stateClass   = `state-${displayState.toLowerCase()}`;
  const color        = STATE_COLORS[displayState] || STATE_COLORS.PENDING;
  const layerColor   = LAYER_COLORS[layer] || '#64748b';

  const tooltipStyle = tooltipSide === 'bottom'
    ? { top: 'calc(100% + 10px)', bottom: 'auto' }
    : { bottom: 'calc(100% + 10px)', top: 'auto' };

  const arrowStyle = tooltipSide === 'bottom'
    ? { top: -6, bottom: 'auto', borderBottomColor: 'var(--border-bright)', borderTopColor: 'transparent' }
    : { bottom: -6, top: 'auto', borderTopColor: 'var(--border-bright)', borderBottomColor: 'transparent' };

  return (
    <div
      ref={nodeRef}
      className={`feature-node ${stateClass}`}
      onMouseEnter={() => setHovered(true)}
      onMouseLeave={() => setHovered(false)}
    >
      {/* Target edge handle */}
      <Handle
        type="target"
        position={Position.Left}
        style={{
          background: color,
          width: 9,
          height: 9,
          border: '2.5px solid var(--bg-card)',
          boxShadow: `0 0 6px ${color}55`,
        }}
      />

      {/* ── Tooltip ─────────────────────────────────────── */}
      {hovered && (
        <div
          className="node-tooltip"
          style={{ left: '50%', transform: 'translateX(-50%)', ...tooltipStyle }}
        >
          {/* Tooltip arrow */}
          <div
            style={{
              position: 'absolute',
              left: '50%',
              transform: 'translateX(-50%)',
              width: 0,
              height: 0,
              border: '6px solid transparent',
              ...arrowStyle,
            }}
          />

          <div style={{ fontWeight: 700, color: 'var(--text-primary)', marginBottom: 4, fontSize: 12, letterSpacing: '-0.2px' }}>
            {label}
          </div>
          <div style={{ color: 'var(--text-dimmed)', fontSize: 9, marginBottom: 8, fontFamily: 'JetBrains Mono, monospace', letterSpacing: '0.3px' }}>
            {featureId}
          </div>

          <div style={{ display: 'flex', gap: 12, fontSize: 9, padding: '6px 8px', background: 'rgba(255,255,255,0.03)', borderRadius: 6, marginBottom: 4 }}>
            <span>
              <span style={{ color: 'var(--text-dimmed)' }}>Layer </span>
              <span style={{ color: layerColor, fontWeight: 600, fontFamily: 'Space Grotesk, sans-serif' }}>
                {LAYER_LABELS[layer] || `L${layer}`}
              </span>
            </span>
            <span style={{ width: 1, background: 'var(--border-subtle)' }} />
            <span>
              <span style={{ color: 'var(--text-dimmed)' }}>Status </span>
              <span style={{ color, fontWeight: 600 }}>{displayState}</span>
            </span>
          </div>

          {elapsedMs != null && (
            <div style={{ fontSize: 9, marginTop: 4, display: 'flex', alignItems: 'center', gap: 6 }}>
              <span style={{ color: 'var(--text-dimmed)' }}>⏱ Time</span>
              <span style={{ color: 'var(--accent-orange)', fontFamily: 'JetBrains Mono, monospace', fontWeight: 600 }}>
                {elapsedMs}ms
              </span>
            </div>
          )}

          <div style={{ fontSize: 8, color: 'var(--text-dimmed)', marginTop: 6, fontStyle: 'italic', borderTop: '1px solid var(--border-subtle)', paddingTop: 6 }}>
            {STATE_LABELS[displayState]}
          </div>
        </div>
      )}

      {/* ── Node Header ─────────────────────────────────── */}
      <div className="node-header">
        <div
          className="node-icon"
          style={{
            background: `${color}15`,
            border: `1.5px solid ${color}40`,
            boxShadow: `0 0 8px ${color}15`,
          }}
        >
          {displayState === 'RUNNING'
            ? <ProgressRing color={color} size={22} />
            : (
              <span style={{ color, fontSize: 11, lineHeight: 1 }}>
                {STATE_ICONS[displayState]}
              </span>
            )
          }
        </div>
        <span className="node-label">{label}</span>
      </div>

      {/* ── Feature ID (monospaced) ──────────────────────── */}
      <div className="node-id">{featureId}</div>

      {/* ── Metadata Row ────────────────────────────────── */}
      <div className="node-meta">
        <span className={`node-badge badge-${displayState.toLowerCase()}`}>
          {cacheHit && <span style={{ marginRight: 2 }}>⚡</span>}
          {displayState}
        </span>
        {elapsedMs != null && (
          <span className="node-time">{elapsedMs}ms</span>
        )}
        {layer !== undefined && (
          <span className="node-layer-tag" style={{ color: layerColor }}>
            {LAYER_ICONS[layer] || '◇'} {LAYER_LABELS[layer] || `L${layer}`}
          </span>
        )}
      </div>

      {/* ── Shimmer progress bar (RUNNING state) ────────── */}
      {displayState === 'RUNNING' && (
        <div className="node-progress">
          <div className="node-progress-bar" />
        </div>
      )}

      {/* ── Completion flash overlay ─────────────────────── */}
      {(displayState === 'COMPLETED' || displayState === 'CACHED') && (
        <div className="node-completion-flash" />
      )}

      {/* Source edge handle */}
      <Handle
        type="source"
        position={Position.Right}
        style={{
          background: color,
          width: 9,
          height: 9,
          border: '2.5px solid var(--bg-card)',
          boxShadow: `0 0 6px ${color}55`,
        }}
      />
    </div>
  );
}

export default memo(FeatureNode);
