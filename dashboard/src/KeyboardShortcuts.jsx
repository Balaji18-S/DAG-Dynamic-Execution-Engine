import React, { useState, useEffect } from 'react';

/**
 * KeyboardShortcuts — Shows available keyboard shortcuts as a floating panel.
 * Toggle with '?' key.
 */
export default function KeyboardShortcuts({ visible, onClose }) {
  if (!visible) return null;

  const shortcuts = [
    { key: 'Space', action: 'Execute DAG', icon: '▶' },
    { key: 'R', action: 'Reset execution', icon: '↺' },
    { key: 'F', action: 'Fit view', icon: '⊞' },
    { key: '?', action: 'Toggle shortcuts', icon: '⌨' },
    { key: 'Esc', action: 'Close panel', icon: '✕' },
  ];

  return (
    <div className="shortcuts-overlay" onClick={onClose}>
      <div className="shortcuts-panel" onClick={e => e.stopPropagation()}>
        <div className="shortcuts-header">
          <span className="shortcuts-icon">⌨</span>
          <span className="shortcuts-title">Keyboard Shortcuts</span>
          <button className="shortcuts-close" onClick={onClose}>✕</button>
        </div>
        <div className="shortcuts-list">
          {shortcuts.map(s => (
            <div className="shortcut-row" key={s.key}>
              <span className="shortcut-action">
                <span className="shortcut-action-icon">{s.icon}</span>
                {s.action}
              </span>
              <kbd className="shortcut-key">{s.key}</kbd>
            </div>
          ))}
        </div>
        <div className="shortcuts-footer">
          Press <kbd>?</kbd> to toggle this panel
        </div>
      </div>
    </div>
  );
}
