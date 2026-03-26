import React, { useState, useCallback, useRef, useEffect } from 'react';

/**
 * Toast Notification System — Animated notifications for execution events.
 * Appears from the bottom-left corner with slide-in and auto-dismiss.
 */

const TOAST_DURATION = 3500;
const MAX_TOASTS = 4;

const TOAST_CONFIGS = {
  success: {
    icon: '✓',
    gradient: 'linear-gradient(135deg, rgba(34,197,94,0.15), rgba(34,197,94,0.05))',
    border: 'rgba(34,197,94,0.3)',
    iconBg: 'rgba(34,197,94,0.15)',
    iconColor: '#22c55e',
    glow: '0 0 20px rgba(34,197,94,0.15)',
  },
  info: {
    icon: 'ℹ',
    gradient: 'linear-gradient(135deg, rgba(59,130,246,0.15), rgba(59,130,246,0.05))',
    border: 'rgba(59,130,246,0.3)',
    iconBg: 'rgba(59,130,246,0.15)',
    iconColor: '#3b82f6',
    glow: '0 0 20px rgba(59,130,246,0.15)',
  },
  warning: {
    icon: '⚡',
    gradient: 'linear-gradient(135deg, rgba(234,179,8,0.15), rgba(234,179,8,0.05))',
    border: 'rgba(234,179,8,0.3)',
    iconBg: 'rgba(234,179,8,0.15)',
    iconColor: '#eab308',
    glow: '0 0 20px rgba(234,179,8,0.15)',
  },
  error: {
    icon: '✗',
    gradient: 'linear-gradient(135deg, rgba(239,68,68,0.15), rgba(239,68,68,0.05))',
    border: 'rgba(239,68,68,0.3)',
    iconBg: 'rgba(239,68,68,0.15)',
    iconColor: '#ef4444',
    glow: '0 0 20px rgba(239,68,68,0.15)',
  },
  cached: {
    icon: '⚡',
    gradient: 'linear-gradient(135deg, rgba(34,211,238,0.15), rgba(34,211,238,0.05))',
    border: 'rgba(34,211,238,0.3)',
    iconBg: 'rgba(34,211,238,0.15)',
    iconColor: '#22d3ee',
    glow: '0 0 20px rgba(34,211,238,0.15)',
  },
};

let toastIdCounter = 0;

export function useToast() {
  const [toasts, setToasts] = useState([]);
  const timersRef = useRef({});

  const removeToast = useCallback((id) => {
    setToasts(prev => prev.map(t =>
      t.id === id ? { ...t, exiting: true } : t
    ));
    setTimeout(() => {
      setToasts(prev => prev.filter(t => t.id !== id));
    }, 300);
  }, []);

  const addToast = useCallback((type, title, message) => {
    const id = ++toastIdCounter;
    const toast = { id, type, title, message, exiting: false, createdAt: Date.now() };

    setToasts(prev => {
      const next = [...prev, toast];
      // Trim old toasts
      if (next.length > MAX_TOASTS) {
        const removed = next.shift();
        if (removed && timersRef.current[removed.id]) {
          clearTimeout(timersRef.current[removed.id]);
          delete timersRef.current[removed.id];
        }
      }
      return next;
    });

    timersRef.current[id] = setTimeout(() => {
      removeToast(id);
      delete timersRef.current[id];
    }, TOAST_DURATION);

    return id;
  }, [removeToast]);

  // Cleanup on unmount
  useEffect(() => {
    return () => {
      Object.values(timersRef.current).forEach(clearTimeout);
    };
  }, []);

  return { toasts, addToast, removeToast };
}

export function ToastContainer({ toasts, onDismiss }) {
  return (
    <div className="toast-container">
      {toasts.map((toast, index) => {
        const config = TOAST_CONFIGS[toast.type] || TOAST_CONFIGS.info;
        return (
          <div
            key={toast.id}
            className={`toast-item ${toast.exiting ? 'toast-exit' : 'toast-enter'}`}
            style={{
              background: config.gradient,
              borderColor: config.border,
              boxShadow: `${config.glow}, 0 8px 32px rgba(0,0,0,0.4)`,
              '--toast-index': index,
            }}
            onClick={() => onDismiss(toast.id)}
          >
            <div
              className="toast-icon-wrap"
              style={{
                background: config.iconBg,
                color: config.iconColor,
                boxShadow: `0 0 12px ${config.iconColor}40`,
              }}
            >
              {config.icon}
            </div>
            <div className="toast-content">
              <div className="toast-title">{toast.title}</div>
              {toast.message && (
                <div className="toast-message">{toast.message}</div>
              )}
            </div>
            <div className="toast-progress">
              <div
                className="toast-progress-bar"
                style={{
                  background: config.iconColor,
                  animationDuration: `${TOAST_DURATION}ms`,
                }}
              />
            </div>
          </div>
        );
      })}
    </div>
  );
}
