// eve-041: useRef is only needed by the commented-out manual sync below.
import { useEffect, /* useRef, */ useState } from 'react';
import { Link, useLocation, useSearchParams } from 'react-router-dom';
import { getApiBaseUrl } from '../config/apiBaseUrl';
import { useHubs } from '../hooks/useHubs';
import { useMultibuyList } from '../hooks/useMultibuyList';
import MultibuyDropdown from './MultibuyDropdown';
import './TradingProfitDashboard.css';

// Must match the backend's EsiProperties.DEFAULT_HUB_SLUG exactly - an old bookmarked/shared
// dashboard URL with no `hub` param has to keep meaning Jita, not a 400 or an empty hub.
const DEFAULT_HUB = 'jita';

// Functions, not consts: the base URL must be read fresh on every call (see getApiBaseUrl's own
// comment) rather than frozen once at this module's import time.
function getProfitsBaseEndpoint() {
  return `${getApiBaseUrl()}/market/profits`;
}
// eve-041: manual sync is disabled - syncs run only on the backend schedule (00/06/12/18 UTC).
// The "Sync now" code is kept commented out so it can be restored together with the backend
// POST /market/sync endpoint.
/*
// Syncs the hub the user is looking at. Like buildProfitsUrl, hub is omitted for Jita (the
// backend's own default), so the Jita request stays the plain /market/sync.
function getSyncTriggerEndpoint(hub) {
  const base = `${getApiBaseUrl()}/market/sync`;
  return hub && hub !== DEFAULT_HUB ? `${base}?hub=${encodeURIComponent(hub)}` : base;
}
function getSyncStatusEndpoint() {
  return `${getApiBaseUrl()}/market/sync/status`;
}
const SYNC_POLL_INTERVAL_MS = 3000;
*/
const SIZE = 20;
const SEARCH_DEBOUNCE_MS = 300;
const INITIAL_PAGE_META = { page: 0, size: SIZE, totalElements: 0 };
// eve-041: manual sync disabled (see above).
// const INITIAL_SYNC_STATE = { phase: 'idle', message: '' };
const FILTER_PARAM_NAMES = [
  'buyPriceMin',
  'buyPriceMax',
  'sellPriceMin',
  'sellPriceMax',
  'spreadPercentMin',
  'spreadPercentMax',
  'cashFlowMin',
  'cashFlowMax',
];

// Marks a 4xx profits-fetch failure where the backend's JSON body carried a specific
// "error" message (see MarketController's InvalidProfitQueryException handler), so the UI can
// surface that message instead of the generic "unable to load" one used for network/5xx failures.
class InvalidQueryError extends Error {}
const FILTER_LABELS = {
  buyPriceMin: 'Buy Price Min',
  buyPriceMax: 'Buy Price Max',
  sellPriceMin: 'Sell Price Min',
  sellPriceMax: 'Sell Price Max',
  spreadPercentMin: 'Spread % Min',
  spreadPercentMax: 'Spread % Max',
  cashFlowMin: 'Cash Flow Min',
  cashFlowMax: 'Cash Flow Max',
};

function buildProfitsUrl({ query, sortColumn, sortOrder, page, filters, hub }) {
  const params = new URLSearchParams({ page: String(page), size: String(SIZE) });
  const trimmedQuery = query.trim();
  if (trimmedQuery) {
    params.set('q', trimmedQuery);
  }
  if (sortColumn) {
    params.set('sort', sortColumn);
    params.set('order', sortOrder);
  }
  FILTER_PARAM_NAMES.forEach((name) => {
    const trimmedValue = filters[name].trim();
    if (trimmedValue) {
      params.set(name, trimmedValue);
    }
  });
  // Same "only append when it differs from the default" convention as every param above -
  // omitted entirely when hub is still Jita (the backend's own default), so an old
  // pre-eve-034 bookmarked URL produces the exact same fetch it always did.
  if (hub && hub !== DEFAULT_HUB) {
    params.set('hub', hub);
  }
  return `${getProfitsBaseEndpoint()}?${params.toString()}`;
}

// Restores the dashboard's committed filter values from the URL's query string (eve-029) -
// mirrors buildProfitsUrl's own FILTER_PARAM_NAMES loop so the two stay in lockstep.
function parseFiltersFromSearchParams(params) {
  return FILTER_PARAM_NAMES.reduce((acc, name) => {
    acc[name] = params.get(name) || '';
    return acc;
  }, {});
}

// Restores the committed page index from the URL (eve-029). Any value that isn't a
// non-negative integer (missing param, malformed/negative input) falls back to page 0 rather
// than feeding a bad value into the profits fetch.
function parsePageFromSearchParams(params) {
  const raw = params.get('page');
  if (raw === null) {
    return 0;
  }
  const parsed = Number(raw);
  return Number.isInteger(parsed) && parsed >= 0 ? parsed : 0;
}

// Restores the committed sort column/order from the URL (eve-029). No "sort" param means no
// sort is active, matching the component's own default ({column: null, order: null}).
function parseSortFromSearchParams(params) {
  const column = params.get('sort');
  if (!column) {
    return { column: null, order: null };
  }
  const order = params.get('order') === 'desc' ? 'desc' : 'asc';
  return { column, order };
}

// Restores the committed hub from the URL (eve-034). No "hub" param means Jita - must match the
// backend's own default exactly (see DEFAULT_HUB above).
function parseHubFromSearchParams(params) {
  return params.get('hub') || DEFAULT_HUB;
}

// Builds the URL query string mirroring the dashboard's current committed state (eve-029) -
// deliberately omits any value already at its default (empty query, page 0, no sort, empty
// filter) so a dashboard nobody has touched yet never grows a "?page=0&..." URL of its own.
function buildSearchParamsFromState({ query, page, sort, filters, hub }) {
  const params = new URLSearchParams();
  const trimmedQuery = query.trim();
  if (trimmedQuery) {
    params.set('q', trimmedQuery);
  }
  if (page !== 0) {
    params.set('page', String(page));
  }
  if (sort.column) {
    params.set('sort', sort.column);
    params.set('order', sort.order);
  }
  FILTER_PARAM_NAMES.forEach((name) => {
    const trimmedValue = filters[name].trim();
    if (trimmedValue) {
      params.set(name, trimmedValue);
    }
  });
  if (hub && hub !== DEFAULT_HUB) {
    params.set('hub', hub);
  }
  return params;
}

function mapProfitItem(item) {
  return {
    typeId: item.typeId,
    name: item.name,
    buyPrice: item.buyPrice,
    sellPrice: item.sellPrice,
    spreadPercent: item.spreadPercent,
    dailyCashFlow: item.dailyCashFlow,
  };
}

function extractItems(responseBody) {
  return responseBody.content;
}

function extractPageMeta(responseBody) {
  return {
    page: responseBody.page,
    size: responseBody.size,
    totalElements: responseBody.totalElements,
  };
}

function computeTotalPages(pageMeta) {
  return Math.ceil(pageMeta.totalElements / pageMeta.size);
}

function TradingProfitDashboard() {
  const [searchParams, setSearchParams] = useSearchParams();
  const location = useLocation();
  const [status, setStatus] = useState('loading');
  const [errorMessage, setErrorMessage] = useState('');
  const [items, setItems] = useState([]);
  const [searchInput, setSearchInput] = useState(() => searchParams.get('q') || '');
  const [debouncedQuery, setDebouncedQuery] = useState(() => searchParams.get('q') || '');
  const [filterInputs, setFilterInputs] = useState(() => parseFiltersFromSearchParams(searchParams));
  const [debouncedFilters, setDebouncedFilters] = useState(() => parseFiltersFromSearchParams(searchParams));
  const [sort, setSort] = useState(() => parseSortFromSearchParams(searchParams));
  const [page, setPage] = useState(() => parsePageFromSearchParams(searchParams));
  const [hub, setHub] = useState(() => parseHubFromSearchParams(searchParams));
  const { hubs } = useHubs();
  const multibuy = useMultibuyList();
  const multibuyTypeIds = new Set(multibuy.items.map((entry) => entry.typeId));
  const [pageMeta, setPageMeta] = useState(INITIAL_PAGE_META);
  // eve-041: manual sync disabled (see the top of this file).
  // const [syncState, setSyncState] = useState(INITIAL_SYNC_STATE);
  // const [syncRefreshToken, setSyncRefreshToken] = useState(0);
  // const syncTimeoutRef = useRef(null);
  // const syncRunIdRef = useRef(0);
  // const isMountedRef = useRef(false);

  useEffect(() => {
    // Value-equality guard (not a "skip first run" ref): only commits+resets page when
    // searchInput would actually change the committed debouncedQuery. This is StrictMode-safe
    // - a ref-based "is this the first run" guard doesn't work here because StrictMode replays
    // mount->cleanup->mount on the same fiber while the ref keeps its value across the replay,
    // so the second invocation no longer looks like "the first run" and the debounce fires
    // anyway, resetting a page restored from the URL (eve-029) back to 0.
    if (searchInput === debouncedQuery) {
      return;
    }
    const timeoutId = setTimeout(() => {
      setDebouncedQuery(searchInput);
      setPage(0);
    }, SEARCH_DEBOUNCE_MS);
    return () => clearTimeout(timeoutId);
  }, [searchInput, debouncedQuery]);

  useEffect(() => {
    // Same value-equality guard as the search debounce effect above, for the same reason.
    if (FILTER_PARAM_NAMES.every((name) => filterInputs[name] === debouncedFilters[name])) {
      return;
    }
    const timeoutId = setTimeout(() => {
      setDebouncedFilters(filterInputs);
      setPage(0);
    }, SEARCH_DEBOUNCE_MS);
    return () => clearTimeout(timeoutId);
  }, [filterInputs, debouncedFilters]);

  useEffect(() => {
    // Mirrors the dashboard's committed state into the URL's query string (eve-029), so
    // navigating away and back (or a hard reload) restores it - see parseFiltersFromSearchParams
    // /parsePageFromSearchParams/parseSortFromSearchParams above for the read side. Runs on
    // mount too, but that's a harmless no-op write (the same URL the page already has, or "/?"
    // with no params on a fresh, never-touched dashboard) - not a visible change or an extra
    // history entry. `setSearchParams` is deliberately left out of the dependency list: it is
    // recreated whenever `searchParams` (i.e. location.search) changes, which this effect itself
    // causes - including it here would cause one redundant extra run each time this effect fires
    // (react-router's useSearchParams memoizes on location.search, so it settles immediately;
    // it would not loop forever).
    const next = buildSearchParamsFromState({
      query: debouncedQuery,
      page,
      sort,
      filters: debouncedFilters,
      hub,
    });
    setSearchParams(next, { replace: true });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [debouncedQuery, debouncedFilters, page, sort, hub]);

  useEffect(() => {
    let ignore = false;
    setStatus('loading');
    const url = buildProfitsUrl({
      query: debouncedQuery,
      sortColumn: sort.column,
      sortOrder: sort.order,
      page,
      filters: debouncedFilters,
      hub,
    });
    fetch(url)
      .then((response) => {
        if (response.ok) {
          return response.json();
        }
        if (response.status >= 400 && response.status < 500) {
          return response.json().then((errorBody) => {
            // Spring's default error body always has an "error" field (the HTTP reason
            // phrase, e.g. "Bad Request") even when server.error.include-message=never
            // suppresses the "message" field - so "message" (not "error") is what
            // distinguishes our InvalidProfitQueryException handler's body from Spring's
            // default one.
            const message = errorBody && typeof errorBody.message === 'string' ? errorBody.message : null;
            throw message
              ? new InvalidQueryError(message)
              : new Error(`Request failed with status ${response.status}`);
          });
        }
        throw new Error(`Request failed with status ${response.status}`);
      })
      .then((body) => {
        if (ignore) {
          return;
        }
        setItems(extractItems(body).map(mapProfitItem));
        setPageMeta(extractPageMeta(body));
        setStatus('success');
      })
      .catch((err) => {
        if (ignore) {
          return;
        }
        if (err instanceof InvalidQueryError) {
          setErrorMessage(err.message);
          setStatus('invalid-query');
        } else {
          setStatus('error');
        }
      });
    return () => {
      ignore = true;
    };
    // eve-041: syncRefreshToken (manual sync refetch) removed from the deps with manual sync.
  }, [debouncedQuery, debouncedFilters, sort.column, sort.order, page, hub]);

  /* eve-041: manual sync disabled (see the top of this file).
  function stopSyncPolling() {
    syncRunIdRef.current += 1;
    if (syncTimeoutRef.current !== null) {
      clearTimeout(syncTimeoutRef.current);
      syncTimeoutRef.current = null;
    }
  }

  useEffect(() => {
    isMountedRef.current = true;
    return () => {
      isMountedRef.current = false;
      stopSyncPolling();
    };
  }, []);

  function pollSyncStatus(runId) {
    fetch(getSyncStatusEndpoint())
      .then((response) => {
        if (!response.ok) {
          throw new Error(`Sync status request failed with status ${response.status}`);
        }
        return response.json();
      })
      .then((body) => {
        if (runId !== syncRunIdRef.current) {
          return;
        }
        if (typeof body.running !== 'boolean') {
          stopSyncPolling();
          setSyncState({
            phase: 'error',
            message: 'Received an invalid sync status response.',
          });
          return;
        }
        if (body.running) {
          setSyncState({ phase: 'running', message: 'Sync in progress…' });
          syncTimeoutRef.current = setTimeout(() => {
            pollSyncStatus(runId);
          }, SYNC_POLL_INTERVAL_MS);
          return;
        }
        stopSyncPolling();
        setSyncState({ phase: 'complete', message: 'Sync complete' });
        setPage(0);
        setSyncRefreshToken((token) => token + 1);
      })
      .catch(() => {
        if (runId !== syncRunIdRef.current) {
          return;
        }
        stopSyncPolling();
        setSyncState({
          phase: 'error',
          message: 'Unable to check sync status. Please try again later.',
        });
      });
  }

  function startSyncPolling() {
    syncRunIdRef.current += 1;
    pollSyncStatus(syncRunIdRef.current);
  }

  function handleSyncClick() {
    setSyncState({ phase: 'running', message: '' });
    fetch(getSyncTriggerEndpoint(hub), { method: 'POST' })
      .then((response) => {
        if (response.status === 202) {
          if (isMountedRef.current) {
            setSyncState({ phase: 'running', message: 'Sync started…' });
          }
        } else if (response.status === 409) {
          if (isMountedRef.current) {
            setSyncState({ phase: 'running', message: 'Sync already running…' });
          }
        } else {
          throw new Error(`Unexpected sync trigger response status ${response.status}`);
        }
        if (isMountedRef.current) {
          startSyncPolling();
        }
      })
      .catch(() => {
        if (!isMountedRef.current) {
          return;
        }
        setSyncState({
          phase: 'error',
          message: 'Unable to start sync. Please try again later.',
        });
      });
  }
  */

  function handleFilterChange(name, value) {
    setFilterInputs((previous) => ({ ...previous, [name]: value }));
  }

  // Unlike the search box/range filters, hub selection is a discrete choice (not typed text), so
  // it commits and resets to page 0 immediately on change - no debounce layer needed, and
  // therefore no StrictMode "pending vs. committed value" guard either (there's nothing pending).
  function handleHubChange(newHub) {
    setHub(newHub);
    setPage(0);
  }

  function handleHeaderClick(column) {
    setSort((previous) => {
      if (previous.column !== column) {
        return { column, order: 'asc' };
      }
      return { column, order: previous.order === 'asc' ? 'desc' : 'asc' };
    });
    setPage(0);
  }

  function handlePreviousPage() {
    setPage((previous) => previous - 1);
  }

  function handleNextPage() {
    setPage((previous) => previous + 1);
  }

  function sortIndicator(column) {
    if (sort.column !== column) {
      return '';
    }
    return sort.order === 'asc' ? ' ▲' : ' ▼';
  }

  function renderBody() {
    if (status === 'loading') {
      return (
        <p role="status" className="dashboard__message">
          Loading trading profit data…
        </p>
      );
    }

    if (status === 'invalid-query') {
      return (
        <p role="alert" className="dashboard__message dashboard__message--error">
          {errorMessage}
        </p>
      );
    }

    if (status === 'error') {
      return (
        <p role="alert" className="dashboard__message dashboard__message--error">
          Unable to load trading profit data. Please try again later.
        </p>
      );
    }

    if (items.length === 0) {
      if (debouncedQuery) {
        return <p className="dashboard__message">{`No items match "${debouncedQuery}".`}</p>;
      }
      return (
        <p className="dashboard__message">
          No trading profit data available yet. The daily update job may not have run.
        </p>
      );
    }

    return (
      <div className="dashboard__table-wrapper">
        <table className="dashboard__table">
          <thead>
            <tr>
              <th>Item</th>
              <th>Buy Price</th>
              <th>Sell Price</th>
              <th>
                <button
                  type="button"
                  className="dashboard__sort-button"
                  onClick={() => handleHeaderClick('spreadPercent')}
                >
                  Spread %{sortIndicator('spreadPercent')}
                </button>
              </th>
              <th>
                <button
                  type="button"
                  className="dashboard__sort-button"
                  onClick={() => handleHeaderClick('dailyCashFlow')}
                >
                  Daily Cash Flow{sortIndicator('dailyCashFlow')}
                </button>
              </th>
              <th className="dashboard__add-column">
                <span className="dashboard__visually-hidden">Add to Multibuy list</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {items.map((item) => {
              const inMultibuy = multibuyTypeIds.has(item.typeId);
              return (
                <tr key={item.typeId}>
                  <td>
                    <Link
                      to={hub === DEFAULT_HUB ? `/items/${item.typeId}` : `/items/${item.typeId}?hub=${hub}`}
                      state={{ fromSearch: location.search }}
                      className="dashboard__row-link"
                    >
                      {item.name}
                    </Link>
                  </td>
                  <td>{item.buyPrice}</td>
                  <td>{item.sellPrice}</td>
                  <td>{item.spreadPercent}</td>
                  <td>{item.dailyCashFlow}</td>
                  <td className="dashboard__add-column">
                    <button
                      type="button"
                      className={`dashboard__add-button${inMultibuy ? ' dashboard__add-button--added' : ''}`}
                      aria-label={inMultibuy ? `Remove ${item.name} from Multibuy list` : `Add ${item.name} to Multibuy list`}
                      title={inMultibuy ? 'Remove from Multibuy list' : 'Add to Multibuy list'}
                      onClick={() =>
                        inMultibuy
                          ? multibuy.removeItem(item.typeId)
                          : multibuy.addItem({ typeId: item.typeId, name: item.name })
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

  function renderFilterInput(name) {
    return (
      <label className="dashboard__filter-label" key={name}>
        {FILTER_LABELS[name]}
        <input
          type="number"
          className="dashboard__filter-input"
          value={filterInputs[name]}
          onChange={(event) => handleFilterChange(name, event.target.value)}
        />
      </label>
    );
  }

  function renderPagination() {
    if (status !== 'success' || pageMeta.totalElements === 0) {
      return null;
    }
    const totalPages = computeTotalPages(pageMeta);
    const isFirstPage = pageMeta.page <= 0;
    const isLastPage = pageMeta.page + 1 >= totalPages;
    return (
      <nav aria-label="Pagination" className="dashboard__pagination">
        <button
          type="button"
          className="dashboard__pagination-button"
          onClick={handlePreviousPage}
          disabled={isFirstPage}
        >
          Previous
        </button>
        <span>{`Page ${pageMeta.page + 1} of ${totalPages}`}</span>
        <button
          type="button"
          className="dashboard__pagination-button"
          onClick={handleNextPage}
          disabled={isLastPage}
        >
          Next
        </button>
      </nav>
    );
  }

  return (
    <div className="dashboard">
      <div className="dashboard__toolbar">
        <label className="dashboard__search-label">
          Search by item name
          <input
            type="text"
            className="dashboard__search-input"
            value={searchInput}
            onChange={(event) => setSearchInput(event.target.value)}
          />
        </label>
        <label className="dashboard__hub-label">
          Trade Hub
          <select
            className="dashboard__hub-select"
            value={hub}
            onChange={(event) => handleHubChange(event.target.value)}
          >
            {(hubs.length > 0 ? hubs : [{ slug: hub, displayName: hub }]).map((h) => (
              <option key={h.slug} value={h.slug}>
                {h.displayName}
              </option>
            ))}
          </select>
        </label>
        <div className="dashboard__filters">
          {FILTER_PARAM_NAMES.map((name) => renderFilterInput(name))}
        </div>
        {/* eve-041: manual sync disabled (see the top of this file).
        <div className="dashboard__sync">
          <button
            type="button"
            className="dashboard__sync-button"
            onClick={handleSyncClick}
            disabled={syncState.phase === 'running'}
          >
            Sync now
          </button>
          {syncState.message && (
            <p
              role={syncState.phase === 'error' ? 'alert' : 'status'}
              className={`dashboard__sync-status dashboard__sync-status--${syncState.phase}`}
            >
              {syncState.message}
            </p>
          )}
        </div>
        */}
        <MultibuyDropdown multibuy={multibuy} />
      </div>
      {renderBody()}
      {renderPagination()}
    </div>
  );
}

export default TradingProfitDashboard;
