import React, { useEffect, useId, useRef, useState } from 'react';
import MultibuyList, { MultibuyActions } from './MultibuyList';

// The Multibuy list as a toolbar control (eve-036, shared since eve-037): a toggle showing how
// many items are listed, Copy and Clear beside it, and the list itself in a one-column dropdown
// that floats over the page. A click outside it or Escape closes it.
function MultibuyDropdown({ multibuy }) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef(null);
  const dropdownId = useId();

  useEffect(() => {
    if (!open) {
      return undefined;
    }
    function handlePointerDown(event) {
      if (rootRef.current && !rootRef.current.contains(event.target)) {
        setOpen(false);
      }
    }
    function handleKeyDown(event) {
      if (event.key === 'Escape') {
        setOpen(false);
      }
    }
    document.addEventListener('mousedown', handlePointerDown);
    document.addEventListener('keydown', handleKeyDown);
    return () => {
      document.removeEventListener('mousedown', handlePointerDown);
      document.removeEventListener('keydown', handleKeyDown);
    };
  }, [open]);

  return (
    <div className="multibuy-dropdown" ref={rootRef}>
      <button
        type="button"
        className={`multibuy-dropdown__toggle${open ? ' multibuy-dropdown__toggle--open' : ''}`}
        aria-expanded={open}
        aria-controls={dropdownId}
        onClick={() => setOpen((value) => !value)}
      >
        Multibuy list
        <span className="multibuy-dropdown__count">{multibuy.items.length}</span>
        <span aria-hidden="true">{open ? '▴' : '▾'}</span>
      </button>
      <MultibuyActions items={multibuy.items} onClear={multibuy.clear} />
      {open && (
        <div id={dropdownId} className="multibuy-dropdown__panel">
          <MultibuyList
            items={multibuy.items}
            onQuantityChange={multibuy.setQuantity}
            onRemove={multibuy.removeItem}
            onClear={multibuy.clear}
            showActions={false}
            singleColumn
          />
        </div>
      )}
    </div>
  );
}

export default MultibuyDropdown;
