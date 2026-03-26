import React from 'react';
import { BaseEdge, getSmoothStepPath } from '@xyflow/react';

/**
 * AnimatedEdge — Custom edge component with flowing energy particles
 * during execution. Shows directional particle flow when edges are animated.
 */
export default function AnimatedEdge({
  id,
  sourceX,
  sourceY,
  targetX,
  targetY,
  sourcePosition,
  targetPosition,
  style = {},
  markerEnd,
  data,
}) {
  const [edgePath] = getSmoothStepPath({
    sourceX,
    sourceY,
    targetX,
    targetY,
    sourcePosition,
    targetPosition,
    borderRadius: 16,
  });

  const isAnimated = style?.strokeWidth > 2 || style?.stroke?.includes('running');
  const isCompleted = style?.stroke?.includes('completed') || style?.stroke?.includes('22c55e');
  const isCached = style?.stroke?.includes('cached') || style?.stroke?.includes('3b82f6');

  // Determine glow color based on state
  let glowColor = 'rgba(61,74,100,0.0)';
  let particleColor = '#eab308';
  if (isAnimated) {
    glowColor = 'rgba(234,179,8,0.25)';
    particleColor = '#eab308';
  } else if (isCompleted) {
    glowColor = 'rgba(34,197,94,0.15)';
    particleColor = '#22c55e';
  } else if (isCached) {
    glowColor = 'rgba(59,130,246,0.15)';
    particleColor = '#3b82f6';
  }

  return (
    <>
      {/* Glow path underneath */}
      {(isAnimated || isCompleted || isCached) && (
        <path
          d={edgePath}
          fill="none"
          stroke={glowColor}
          strokeWidth={8}
          style={{
            filter: `blur(4px)`,
            transition: 'all 0.4s ease',
          }}
        />
      )}

      {/* Main edge path */}
      <BaseEdge
        id={id}
        path={edgePath}
        style={{
          ...style,
          transition: 'stroke 0.4s ease, stroke-width 0.4s ease',
        }}
        markerEnd={markerEnd}
      />

      {/* Animated particle dots flowing along the edge during RUNNING */}
      {isAnimated && (
        <>
          <circle r="3" fill={particleColor} filter={`drop-shadow(0 0 4px ${particleColor})`}>
            <animateMotion
              dur="1.2s"
              repeatCount="indefinite"
              path={edgePath}
            />
          </circle>
          <circle r="2" fill={particleColor} opacity="0.6" filter={`drop-shadow(0 0 3px ${particleColor})`}>
            <animateMotion
              dur="1.2s"
              repeatCount="indefinite"
              path={edgePath}
              begin="0.4s"
            />
          </circle>
          <circle r="1.5" fill={particleColor} opacity="0.4">
            <animateMotion
              dur="1.2s"
              repeatCount="indefinite"
              path={edgePath}
              begin="0.8s"
            />
          </circle>
        </>
      )}

      {/* Completion flash — brief particle on completion */}
      {(isCompleted || isCached) && (
        <circle r="2.5" fill={particleColor} opacity="0.5" filter={`drop-shadow(0 0 6px ${particleColor})`}>
          <animateMotion
            dur="0.8s"
            repeatCount="1"
            path={edgePath}
            fill="freeze"
          />
          <animate
            attributeName="opacity"
            values="0.7;0"
            dur="0.8s"
            repeatCount="1"
            fill="freeze"
          />
        </circle>
      )}
    </>
  );
}
