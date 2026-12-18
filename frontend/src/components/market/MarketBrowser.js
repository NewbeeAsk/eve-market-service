import React, { useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { MIN_SEARCH_LENGTH, searchItems } from '../../market/marketTree';

function ChevronIcon({ open }) {
  return (
    <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" aria-hidden="true">
      <path d={open ? 'm6 9 6 6 6-6' : 'm9 6 6 6-6 6'} />
    </svg>
  );
}

function ItemLink({ item, depth, selected, itemHref }) {
  return (
    <li>
      <Link
        to={itemHref(item.typeId)}
        className={`market-browser__item${selected ? ' market-browser__item--selected' : ''}`}
        style={{ paddingLeft: `${0.6 + depth}rem` }}
        aria-current={selected ? 'page' : undefined}
      >
        {item.name}
      </Link>
    </li>
  );
}

function GroupNode({ node, depth, openIds, onToggle, selectedTypeId, itemHref }) {
  const open = openIds.has(node.id);
  return (
    <li>
      <button
        type="button"
        className="market-browser__group"
        style={{ paddingLeft: `${0.4 + depth}rem` }}
        aria-expanded={open}
        onClick={() => onToggle(node.id)}
      >
        <ChevronIcon open={open} />
        <span>{node.name || '(unnamed group)'}</span>
      </button>
      {open && (
        <ul className="market-browser__list">
          {(node.children || []).map((child) => (
            <GroupNode
              key={child.id}
              node={child}
              depth={depth + 1}
              openIds={openIds}
              onToggle={onToggle}
              selectedTypeId={selectedTypeId}
              itemHref={itemHref}
            />
          ))}
          {(node.items || []).map((item) => (
            <ItemLink key={item.typeId} item={item} depth={depth + 1} selected={item.typeId === selectedTypeId} itemHref={itemHref} />
          ))}
        </ul>
      )}
    </li>
  );
}

// eve-035: the left-hand market browser - a collapsible group tree like the in-game window's
// Browse tab, plus a name search that swaps the tree for a flat result list.
function MarketBrowser({ status, error, tree, itemsById, selectedTypeId, itemHref }) {
  const [query, setQuery] = useState('');
  const [openIds, setOpenIds] = useState(() => new Set());

  // Opening an item by URL (bookmark, reload, search result) unfolds the groups above it.
  useEffect(() => {
    const selected = selectedTypeId !== null ? itemsById.get(selectedTypeId) : undefined;
    if (selected) {
      setOpenIds((current) => {
        if (selected.groupIds.every((id) => current.has(id))) {
          return current;
        }
        const next = new Set(current);
        selected.groupIds.forEach((id) => next.add(id));
        return next;
      });
    }
  }, [selectedTypeId, itemsById]);

  const results = useMemo(() => searchItems(itemsById, query), [itemsById, query]);
  const searching = query.trim().length >= MIN_SEARCH_LENGTH;

  function toggle(id) {
    setOpenIds((current) => {
      const next = new Set(current);
      if (next.has(id)) {
        next.delete(id);
      } else {
        next.add(id);
      }
      return next;
    });
  }

  return (
    <div className="market-browser">
      <label className="market-browser__search-label">
        Search
        <input
          type="search"
          className="market-browser__search"
          placeholder="Item name…"
          value={query}
          onChange={(event) => setQuery(event.target.value)}
        />
      </label>
      {status === 'loading' && (
        <p className="market-browser__muted">Loading market groups… Right after a backend restart this can take a few minutes.</p>
      )}
      {status === 'error' && (
        <p role="alert" className="market-browser__error">
          Could not load market groups: {error}
        </p>
      )}
      {status === 'success' && searching && (
        <nav aria-label="Search results" className="market-browser__scroll">
          {results.length === 0 ? (
            <p className="market-browser__muted">No items match “{query.trim()}”.</p>
          ) : (
            <ul className="market-browser__list">
              {results.map((item) => (
                <ItemLink key={item.typeId} item={item} depth={0} selected={item.typeId === selectedTypeId} itemHref={itemHref} />
              ))}
            </ul>
          )}
        </nav>
      )}
      {status === 'success' && !searching && (
        <nav aria-label="Market groups" className="market-browser__scroll">
          <ul className="market-browser__list">
            {tree.map((root) => (
              <GroupNode
                key={root.id}
                node={root}
                depth={0}
                openIds={openIds}
                onToggle={toggle}
                selectedTypeId={selectedTypeId}
                itemHref={itemHref}
              />
            ))}
          </ul>
        </nav>
      )}
    </div>
  );
}

export default MarketBrowser;
