// eve-037: formatting and URL helpers for the Inter-Hub Trading pages.

export const DEFAULT_FROM = 'jita';
export const DEFAULT_TO = 'amarr';
export const DEFAULT_SORT = 'orderProfitPct';
export const HISTORY_DAYS = 30;

// The range filters, in the order the toolbar shows them; each is a Min/Max pair of query params.
export const RANGE_FILTERS = [
  { key: 'instantProfitPct', label: 'Instant profit %' },
  { key: 'orderProfitPct', label: 'Order profit %' },
  { key: 'fromTurnover', label: 'turnover', hub: 'from' },
  { key: 'toTurnover', label: 'turnover', hub: 'to' },
];

export const FILTER_PARAM_NAMES = RANGE_FILTERS.flatMap((filter) => [`${filter.key}Min`, `${filter.key}Max`]);

const compactUnits = [
  { size: 1e12, suffix: 'T' },
  { size: 1e9, suffix: 'B' },
  { size: 1e6, suffix: 'M' },
  { size: 1e3, suffix: 'K' },
];

// 1234567 -> "1.23M", 57.5 -> "57.50"; null/undefined -> "—" (the hub has no order on that side).
export function formatCompactIsk(value) {
  if (value === null || value === undefined) {
    return '—';
  }
  const unit = compactUnits.find((candidate) => Math.abs(value) >= candidate.size);
  if (!unit) {
    return value.toFixed(2);
  }
  return `${(value / unit.size).toFixed(2)}${unit.suffix}`;
}

// 20 -> "+20.0%", -4.48 -> "−4.5%" (a real minus sign), null -> "—".
export function formatPercent(value) {
  if (value === null || value === undefined) {
    return '—';
  }
  const rounded = Math.round(value * 10) / 10;
  if (rounded === 0) {
    return '0.0%';
  }
  return `${rounded > 0 ? '+' : '−'}${Math.abs(rounded).toFixed(1)}%`;
}

// "profit" / "loss" / "none", for colouring a profit cell.
export function profitTone(value) {
  if (value === null || value === undefined || Math.round(value * 10) === 0) {
    return 'none';
  }
  return value > 0 ? 'profit' : 'loss';
}

// "2026-12-16T13:34:12Z" -> "16 Dec 13:34" in UTC, the time EVE itself shows.
export function formatDataTime(iso) {
  if (!iso) {
    return null;
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return null;
  }
  const day = date.getUTCDate();
  const month = date.toLocaleString('en-GB', { month: 'short', timeZone: 'UTC' });
  const hours = String(date.getUTCHours()).padStart(2, '0');
  const minutes = String(date.getUTCMinutes()).padStart(2, '0');
  return `${day} ${month} ${hours}:${minutes}`;
}

// "2026-12-16" -> "16 Dec 2026"
export function formatDay(isoDate) {
  const [year, month, day] = isoDate.split('-').map(Number);
  const name = new Date(Date.UTC(year, month - 1, day)).toLocaleString('en-GB', { month: 'short', timeZone: 'UTC' });
  return `${day} ${name} ${year}`;
}

// Reads the list page's state from its URL. Defaults are left out of the URL, so a fresh page
// is a bare /inter-hub.
export function parseListState(params) {
  const filters = {};
  FILTER_PARAM_NAMES.forEach((name) => {
    filters[name] = params.get(name) || '';
  });
  const page = Number(params.get('page'));
  return {
    from: params.get('from') || DEFAULT_FROM,
    to: params.get('to') || DEFAULT_TO,
    q: params.get('q') || '',
    sort: params.get('sort') || DEFAULT_SORT,
    order: params.get('order') === 'asc' ? 'asc' : params.get('order') === 'desc' ? 'desc' : null,
    page: Number.isInteger(page) && page > 0 ? page : 0,
    hideJunk: params.get('hideJunk') !== 'false',
    filters,
  };
}

// The default order of a sort column: profit, prices and turnover highest first, names A to Z.
export function defaultOrder(sort) {
  return sort === 'name' ? 'asc' : 'desc';
}

export function buildListSearchParams(state) {
  const params = new URLSearchParams();
  if (state.from !== DEFAULT_FROM) params.set('from', state.from);
  if (state.to !== DEFAULT_TO) params.set('to', state.to);
  if (state.q.trim()) params.set('q', state.q.trim());
  if (state.sort !== DEFAULT_SORT) params.set('sort', state.sort);
  if (state.order && state.order !== defaultOrder(state.sort)) params.set('order', state.order);
  FILTER_PARAM_NAMES.forEach((name) => {
    const value = (state.filters[name] || '').trim();
    if (value) params.set(name, value);
  });
  if (!state.hideJunk) params.set('hideJunk', 'false');
  if (state.page > 0) params.set('page', String(state.page));
  return params;
}

// The API request for a list state: always explicit from/to/sort/order, page size 20.
export function buildTradesQuery(state, size) {
  const params = new URLSearchParams({
    from: state.from,
    to: state.to,
    page: String(state.page),
    size: String(size),
    sort: state.sort,
    order: state.order || defaultOrder(state.sort),
    hideJunk: String(state.hideJunk),
  });
  if (state.q.trim()) params.set('q', state.q.trim());
  FILTER_PARAM_NAMES.forEach((name) => {
    const value = (state.filters[name] || '').trim();
    if (value) params.set(name, value);
  });
  return params;
}

export function routeQuery(from, to) {
  const params = new URLSearchParams();
  if (from !== DEFAULT_FROM) params.set('from', from);
  if (to !== DEFAULT_TO) params.set('to', to);
  const text = params.toString();
  return text ? `?${text}` : '';
}
