import React, { useEffect, useState } from 'react';
import { getApiBaseUrl } from '../../config/apiBaseUrl';
import { bestPrices, formatExpiresIn, formatInteger, formatIsk, formatRange } from '../../market/orderBook';
import PriceHistoryChart from './PriceHistoryChart';

const HISTORY_RANGES = [30, 90, 365];
const DEFAULT_HISTORY_DAYS = 90;

function useJson(url) {
  const [state, setState] = useState({ status: 'loading', data: null, error: '' });
  useEffect(() => {
    let ignore = false;
    setState({ status: 'loading', data: null, error: '' });
    fetch(url)
      .then((response) => {
        if (!response.ok) {
          throw new Error(`Request failed with status ${response.status}`);
        }
        return response.json();
      })
      .then((data) => {
        if (!ignore) {
          setState({ status: 'success', data, error: '' });
        }
      })
      .catch((error) => {
        if (!ignore) {
          setState({ status: 'error', data: null, error: error.message });
        }
      });
    return () => {
      ignore = true;
    };
  }, [url]);
  return state;
}

function StatTile({ label, value, tone }) {
  return (
    <div className="market-item__stat">
      <div className="market-item__stat-label">{label}</div>
      <div className={`market-item__stat-value${tone ? ` market-item__stat-value--${tone}` : ''}`}>{value}</div>
    </div>
  );
}

function OrdersTable({ title, tone, orders, isBuy }) {
  return (
    <section className="market-item__orders" aria-label={title}>
      <h2 className={`market-item__orders-title market-item__orders-title--${tone}`}>{title}</h2>
      {/* The wrapper is always there, so an empty side keeps the same box as the other one. */}
      <div className="market-item__table-wrapper">
        {orders.length === 0 ? (
          <p className="market-item__muted">No {title.toLowerCase()} here.</p>
        ) : (
          <table className="market-item__table">
            <thead>
              <tr>
                <th scope="col" className="market-item__num">Quantity</th>
                <th scope="col" className="market-item__num">Price (ISK)</th>
                <th scope="col">Location</th>
                {isBuy && <th scope="col">Range</th>}
                {isBuy && <th scope="col" className="market-item__num">Min vol.</th>}
                <th scope="col">Expires in</th>
              </tr>
            </thead>
            <tbody>
              {orders.map((order, index) => (
                <tr key={`${order.locationId}-${order.price}-${order.issued}-${index}`}>
                  <td className="market-item__num">{formatInteger(order.volumeRemain)}</td>
                  <td className={`market-item__num market-item__price--${tone}`}>{formatIsk(order.price)}</td>
                  <td>{order.locationName || order.locationId}</td>
                  {isBuy && <td>{formatRange(order.range)}</td>}
                  {isBuy && <td className="market-item__num">{formatInteger(order.minVolume)}</td>}
                  <td>{formatExpiresIn(order.issued, order.duration)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </section>
  );
}

// eve-035: the right-hand side of the Market page for one item - header, stats, and the
// Order book / Price history tabs, all for the selected hub.
function MarketItemPanel({ typeId, item, hub, hubName, onAddToMultibuy, hubSelect }) {
  const [tab, setTab] = useState('orders');
  const [stationOnly, setStationOnly] = useState(true);
  const [historyDays, setHistoryDays] = useState(DEFAULT_HISTORY_DAYS);
  const base = getApiBaseUrl();
  const orders = useJson(`${base}/market/items/${typeId}/orders?hub=${encodeURIComponent(hub)}`);
  // Always fetch the full year and slice client-side, so switching the range needs no refetch.
  const history = useJson(`${base}/market/items/${typeId}/market-history?hub=${encodeURIComponent(hub)}&days=365`);

  const name = item ? item.name : `Type ${typeId}`;
  const book = orders.data;
  const stats = book ? bestPrices(book) : null;
  const hubStationName =
    (book && [...book.sellOrders, ...book.buyOrders].find((order) => order.atHubStation)?.locationName) || `${hubName} trade hub`;
  const historyPoints = history.data ? history.data.slice(-historyDays) : [];
  const latestVolume = history.data && history.data.length > 0 ? history.data[history.data.length - 1].volume : null;
  const visible = (list) => (stationOnly ? list.filter((order) => order.atHubStation) : list);

  return (
    <article className="market-item">
      <header className="market-item__header">
        <div className="market-item__icon" aria-hidden="true">
          {name.charAt(0)}
        </div>
        <div className="market-item__title">
          {item && <div className="market-item__muted">{item.path.join(' / ')}</div>}
          <h1 className="market-item__name">{name}</h1>
          <div className="market-item__muted">{hubStationName}</div>
        </div>
        <div className="market-item__actions">
          {hubSelect}
          <button type="button" className="market-item__add" onClick={() => onAddToMultibuy({ typeId, name })}>
            + Add to Multibuy
          </button>
        </div>
      </header>

      <div className="market-item__stats">
        <StatTile label="Best sell" tone="sell" value={stats && stats.bestSell !== null ? `${formatIsk(stats.bestSell)} ISK` : '—'} />
        <StatTile label="Best buy" tone="buy" value={stats && stats.bestBuy !== null ? `${formatIsk(stats.bestBuy)} ISK` : '—'} />
        <StatTile label="Spread" value={stats && stats.spreadPercent !== null ? `${stats.spreadPercent.toFixed(2)}%` : '—'} />
        <StatTile label="Daily volume" value={latestVolume !== null ? formatInteger(latestVolume) : '—'} />
      </div>

      <div className="market-item__tabs" role="tablist" aria-label="Item views">
        <button type="button" role="tab" aria-selected={tab === 'orders'} className="market-item__tab" onClick={() => setTab('orders')}>
          Order book
        </button>
        <button type="button" role="tab" aria-selected={tab === 'history'} className="market-item__tab" onClick={() => setTab('history')}>
          Price history
        </button>
      </div>

      {tab === 'orders' && (
        <div role="tabpanel" aria-label="Order book" className="market-item__panel market-item__panel--orders">
          <label className="market-item__toggle">
            <input type="checkbox" checked={stationOnly} onChange={(event) => setStationOnly(event.target.checked)} />
            Only orders at {hubStationName}
          </label>
          {orders.status === 'loading' && <p className="market-item__muted">Loading orders…</p>}
          {orders.status === 'error' && (
            <p role="alert" className="market-item__error">
              Could not load orders: {orders.error}
            </p>
          )}
          {book && (
            <>
              <OrdersTable title="Sellers" tone="sell" orders={visible(book.sellOrders)} isBuy={false} />
              <OrdersTable title="Buyers" tone="buy" orders={visible(book.buyOrders)} isBuy />
            </>
          )}
        </div>
      )}

      {tab === 'history' && (
        <div role="tabpanel" aria-label="Price history" className="market-item__panel">
          <div className="market-item__ranges" role="group" aria-label="History range">
            {HISTORY_RANGES.map((days) => (
              <button
                key={days}
                type="button"
                aria-pressed={historyDays === days}
                className="market-item__range"
                onClick={() => setHistoryDays(days)}
              >
                {days === 365 ? '1 year' : `${days} days`}
              </button>
            ))}
          </div>
          {history.status === 'loading' && <p className="market-item__muted">Loading price history…</p>}
          {history.status === 'error' && (
            <p role="alert" className="market-item__error">
              Could not load price history: {history.error}
            </p>
          )}
          {history.status === 'success' && <PriceHistoryChart points={historyPoints} />}
        </div>
      )}
    </article>
  );
}

export default MarketItemPanel;
