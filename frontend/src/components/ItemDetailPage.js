import { useEffect, useState } from 'react';
import { Link, useLocation, useParams, useSearchParams } from 'react-router-dom';
import { getApiBaseUrl } from '../config/apiBaseUrl';
import { useHubs } from '../hooks/useHubs';
import './ItemDetailPage.css';

// Function, not a const: the base URL must be read fresh on every call (see getApiBaseUrl's own
// comment) rather than frozen once at this module's import time.
function getHistoryBaseEndpoint() {
  return `${getApiBaseUrl()}/market/items`;
}
const HISTORY_DAYS = 7;
// Must match the backend's EsiProperties.DEFAULT_HUB_SLUG / TradingProfitDashboard's own
// DEFAULT_HUB exactly - a direct/bookmarked deep link with no `hub` param has to keep meaning
// Jita, not a 400 or an empty hub.
const DEFAULT_HUB = 'jita';

// eve-034: builds the history fetch URL, omitting `hub` entirely when it's still the default -
// same "only append when it differs from the default" convention as the dashboard's
// buildProfitsUrl, so an old pre-eve-034 bookmarked `/items/:typeId` link produces the exact
// same fetch it always did.
function buildHistoryUrl(typeId, hub) {
  const params = new URLSearchParams({ days: String(HISTORY_DAYS) });
  if (hub && hub !== DEFAULT_HUB) {
    params.set('hub', hub);
  }
  return `${getHistoryBaseEndpoint()}/${typeId}/history?${params.toString()}`;
}
const CHART_WIDTH = 600;
const CHART_HEIGHT = 200;
// Split (rather than one uniform CHART_PADDING) so the new axis decoration has room: wider left
// margin for y-axis value labels, taller bottom margin for x-axis date labels.
const CHART_PADDING_TOP = 16;
const CHART_PADDING_BOTTOM = 36;
const CHART_PADDING_LEFT = 48;
const CHART_PADDING_RIGHT = 12;
const GRIDLINE_COUNT = 4;

const METRIC_TOGGLES = [
  { key: 'spreadPercent', label: 'Spread %' },
  { key: 'cashFlow', label: 'Cash Flow' },
  { key: 'price', label: 'Price' },
];

// eve-026: a second top-level tab, alongside the existing trend-chart/snapshots content
// (now grouped under "Price History"), for the live order book added in eve-023.
const SECTION_TABS = [
  { key: 'priceHistory', label: 'Price History' },
  { key: 'marketOrders', label: 'Market Orders' },
];

function mapHistoryPoint(point) {
  return {
    name: point.name,
    date: point.date,
    buyPrice: point.buyPrice,
    sellPrice: point.sellPrice,
    spreadPercent: point.percentageProfit,
    cashFlow: point.cashFlow,
  };
}

/**
 * Formats explicitly in UTC (via getUTC* accessors, never toLocaleString()'s viewer-local
 * timezone) so the displayed calendar day always matches the stored UTC instant, regardless of
 * the viewer's own timezone. Includes the time of day - meaningful again now that the backend
 * captures a real per-sync-run snapshot instant (4x daily) rather than a truncated calendar date.
 */
function formatDateTime(isoDate) {
  const date = new Date(isoDate);
  const pad = (value) => String(value).padStart(2, '0');
  const year = date.getUTCFullYear();
  const month = pad(date.getUTCMonth() + 1);
  const day = pad(date.getUTCDate());
  const hours = pad(date.getUTCHours());
  const minutes = pad(date.getUTCMinutes());
  return `${year}-${month}-${day} ${hours}:${minutes} UTC`;
}

/**
 * Short MM-DD form of an ISO date for the chart's x-axis labels, derived via UTC accessors (never
 * toLocaleString()'s viewer-local timezone) for the same reason formatDateTime above avoids it.
 */
function formatShortDate(isoDate) {
  const date = new Date(isoDate);
  const pad = (value) => String(value).padStart(2, '0');
  return `${pad(date.getUTCMonth() + 1)}-${pad(date.getUTCDate())}`;
}

/** X coordinate for the index-th of `count` points, spread evenly across the plot's inner width. */
function computePointX(index, count) {
  const innerWidth = CHART_WIDTH - CHART_PADDING_LEFT - CHART_PADDING_RIGHT;
  return CHART_PADDING_LEFT + (count === 1 ? 0 : (index / (count - 1)) * innerWidth);
}

/** Y coordinate for a value within {min, max}, inverted since SVG y grows downward. */
function scaleValueToY(value, range) {
  const span = range.max - range.min || 1;
  const innerHeight = CHART_HEIGHT - CHART_PADDING_TOP - CHART_PADDING_BOTTOM;
  return CHART_PADDING_TOP + innerHeight - ((value - range.min) / span) * innerHeight;
}

/**
 * Scales a list of numeric values into an SVG polyline "x,y x,y ..." points string, spread
 * evenly along the x-axis and scaled against the given {min, max} range (inverted, since SVG y
 * grows downward). The range is always passed in by the caller - for a single-series metric it's
 * that series' own min/max, for the two-series Price metric it's the min/max shared across BOTH
 * series - so two related series (buy/sell) can be scaled against ONE common range instead of
 * each filling the full height independently - without a shared range, two series with the same
 * span but different absolute values would render as visually-identical overlapping lines, hiding
 * their real relationship (e.g. sell always being higher than buy).
 */
function buildPolylinePoints(values, range) {
  if (values.length === 0) {
    return '';
  }
  return values
    .map((value, index) => {
      const x = computePointX(index, values.length);
      const y = scaleValueToY(value, range);
      return `${x.toFixed(2)},${y.toFixed(2)}`;
    })
    .join(' ');
}

/**
 * The GRIDLINE_COUNT values a horizontal gridline is drawn at, evenly spaced across `range` and
 * always including both range.min and range.max, ordered highest-first (top of chart to bottom)
 * to match the gridlines' visual top-to-bottom order.
 *
 * Degenerate case (range.min === range.max - a single-point history, or any series that never
 * changed, both realistic): evenly-spacing GRIDLINE_COUNT values across a zero-width range would
 * produce the same value GRIDLINE_COUNT times, rendering as duplicate React keys and
 * GRIDLINE_COUNT gridlines stacked on top of each other. Collapsed to a single gridline instead,
 * mirroring how computePointX above already special-cases its own single-value edge case.
 */
function computeGridlineValues(range) {
  if (range.min === range.max) {
    return [range.max];
  }
  const step = (range.max - range.min) / (GRIDLINE_COUNT - 1);
  return Array.from({ length: GRIDLINE_COUNT }, (_, index) => range.max - step * index);
}

// Above this magnitude, a plain rounded number (e.g. "1234567890.5", ~12 characters) is wider
// than the available left padding and gets clipped by SVG's default overflow behavior - real
// Cash Flow values (average * volume) routinely reach into the billions. Below it (e.g. the
// low-thousands values typical of Spread %/small Cash Flow numbers), the plain form is both
// accurate and short enough to fit, so it's left untouched.
const LARGE_VALUE_COMPACT_THRESHOLD = 1_000_000;
const compactNumberFormatter = new Intl.NumberFormat('en', { notation: 'compact', maximumFractionDigits: 2 });

/**
 * Formats a gridline value for display: '%'-suffixed for the Spread % metric (always small,
 * never needs compacting), plain rounded-to-2-decimals below LARGE_VALUE_COMPACT_THRESHOLD, and
 * compact notation (e.g. "1.06B") at or above it so large Cash Flow/Price values can't overflow
 * the chart's left padding.
 */
function formatGridlineLabel(value, metric) {
  if (metric === 'spreadPercent') {
    const rounded = Math.round(value * 100) / 100;
    return `${rounded}%`;
  }
  if (Math.abs(value) >= LARGE_VALUE_COMPACT_THRESHOLD) {
    return compactNumberFormatter.format(value);
  }
  const rounded = Math.round(value * 100) / 100;
  return `${rounded}`;
}

function ItemDetailPage() {
  const { typeId } = useParams();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const hub = searchParams.get('hub') || DEFAULT_HUB;
  const { hubs } = useHubs();
  const hubDisplayName = hubs.find((h) => h.slug === hub)?.displayName || hub;
  const [status, setStatus] = useState('loading');
  const [points, setPoints] = useState([]);
  const [metric, setMetric] = useState('spreadPercent');
  const [iconFailed, setIconFailed] = useState(false);
  const [sectionTab, setSectionTab] = useState('priceHistory');
  const [ordersStatus, setOrdersStatus] = useState('loading');
  const [buyOrders, setBuyOrders] = useState([]);
  const [sellOrders, setSellOrders] = useState([]);

  useEffect(() => {
    setIconFailed(false);
  }, [typeId]);

  // eve-026: fetches live order-book data only once the Market Orders tab is actually selected
  // (not eagerly on mount, alongside the history fetch above) - GET /market/items/{typeId}/orders
  // is explicitly non-cached per eve-023, so refetching every time this tab is (re-)selected is
  // the intended behavior, not an oversight.
  useEffect(() => {
    if (sectionTab !== 'marketOrders') {
      return undefined;
    }
    let ignore = false;
    setOrdersStatus('loading');
    const url = `${getHistoryBaseEndpoint()}/${typeId}/orders`;
    fetch(url)
      .then((response) => {
        if (!response.ok) {
          throw new Error(`Request failed with status ${response.status}`);
        }
        return response.json();
      })
      .then((body) => {
        if (ignore) {
          return;
        }
        setBuyOrders(body.buyOrders);
        setSellOrders(body.sellOrders);
        setOrdersStatus('success');
      })
      .catch(() => {
        if (ignore) {
          return;
        }
        setOrdersStatus('error');
      });
    return () => {
      ignore = true;
    };
  }, [typeId, sectionTab]);

  useEffect(() => {
    let ignore = false;
    setStatus('loading');
    const url = buildHistoryUrl(typeId, hub);
    fetch(url)
      .then((response) => {
        if (!response.ok) {
          throw new Error(`Request failed with status ${response.status}`);
        }
        return response.json();
      })
      .then((body) => {
        if (ignore) {
          return;
        }
        setPoints(body.map(mapHistoryPoint));
        setStatus('success');
      })
      .catch(() => {
        if (ignore) {
          return;
        }
        setStatus('error');
      });
    return () => {
      ignore = true;
    };
  }, [typeId, hub]);

  // The dashboard's search string is carried forward via navigation state (set on the row
  // <Link> in TradingProfitDashboard) rather than relying on browser history depth, since
  // react-router-dom v6's <Link to={-1}> has no such numeric "go back" support and a direct
  // deep link here has no prior history entry to pop back to. Falls back to "/" (the
  // dashboard's defaults) when arriving here any other way, e.g. a bookmarked/typed URL.
  const fromSearch =
    location.state && typeof location.state.fromSearch === 'string' ? location.state.fromSearch : '';
  const backLink = (
    <Link to={`/${fromSearch}`} className="item-detail__back-link">
      ← Back to dashboard
    </Link>
  );

  // The section tabs (Price History vs Market Orders) must stay reachable regardless of price
  // history's own load state (MEDIUM-2 code review finding): the order book is live ESI data
  // entirely unrelated to price history, so an item with zero snapshots in the last 7 days (a
  // real, valid "200 []" per eve-015) or a failed history fetch must not hide the Market Orders
  // tab. Only the header stats block genuinely needs at least one history point to exist.
  const hasHistory = status === 'success' && points.length > 0;
  const latest = hasHistory ? points[points.length - 1] : null;
  const isPrice = metric === 'price';
  const primaryValues = hasHistory
    ? isPrice
      ? points.map((point) => point.buyPrice)
      : points.map((point) => point[metric])
    : [];
  const secondaryValues = hasHistory && isPrice ? points.map((point) => point.sellPrice) : null;
  const chartRange = hasHistory
    ? secondaryValues
      ? {
          min: Math.min(...primaryValues, ...secondaryValues),
          max: Math.max(...primaryValues, ...secondaryValues),
        }
      : { min: Math.min(...primaryValues), max: Math.max(...primaryValues) }
    : null;
  const primaryPoints = hasHistory ? buildPolylinePoints(primaryValues, chartRange) : '';
  const secondaryPoints = hasHistory && secondaryValues ? buildPolylinePoints(secondaryValues, chartRange) : null;
  const latestAnnotationValue = hasHistory
    ? isPrice
      ? `${latest.buyPrice} / ${latest.sellPrice}`
      : latest[metric]
    : null;

  return (
    <div className="item-detail">
      {backLink}

      {hasHistory && (
        <div className="item-detail__header">
          {iconFailed ? (
            <div className="item-detail__icon" aria-hidden="true">
              {latest.name.charAt(0).toUpperCase()}
            </div>
          ) : (
            <img
              data-testid="item-icon"
              className="item-detail__icon"
              src={`https://images.evetech.net/types/${typeId}/icon`}
              alt=""
              aria-hidden="true"
              onError={() => setIconFailed(true)}
            />
          )}
          <div className="item-detail__title">
            <h1>{latest.name}</h1>
            <p className="item-detail__subtitle">
              {hubDisplayName} · Type ID {typeId}
            </p>
          </div>
          <div className="item-detail__stats">
            <div className="item-detail__stat">
              <span className="item-detail__stat-label">Buy Price</span>
              <span className="item-detail__stat-value" data-testid="stat-buyPrice">
                {latest.buyPrice}
              </span>
            </div>
            <div className="item-detail__stat">
              <span className="item-detail__stat-label">Sell Price</span>
              <span className="item-detail__stat-value" data-testid="stat-sellPrice">
                {latest.sellPrice}
              </span>
            </div>
            <div className="item-detail__stat">
              <span className="item-detail__stat-label">Spread %</span>
              <span className="item-detail__stat-value" data-testid="stat-spreadPercent">
                {latest.spreadPercent}
              </span>
            </div>
            <div className="item-detail__stat">
              <span className="item-detail__stat-label">Cash Flow</span>
              <span className="item-detail__stat-value" data-testid="stat-cashFlow">
                {latest.cashFlow}
              </span>
            </div>
          </div>
        </div>
      )}

      <div className="item-detail__toggles" role="group" aria-label="Item detail section">
        {SECTION_TABS.map(({ key, label }) => {
          const isActive = sectionTab === key;
          return (
            <button
              key={key}
              type="button"
              className={`item-detail__toggle${isActive ? ' item-detail__toggle--active' : ''}`}
              aria-pressed={isActive}
              onClick={() => setSectionTab(key)}
            >
              {label}
            </button>
          );
        })}
      </div>

      {sectionTab === 'priceHistory' && (
        <>
          {status === 'loading' && (
            <p role="status" className="item-detail__message">
              Loading item detail…
            </p>
          )}

          {status === 'error' && (
            <p role="alert" className="item-detail__message item-detail__message--error">
              Unable to load item detail. Please try again later.
            </p>
          )}

          {status === 'success' && points.length === 0 && (
            <p className="item-detail__message">No historical data available for this item yet.</p>
          )}

          {hasHistory && (
            <>
              <div className="item-detail__section">
                <h2>Profit Trend — Last 7 Days</h2>
                <div className="item-detail__toggles" role="group" aria-label="Chart metric">
                  {METRIC_TOGGLES.map(({ key, label }) => {
                    const isActive = metric === key;
                    return (
                      <button
                        key={key}
                        type="button"
                        className={`item-detail__toggle${isActive ? ' item-detail__toggle--active' : ''}`}
                        aria-pressed={isActive}
                        onClick={() => setMetric(key)}
                      >
                        {label}
                      </button>
                    );
                  })}
                </div>
                <svg
                  className="item-detail__chart"
                  viewBox={`0 0 ${CHART_WIDTH} ${CHART_HEIGHT}`}
                  role="img"
                  aria-label="Profit trend chart"
                >
                  {computeGridlineValues(chartRange).map((value, index) => {
                    const y = scaleValueToY(value, chartRange);
                    return (
                      <g key={index}>
                        <line
                          data-testid="chart-gridline"
                          className="item-detail__chart-gridline"
                          x1={CHART_PADDING_LEFT}
                          x2={CHART_WIDTH - CHART_PADDING_RIGHT}
                          y1={y}
                          y2={y}
                        />
                        <text
                          data-testid="chart-y-label"
                          className="item-detail__chart-axis-label"
                          x={CHART_PADDING_LEFT - 6}
                          y={y}
                          textAnchor="end"
                          dominantBaseline="middle"
                        >
                          {formatGridlineLabel(value, metric)}
                        </text>
                      </g>
                    );
                  })}
                  {points.map((point, index) => (
                    <text
                      key={point.date}
                      data-testid="chart-x-label"
                      className="item-detail__chart-axis-label"
                      x={computePointX(index, points.length)}
                      y={CHART_HEIGHT - CHART_PADDING_BOTTOM + 20}
                      textAnchor="middle"
                    >
                      {formatShortDate(point.date)}
                    </text>
                  ))}
                  <polyline
                    data-testid="chart-polyline-primary"
                    points={primaryPoints}
                    fill="none"
                    stroke="#7c5cff"
                    strokeWidth="2"
                  />
                  {secondaryPoints !== null && (
                    <polyline
                      data-testid="chart-polyline-secondary"
                      points={secondaryPoints}
                      fill="none"
                      stroke="#5ee6b0"
                      strokeWidth="2"
                    />
                  )}
                </svg>
                {secondaryPoints !== null && (
                  <div className="item-detail__legend" data-testid="chart-legend">
                    <span className="item-detail__legend-item">
                      <span
                        className="item-detail__legend-swatch item-detail__legend-swatch--buy"
                        aria-hidden="true"
                      />
                      Buy
                    </span>
                    <span className="item-detail__legend-item">
                      <span
                        className="item-detail__legend-swatch item-detail__legend-swatch--sell"
                        aria-hidden="true"
                      />
                      Sell
                    </span>
                  </div>
                )}
                <p data-testid="chart-latest-annotation" className="item-detail__chart-annotation">
                  {`Latest: ${latestAnnotationValue} (${formatDateTime(latest.date)})`}
                </p>
              </div>

              <div className="item-detail__section">
                <h2>Recorded Snapshots</h2>
                <div className="item-detail__table-wrapper">
                  <table className="item-detail__table">
                    <thead>
                      <tr>
                        <th>Date/Time</th>
                        <th>Buy</th>
                        <th>Sell</th>
                        <th>Spread %</th>
                        <th>Cash Flow</th>
                      </tr>
                    </thead>
                    <tbody>
                      {points.map((point) => (
                        <tr key={point.date} data-testid="snapshot-row">
                          <td>{formatDateTime(point.date)}</td>
                          <td>{point.buyPrice}</td>
                          <td>{point.sellPrice}</td>
                          <td>{point.spreadPercent}</td>
                          <td>{point.cashFlow}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            </>
          )}
        </>
      )}

      {sectionTab === 'marketOrders' && (
        <div className="item-detail__section">
          <h2>Market Orders</h2>
          {hub !== DEFAULT_HUB && (
            // eve-034 increment 2: ItemOrderBookService (eve-023) is still hardcoded to Jita
            // server-side - this tab silently keeps showing Jita order-book data even when a
            // different hub is selected elsewhere on this page. Surfaced here rather than hidden,
            // since fixing the backend itself is explicitly out of scope for this round.
            <p className="item-detail__message" data-testid="orders-hub-mismatch-note">
              Note: order book data below is for Jita only - other hubs are not yet supported.
            </p>
          )}
          {ordersStatus === 'loading' && (
            <p role="status" className="item-detail__message">
              Loading market orders…
            </p>
          )}
          {ordersStatus === 'error' && (
            <p role="alert" className="item-detail__message item-detail__message--error">
              Unable to load market orders. Please try again later.
            </p>
          )}
          {ordersStatus === 'success' && buyOrders.length === 0 && sellOrders.length === 0 && (
            <p className="item-detail__message">No open market orders for this item right now.</p>
          )}
          {ordersStatus === 'success' && (buyOrders.length > 0 || sellOrders.length > 0) && (
            <div className="item-detail__orders">
              <div className="item-detail__orders-column">
                <h3>Sell Orders</h3>
                <div className="item-detail__table-wrapper">
                  <table className="item-detail__table" data-testid="sell-orders-table">
                    <thead>
                      <tr>
                        <th>Price</th>
                        <th>Quantity</th>
                        <th>Min Qty</th>
                        <th>Location</th>
                        <th>Duration</th>
                      </tr>
                    </thead>
                    <tbody>
                      {sellOrders.map((order, index) => (
                        <tr key={index} data-testid="sell-order-row">
                          <td>{order.price}</td>
                          <td>{order.volumeRemain}</td>
                          <td>{order.minVolume}</td>
                          {/* Raw numeric location_id only - resolving it to a human station name
                              needs a separate ESI /universe/stations|structures/ lookup, out of
                              scope per the eve-026 story. */}
                          <td>{order.locationId}</td>
                          <td>{order.duration} days</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
              <div className="item-detail__orders-column">
                <h3>Buy Orders</h3>
                <div className="item-detail__table-wrapper">
                  <table className="item-detail__table" data-testid="buy-orders-table">
                    <thead>
                      <tr>
                        <th>Price</th>
                        <th>Quantity</th>
                        <th>Min Qty</th>
                        <th>Location</th>
                        <th>Duration</th>
                      </tr>
                    </thead>
                    <tbody>
                      {buyOrders.map((order, index) => (
                        <tr key={index} data-testid="buy-order-row">
                          <td>{order.price}</td>
                          <td>{order.volumeRemain}</td>
                          <td>{order.minVolume}</td>
                          {/* Raw numeric location_id only - resolving it to a human station name
                              needs a separate ESI /universe/stations|structures/ lookup, out of
                              scope per the eve-026 story. */}
                          <td>{order.locationId}</td>
                          <td>{order.duration} days</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  );
}

export default ItemDetailPage;
