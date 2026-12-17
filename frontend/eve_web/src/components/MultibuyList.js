import React, { useState } from 'react';
import { formatMultibuyList } from '../hooks/useMultibuyList';
import './MultibuyList.css';

// navigator.clipboard only exists in a secure context (https or localhost). The app may be
// deployed over plain http (API_BASE_URL is runtime-configurable, eve-004), so fall back to the
// older selection + execCommand('copy') path there. Rejects if neither path copied the text, so
// the caller can tell the user instead of showing a false "Copied".
function copyText(text) {
  if (navigator.clipboard && navigator.clipboard.writeText) {
    return navigator.clipboard.writeText(text);
  }
  const textarea = document.createElement('textarea');
  textarea.value = text;
  textarea.setAttribute('readonly', '');
  textarea.style.position = 'fixed';
  textarea.style.opacity = '0';
  document.body.appendChild(textarea);
  textarea.select();
  let copied = false;
  try {
    copied = typeof document.execCommand === 'function' && document.execCommand('copy');
  } finally {
    document.body.removeChild(textarea);
  }
  return copied ? Promise.resolve() : Promise.reject(new Error('execCommand copy failed'));
}

// Copy for Multibuy + Clear, plus the copy result. Rendered inside the list on the Market page,
// and next to the list's toggle on the dashboard, so the list can be copied while collapsed.
export function MultibuyActions({ items, onClear, className = '' }) {
  const [copyState, setCopyState] = useState({ phase: 'idle', message: '' });

  if (items.length === 0) {
    return null;
  }

  function handleCopy() {
    const count = items.length;
    copyText(formatMultibuyList(items))
      .then(() => setCopyState({ phase: 'success', message: `Copied ${count} items - paste into Multibuy in game` }))
      .catch(() => setCopyState({ phase: 'error', message: 'Could not copy to the clipboard' }));
  }

  return (
    <div className={`multibuy__actions ${className}`.trim()}>
      <button type="button" className="multibuy__copy-button" onClick={handleCopy}>
        Copy for Multibuy
      </button>
      <button type="button" className="multibuy__clear-button" onClick={onClear}>
        Clear
      </button>
      {copyState.message && (
        <p
          role={copyState.phase === 'error' ? 'alert' : 'status'}
          className={`multibuy__copy-status multibuy__copy-status--${copyState.phase}`}
        >
          {copyState.message}
        </p>
      )}
    </div>
  );
}

// showActions=false leaves Copy/Clear to the caller (the dashboard puts them by its toggle);
// singleColumn stacks the items one per line (the dashboard's dropdown).
function MultibuyList({ items, onQuantityChange, onRemove, onClear, showActions = true, singleColumn = false }) {
  return (
    <section className={`multibuy${singleColumn ? ' multibuy--single-column' : ''}`} aria-label="Multibuy list">
      {showActions && (
        <div className="multibuy__header">
          <h2 className="multibuy__title">Multibuy list</h2>
          <MultibuyActions items={items} onClear={onClear} />
        </div>
      )}
      {items.length === 0 ? (
        <p className="multibuy__empty">Use + on a row to add items.</p>
      ) : (
        <ul className="multibuy__items">
          {items.map((item) => (
            <li key={item.typeId} className="multibuy__item">
              <span className="multibuy__item-name">{item.name}</span>
              <input
                type="number"
                min="1"
                step="1"
                className="multibuy__quantity"
                aria-label={`Quantity of ${item.name}`}
                value={item.quantity}
                onChange={(event) => onQuantityChange(item.typeId, Number(event.target.value))}
              />
              <button
                type="button"
                className="multibuy__remove-button"
                aria-label={`Remove ${item.name}`}
                onClick={() => onRemove(item.typeId)}
              >
                ×
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

export default MultibuyList;
