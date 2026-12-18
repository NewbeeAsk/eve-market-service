import React, { useEffect, useMemo, useState } from 'react';
import { Link, useLocation, useSearchParams } from 'react-router-dom';
import { getApiBaseUrl } from '../../config/apiBaseUrl';
import { useHubs } from '../../hooks/useHubs';
import { useMultibuyList } from '../../hooks/useMultibuyList';
import {
  buildListSearchParams,
  buildTradesQuery,
  defaultOrder,
  FILTER_PARAM_NAMES,
  formatCompactIsk,
  formatDataTime,
  formatPercent,
  parseListState,
  profitTone,
  RANGE_FILTERS,
  routeQuery,
} from '../../market/interHub';
import MultibuyDropdown from '../MultibuyDropdown';
import './InterHubPage.css';

const PAGE_SIZE = 20;
const INPUT_DEBOUNCE_MS = 300;

function getTradesEndpoint() {
  return `${getApiBaseUrl()}/market/inter-hub`;
}

function hubName(hubs, slug) {
  const hub = hubs.find((candidate) => candidate.slug === slug);
  return hub ? hub.displayName : slug;
}

function filtersEqual(a, b) {
  return FILTER_PARAM_NAMES.every((name) => (a[name] || '') === (b[name] || ''));
}

// eve-037: the Inter-Hub Trading list. Pick a From (buy) hub and a To (sell) hub and see every
// item both hubs trade, with both hubs' best prices, the two profit percentages and each hub's
// turnover. The rows are precomputed by the backend after each sync. All state lives in the URL,
// like the dashboard's (eve-029), so reloads, links and the nav bar keep it.
function InterHubPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const location = useLocation();
  const state = useMemo(() => parseListState(searchParams), [searchParams]);
  const { hubs } = useHubs();
  const multibuy = useMultibuyList();
  const multibuyTypeIds = new Set(multibuy.items.map((entry) => entry.typeId));

  // Typed inputs are committed to the URL after a pause, so each keystroke is not a request.
  const [searchInput, setSearchInput] = useState(state.q);
  const [filterInputs, setFilterInputs] = useState(state.filters);
  const [result, setResult] = useState({ status: 'loading', data: null, message: '' });

  function commit(changes) {
    // Any change other than turning the page starts again from page 1.
    const next = { ...state, page: 0, ...changes };
    setSearchParams(buildListSearchParams(next), { replace: true });
  }

  useEffect(() => {
    if (searchInput === state.q && filtersEqual(filterInputs, state.filters)) {
      return undefined;
    }
    const timeoutId = setTimeout(() => {
      commit({ q: searchInput, filters: filterInputs });
    }, INPUT_DEBOUNCE_MS);
    return () => clearTimeout(timeoutId);
    // commit reads the latest state through this render's closure; listing it would restart the
    // timer on every render.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [searchInput, filterInputs, state.q, state.filters]);

  const apiQuery = buildTradesQuery(state, PAGE_SIZE).toString();
  useEffect(() => {
    let ignore = false;
    setResult((previous) => ({ ...previous, status: 'loading' }));
    fetch(`${getTradesEndpoint()}?${apiQuery}`)
      .then((response) => {
        if (response.ok) {
          return response.json();
        }
        return response
          .json()
          .catch(() => null)
          .then((body) => {
            const message = body && typeof body.message === 'string' ? body.message : null;
            const error = new Error(message || `Request failed with status ${response.status}`);
            error.userMessage = message;
            throw error;
          });
      })
      .then((body) => {
        if (!ignore) {
          setResult({ status: 'success', data: body, message: '' });
        }
      })
      .catch((error) => {
        if (!ignore) {
          setResult({ status: 'error', data: null, message: error.userMessage || '' });
        }
      });
    return () => {
      ignore = true;
    };
  }, [apiQuery]);

  const fromName = hubName(hubs, state.from);
  const toName = hubName(hubs, state.to);
  const hubOptions = hubs.length > 0 ? hubs : [state.from, state.to].map((slug) => ({ slug, displayName: slug }));

  function handleFromChange(slug) {
    // Picking the hub that is already the destination swaps the two, instead of an empty route.
    commit(slug === state.to ? { from: slug, to: state.from } : { from: slug });
  }

  function handleToChange(slug) {
    commit(slug === state.from ? { to: slug, from: state.to } : { to: slug });
  }

  function handleSort(column) {
    if (state.sort === column) {
      const current = state.order || defaultOrder(column);
      commit({ order: current === 'asc' ? 'desc' : 'asc' });
    } else {
      commit({ sort: column, order: null });
    }
  }

  function sortIndicator(column) {
    if (state.sort !== column) {
      return '';
    }
    return (state.order || defaultOrder(column)) === 'asc' ? ' ▲' : ' ▼';
  }

  function sortButton(column, label, hint) {
    return (
      <button type="button" className="inter-hub__sort-button" onClick={() => handleSort(column)}>
        {label}
        {sortIndicator(column)}
        {hint && <span className="inter-hub__column-hint">{hint}</span>}
      </button>
    );
  }

  function ariaSort(column) {
    if (state.sort !== column) {
      return undefined;
    }
    return (state.order || defaultOrder(column)) === 'asc' ? 'ascending' : 'descending';
  }

  function renderFilterInput(name, label) {
    return (
      <label className="inter-hub__field" key={name}>
        {label}
        <input
          type="number"
          className="inter-hub__input inter-hub__input--number"
          value={filterInputs[name]}
          onChange={(event) => {
            const { value } = event.target;
            setFilterInputs((previous) => ({ ...previous, [name]: value }));
          }}
        />
      </label>
    );
  }

  function filterLabel(filter, bound) {
    const prefix = filter.hub === 'from' ? `${fromName} ` : filter.hub === 'to' ? `${toName} ` : '';
    return `${prefix}${filter.label} ${bound}`;
  }

  function renderTable() {
    if (result.status === 'loading' && !result.data) {
      return (
        <p role="status" className="inter-hub__message">
          Loading inter-hub prices…
        </p>
      );
    }
    if (result.status === 'error') {
      return (
        <p role="alert" className="inter-hub__message inter-hub__message--error">
          {result.message || 'Unable to load inter-hub prices. Please try again later.'}
        </p>
      );
    }
    const data = result.data;
    if (!data.tradeDate) {
      return (
        <p className="inter-hub__message">
          {`No data for ${fromName} → ${toName} yet. It appears once both hubs have been synced on the same day.`}
        </p>
      );
    }
    if (data.content.length === 0) {
      return <p className="inter-hub__message">No items match these filters.</p>;
    }
    return (
      <div className={`inter-hub__table-wrapper${result.status === 'loading' ? ' inter-hub__table-wrapper--busy' : ''}`}>
        <table className="inter-hub__table">
          <thead>
            <tr>
              <th scope="col" className="inter-hub__name-column" aria-sort={ariaSort('name')}>
                {sortButton('name', 'Item')}
              </th>
              <th scope="col" aria-sort={ariaSort('fromBuyPrice')}>{sortButton('fromBuyPrice', `${fromName} buy`)}</th>
              <th scope="col" aria-sort={ariaSort('fromSellPrice')}>{sortButton('fromSellPrice', `${fromName} sell`)}</th>
              <th scope="col" aria-sort={ariaSort('toBuyPrice')}>{sortButton('toBuyPrice', `${toName} buy`)}</th>
              <th scope="col" aria-sort={ariaSort('toSellPrice')}>{sortButton('toSellPrice', `${toName} sell`)}</th>
              <th scope="col" aria-sort={ariaSort('instantProfitPct')}>
                {sortButton('instantProfitPct', 'Instant profit %', `${toName} buy − ${fromName} sell`)}
              </th>
              <th scope="col" aria-sort={ariaSort('orderProfitPct')}>
                {sortButton('orderProfitPct', 'Order profit %', `${toName} sell − ${fromName} buy`)}
              </th>
              <th scope="col" aria-sort={ariaSort('fromTurnover')}>
                {sortButton('fromTurnover', `${fromName} turnover`, 'ISK/day, region')}
              </th>
              <th scope="col" aria-sort={ariaSort('toTurnover')}>
                {sortButton('toTurnover', `${toName} turnover`, 'ISK/day, region')}
              </th>
              <th scope="col" className="inter-hub__add-column">
                <span className="inter-hub__visually-hidden">Multibuy</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {data.content.map((row) => {
              const inMultibuy = multibuyTypeIds.has(row.typeId);
              return (
                <tr key={row.typeId}>
                  <th scope="row" className="inter-hub__name-column">
                    <Link
                      to={`/inter-hub/${row.typeId}${routeQuery(state.from, state.to)}`}
                      state={{ fromSearch: location.search }}
                      className="inter-hub__item-link"
                    >
                      {row.name}
                    </Link>
                  </th>
                  <td>{formatCompactIsk(row.fromBuyPrice)}</td>
                  <td>{formatCompactIsk(row.fromSellPrice)}</td>
                  <td>{formatCompactIsk(row.toBuyPrice)}</td>
                  <td>{formatCompactIsk(row.toSellPrice)}</td>
                  <td className={`inter-hub__profit inter-hub__profit--${profitTone(row.instantProfitPct)}`}>
                    {formatPercent(row.instantProfitPct)}
                  </td>
                  <td className={`inter-hub__profit inter-hub__profit--strong inter-hub__profit--${profitTone(row.orderProfitPct)}`}>
                    {formatPercent(row.orderProfitPct)}
                  </td>
                  <td>{formatCompactIsk(row.fromTurnover)}</td>
                  <td>{formatCompactIsk(row.toTurnover)}</td>
                  <td className="inter-hub__add-column">
                    <button
                      type="button"
                      className={`inter-hub__add-button${inMultibuy ? ' inter-hub__add-button--added' : ''}`}
                      aria-label={inMultibuy ? `Remove ${row.name} from Multibuy list` : `Add ${row.name} to Multibuy list`}
                      title={inMultibuy ? 'Remove from Multibuy list' : 'Add to Multibuy list'}
                      onClick={() =>
                        inMultibuy ? multibuy.removeItem(row.typeId) : multibuy.addItem({ typeId: row.typeId, name: row.name })
                      }
                    >
                      {inMultibuy ? '−' : '+'}
                    </button>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
    );
  }

  function renderPagination() {
    if (result.status !== 'success' || !result.data || result.data.totalElements === 0) {
      return null;
    }
    const { page, size, totalElements } = result.data;
    const totalPages = Math.ceil(totalElements / size);
    return (
      <nav aria-label="Pagination" className="inter-hub__pagination">
        <button
          type="button"
          className="inter-hub__page-button"
          disabled={page <= 0}
          onClick={() => setSearchParams(buildListSearchParams({ ...state, page: page - 1 }), { replace: true })}
        >
          Previous
        </button>
        <span>{`Page ${page + 1} of ${totalPages} · ${totalElements} items`}</span>
        <button
          type="button"
          className="inter-hub__page-button"
          disabled={page + 1 >= totalPages}
          onClick={() => setSearchParams(buildListSearchParams({ ...state, page: page + 1 }), { replace: true })}
        >
          Next
        </button>
      </nav>
    );
  }

  const data = result.data;
  const fromDataAt = data && formatDataTime(data.fromDataAt);
  const toDataAt = data && formatDataTime(data.toDataAt);

  return (
    <div className="inter-hub">
      <div className="inter-hub__header">
        <div>
          <h1 className="inter-hub__title">Inter-Hub Trading</h1>
          <p className="inter-hub__subtitle">
            Buy in one hub, haul, sell in another. Best orders at each hub station, before taxes and fees.
          </p>
        </div>
        {fromDataAt && toDataAt && (
          <p className="inter-hub__data-time">
            {`Data as of: ${fromName} ${fromDataAt} · ${toName} ${toDataAt} (UTC)`}
          </p>
        )}
      </div>

      <div className="inter-hub__toolbar">
        <label className="inter-hub__field">
          From (buy)
          <select className="inter-hub__input" value={state.from} onChange={(event) => handleFromChange(event.target.value)}>
            {hubOptions.map((hub) => (
              <option key={hub.slug} value={hub.slug}>
                {hub.displayName}
              </option>
            ))}
          </select>
        </label>
        <button
          type="button"
          className="inter-hub__swap"
          aria-label="Swap From and To"
          title="Swap"
          onClick={() => commit({ from: state.to, to: state.from })}
        >
          <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
            <path d="M7 4 3 8l4 4" />
            <path d="M3 8h14" />
            <path d="m17 20 4-4-4-4" />
            <path d="M21 16H7" />
          </svg>
        </button>
        <label className="inter-hub__field">
          To (sell)
          <select className="inter-hub__input" value={state.to} onChange={(event) => handleToChange(event.target.value)}>
            {hubOptions.map((hub) => (
              <option key={hub.slug} value={hub.slug}>
                {hub.displayName}
              </option>
            ))}
          </select>
        </label>
        <label className="inter-hub__field">
          Search by item name
          <input
            type="text"
            className="inter-hub__input inter-hub__input--search"
            value={searchInput}
            onChange={(event) => setSearchInput(event.target.value)}
          />
        </label>
        <div className="inter-hub__multibuy">
          <MultibuyDropdown multibuy={multibuy} />
        </div>
        <div className="inter-hub__filters">
          {RANGE_FILTERS.flatMap((filter) => [
            renderFilterInput(`${filter.key}Min`, filterLabel(filter, 'min')),
            renderFilterInput(`${filter.key}Max`, filterLabel(filter, 'max')),
          ])}
          <label className="inter-hub__checkbox">
            <input type="checkbox" checked={state.hideJunk} onChange={(event) => commit({ hideJunk: event.target.checked })} />
            {`Hide junk orders (${fromName} buy below 50% of its sell, ${toName} sell above 3× ${fromName} sell)`}
          </label>
        </div>
      </div>

      {renderTable()}
      {renderPagination()}
    </div>
  );
}

export default InterHubPage;
