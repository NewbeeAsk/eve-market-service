import React, { useEffect, useState } from 'react';
import { Link, useLocation, useParams, useSearchParams } from 'react-router-dom';
import { getApiBaseUrl } from '../../config/apiBaseUrl';
import { useHubs } from '../../hooks/useHubs';
import { useMultibuyList } from '../../hooks/useMultibuyList';
import {
  DEFAULT_FROM,
  DEFAULT_TO,
  formatCompactIsk,
  formatDay,
  formatPercent,
  HISTORY_DAYS,
  profitTone,
  routeQuery,
} from '../../market/interHub';
import InterHubChart, { SERIES } from './InterHubChart';
import './InterHubPage.css';

const RANGES = [7, 14, 30];

function hubName(hubs, slug) {
  const hub = hubs.find((candidate) => candidate.slug === slug);
  return hub ? hub.displayName : slug;
}

// eve-037: one item on one route over the last 30 days: today's prices and profits, a price
// chart and the daily rows the backend keeps (one per day both hubs were synced).
function InterHubItemPage() {
  const { typeId } = useParams();
  const [searchParams] = useSearchParams();
  const location = useLocation();
  const from = searchParams.get('from') || DEFAULT_FROM;
  const to = searchParams.get('to') || DEFAULT_TO;
  const { hubs } = useHubs();
  const multibuy = useMultibuyList();
  const [range, setRange] = useState(HISTORY_DAYS);
  const [result, setResult] = useState({ status: 'loading', data: null, message: '' });

  useEffect(() => {
    let ignore = false;
    setResult({ status: 'loading', data: null, message: '' });
    const params = new URLSearchParams({ from, to, days: String(HISTORY_DAYS) });
    fetch(`${getApiBaseUrl()}/market/inter-hub/items/${encodeURIComponent(typeId)}/history?${params}`)
      .then((response) => {
        if (response.ok) {
          return response.json();
        }
        return response
          .json()
          .catch(() => null)
          .then((body) => {
            const error = new Error(`Request failed with status ${response.status}`);
            error.userMessage = body && typeof body.message === 'string' ? body.message : null;
            throw error;
          });
      })
      .then((body) => {
        if (!ignore) setResult({ status: 'success', data: body, message: '' });
      })
      .catch((error) => {
        if (!ignore) setResult({ status: 'error', data: null, message: error.userMessage || '' });
      });
    return () => {
      ignore = true;
    };
  }, [typeId, from, to]);

  const fromName = hubName(hubs, from);
  const toName = hubName(hubs, to);
  const fromSearch = location.state && typeof location.state.fromSearch === 'string' ? location.state.fromSearch : routeQuery(from, to);
  const backLink = (
    <Link to={`/inter-hub${fromSearch}`} className="inter-hub__back">
      ← Back to Inter-Hub Trading
    </Link>
  );

  if (result.status === 'loading') {
    return (
      <div className="inter-hub">
        {backLink}
        <p role="status" className="inter-hub__message">
          Loading history…
        </p>
      </div>
    );
  }
  if (result.status === 'error') {
    return (
      <div className="inter-hub">
        {backLink}
        <p role="alert" className="inter-hub__message inter-hub__message--error">
          {result.message || 'Unable to load this item. Please try again later.'}
        </p>
      </div>
    );
  }

  const { name, points } = result.data;
  const numericTypeId = Number(typeId);
  const title = name || `Item ${typeId}`;
  const latest = points.length > 0 ? points[points.length - 1] : null;
  const shown = points.slice(-range);
  const inMultibuy = multibuy.items.some((item) => item.typeId === numericTypeId);
  const tiles = [
    { label: `${fromName} buy`, value: latest && formatCompactIsk(latest.fromBuyPrice) },
    { label: `${fromName} sell`, value: latest && formatCompactIsk(latest.fromSellPrice) },
    { label: `${toName} buy`, value: latest && formatCompactIsk(latest.toBuyPrice) },
    { label: `${toName} sell`, value: latest && formatCompactIsk(latest.toSellPrice) },
    { label: 'Instant profit %', value: latest && formatPercent(latest.instantProfitPct), tone: latest && profitTone(latest.instantProfitPct) },
    { label: 'Order profit %', value: latest && formatPercent(latest.orderProfitPct), tone: latest && profitTone(latest.orderProfitPct) },
  ];
  const names = { from: fromName, to: toName };

  return (
    <div className="inter-hub">
      {backLink}
      <div className="inter-hub__header">
        <div>
          <h1 className="inter-hub__title">{title}</h1>
          <p className="inter-hub__subtitle">{`${fromName} → ${toName} · last ${HISTORY_DAYS} days, one row per day both hubs were synced`}</p>
        </div>
        <div className="inter-hub__item-actions">
          <Link to={`/inter-hub/${typeId}${routeQuery(to, from)}`} className="inter-hub__action">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
              <path d="M7 4 3 8l4 4" />
              <path d="M3 8h14" />
              <path d="m17 20 4-4-4-4" />
              <path d="M21 16H7" />
            </svg>
            {`${toName} → ${fromName}`}
          </Link>
          {name && (
            <button
              type="button"
              className={`inter-hub__action${inMultibuy ? ' inter-hub__action--remove' : ''}`}
              onClick={() => (inMultibuy ? multibuy.removeItem(numericTypeId) : multibuy.addItem({ typeId: numericTypeId, name }))}
            >
              {inMultibuy ? '− Remove from Multibuy' : '+ Add to Multibuy'}
            </button>
          )}
        </div>
      </div>

      {!latest ? (
        <p className="inter-hub__message">{`No data for ${title} on ${fromName} → ${toName} in the last ${HISTORY_DAYS} days.`}</p>
      ) : (
        <>
          <div className="inter-hub__tiles">
            {tiles.map((tile) => (
              <div key={tile.label} className="inter-hub__tile">
                <div className="inter-hub__tile-label">{tile.label}</div>
                <div className={`inter-hub__tile-value${tile.tone ? ` inter-hub__profit--${tile.tone}` : ''}`}>{tile.value}</div>
              </div>
            ))}
          </div>

          <section className="inter-hub__panel" aria-label="Price history">
            <div className="inter-hub__panel-header">
              <h2 className="inter-hub__panel-title">Prices, ISK</h2>
              <ul className="inter-hub__legend">
                {SERIES.map((series) => (
                  <li key={series.key}>
                    <svg width="22" height="6" aria-hidden="true">
                      <line x1="0" y1="3" x2="22" y2="3" stroke={series.color} strokeWidth="2.5" strokeDasharray={series.dashed ? '5 3' : undefined} />
                    </svg>
                    {`${names[series.hub]} ${series.side}`}
                  </li>
                ))}
              </ul>
              <div className="inter-hub__range" role="group" aria-label="Range">
                {RANGES.map((days) => (
                  <button
                    key={days}
                    type="button"
                    className="inter-hub__range-button"
                    aria-pressed={range === days}
                    onClick={() => setRange(days)}
                  >
                    {`${days}d`}
                  </button>
                ))}
              </div>
            </div>
            <InterHubChart points={shown} fromName={fromName} toName={toName} />
            {points.length < HISTORY_DAYS && (
              <p className="inter-hub__chart-note">{`${points.length} of ${HISTORY_DAYS} days so far: the history fills up as daily syncs run.`}</p>
            )}
          </section>

          <section className="inter-hub__panel" aria-label="Daily rows">
            <h2 className="inter-hub__panel-title">Daily rows</h2>
            <div className="inter-hub__table-wrapper">
              <table className="inter-hub__table">
                <thead>
                  <tr>
                    <th scope="col" className="inter-hub__name-column">Date</th>
                    <th scope="col">{`${fromName} buy`}</th>
                    <th scope="col">{`${fromName} sell`}</th>
                    <th scope="col">{`${toName} buy`}</th>
                    <th scope="col">{`${toName} sell`}</th>
                    <th scope="col">Instant profit %</th>
                    <th scope="col">Order profit %</th>
                    <th scope="col">{`${fromName} turnover`}</th>
                    <th scope="col">{`${toName} turnover`}</th>
                  </tr>
                </thead>
                <tbody>
                  {[...shown].reverse().map((point) => (
                    <tr key={point.date}>
                      <th scope="row" className="inter-hub__name-column">{formatDay(point.date)}</th>
                      <td>{formatCompactIsk(point.fromBuyPrice)}</td>
                      <td>{formatCompactIsk(point.fromSellPrice)}</td>
                      <td>{formatCompactIsk(point.toBuyPrice)}</td>
                      <td>{formatCompactIsk(point.toSellPrice)}</td>
                      <td className={`inter-hub__profit inter-hub__profit--${profitTone(point.instantProfitPct)}`}>
                        {formatPercent(point.instantProfitPct)}
                      </td>
                      <td className={`inter-hub__profit inter-hub__profit--strong inter-hub__profit--${profitTone(point.orderProfitPct)}`}>
                        {formatPercent(point.orderProfitPct)}
                      </td>
                      <td>{formatCompactIsk(point.fromTurnover)}</td>
                      <td>{formatCompactIsk(point.toTurnover)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </section>
        </>
      )}
    </div>
  );
}

export default InterHubItemPage;
