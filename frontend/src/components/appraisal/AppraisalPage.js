import React, { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { getApiBaseUrl } from '../../config/apiBaseUrl';
import { useHubs } from '../../hooks/useHubs';
import { formatDataTime } from '../../market/interHub';
import './AppraisalPage.css';

const DEFAULT_HUB = 'jita';
// The pasted list survives switching sections and reloads within the tab, like the other pages'
// URL state; it is too long for the URL itself.
export const APPRAISAL_TEXT_KEY = 'eve.appraisalText';

function getAppraisalEndpoint() {
  return `${getApiBaseUrl()}/market/appraisal`;
}

const iskFormat = new Intl.NumberFormat('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const volumeFormat = new Intl.NumberFormat('en-US', { maximumFractionDigits: 2 });
const quantityFormat = new Intl.NumberFormat('en-US');

// 606000 -> "606,000.00 ISK", null -> "—".
export function formatIsk(value) {
  return value === null || value === undefined ? '—' : `${iskFormat.format(value)} ISK`;
}

export function formatVolume(value) {
  return value === null || value === undefined ? '—' : `${volumeFormat.format(value)} m³`;
}

function readStoredText() {
  try {
    return window.sessionStorage.getItem(APPRAISAL_TEXT_KEY) || '';
  } catch (error) {
    return '';
  }
}

// eve-043: paste a list of items from the game and see what it is worth at a hub - first of all
// the quick-sell value, everything sold straight into the best buy orders. Prices are the hub's
// latest sync, the same the rest of the site shows.
function AppraisalPage() {
  const [searchParams, setSearchParams] = useSearchParams();
  const hub = searchParams.get('hub') || DEFAULT_HUB;
  const { hubs } = useHubs();
  const [text, setText] = useState(readStoredText);
  const [result, setResult] = useState({ status: 'idle', data: null, message: '' });

  const hubOptions = hubs.length > 0 ? hubs : [{ slug: hub, displayName: hub }];
  const hubName = (hubs.find((h) => h.slug === hub) || { displayName: hub }).displayName;

  function appraise(forHub) {
    if (!text.trim()) {
      setResult({ status: 'error', data: null, message: 'Paste at least one item.' });
      return;
    }
    setResult((previous) => ({ ...previous, status: 'loading', message: '' }));
    fetch(getAppraisalEndpoint(), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ hub: forHub, text }),
    })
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
      .then((body) => setResult({ status: 'success', data: body, message: '' }))
      .catch((error) => setResult({ status: 'error', data: null, message: error.userMessage || '' }));
  }

  function handleTextChange(value) {
    setText(value);
    try {
      window.sessionStorage.setItem(APPRAISAL_TEXT_KEY, value);
    } catch (error) {
      // Storage full or disabled: the list just won't survive a reload.
    }
  }

  function handleHubChange(slug) {
    const next = new URLSearchParams(searchParams);
    if (slug === DEFAULT_HUB) {
      next.delete('hub');
    } else {
      next.set('hub', slug);
    }
    setSearchParams(next, { replace: true });
    // A list already valued is revalued at the new hub straight away.
    if (result.data) {
      appraise(slug);
    }
  }

  function handleClear() {
    handleTextChange('');
    setResult({ status: 'idle', data: null, message: '' });
  }

  function renderTotals(data) {
    const priced = data.items.filter((item) => item.buyPrice !== null).length;
    return (
      <section className="appraisal__totals" aria-label="Totals">
        <div className="appraisal__total appraisal__total--main">
          <span className="appraisal__total-label">{`Quick sell (${hubName} buy)`}</span>
          <span className="appraisal__total-value" data-testid="quick-sell-total">{formatIsk(data.buyTotal)}</span>
        </div>
        <div className="appraisal__total">
          <span className="appraisal__total-label">Split</span>
          <span className="appraisal__total-value">{formatIsk(data.splitTotal)}</span>
        </div>
        <div className="appraisal__total">
          <span className="appraisal__total-label">{`${hubName} sell`}</span>
          <span className="appraisal__total-value">{formatIsk(data.sellTotal)}</span>
        </div>
        <div className="appraisal__total">
          <span className="appraisal__total-label">Volume</span>
          <span className="appraisal__total-value">{formatVolume(data.volumeTotal)}</span>
        </div>
        <p className="appraisal__note">
          {`${priced} of ${data.items.length} item types priced`}
          {data.pricesAsOf ? ` · prices from the ${formatDataTime(data.pricesAsOf)} UTC sync` : ''}
        </p>
      </section>
    );
  }

  function renderResult() {
    if (result.status === 'loading' && !result.data) {
      return (
        <p role="status" className="appraisal__message">
          Appraising…
        </p>
      );
    }
    if (result.status === 'error') {
      return (
        <p role="alert" className="appraisal__message appraisal__message--error">
          {result.message || 'Unable to appraise the list. Please try again later.'}
        </p>
      );
    }
    if (!result.data) {
      return null;
    }
    const data = result.data;
    return (
      <div className={result.status === 'loading' ? 'appraisal__result appraisal__result--busy' : 'appraisal__result'}>
        {renderTotals(data)}
        {data.items.length > 0 && (
          <div className="appraisal__table-wrapper">
            <table className="appraisal__table">
              <thead>
                <tr>
                  <th scope="col" className="appraisal__name-column">Item</th>
                  <th scope="col">Quantity</th>
                  <th scope="col">{`${hubName} buy`}</th>
                  <th scope="col">Quick sell total</th>
                  <th scope="col">{`${hubName} sell`}</th>
                  <th scope="col">Sell total</th>
                  <th scope="col">Volume</th>
                </tr>
              </thead>
              <tbody>
                {data.items.map((item) => (
                  <tr key={item.typeId} className={item.buyPrice === null ? 'appraisal__row--unpriced' : undefined}>
                    <th scope="row" className="appraisal__name-column">
                      <Link to={`/market/${item.typeId}${hub === DEFAULT_HUB ? '' : `?hub=${hub}`}`} className="appraisal__item-link">
                        {item.name}
                      </Link>
                    </th>
                    <td>{quantityFormat.format(item.quantity)}</td>
                    <td>{formatIsk(item.buyPrice)}</td>
                    <td className="appraisal__strong">{formatIsk(item.buyTotal)}</td>
                    <td>{formatIsk(item.sellPrice)}</td>
                    <td>{formatIsk(item.sellTotal)}</td>
                    <td>{formatVolume(item.totalVolume)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {data.unknownLines.length > 0 && (
          <section className="appraisal__unknown" aria-label="Not recognised">
            <h2 className="appraisal__unknown-title">{`Not recognised (${data.unknownLines.length})`}</h2>
            <ul>
              {data.unknownLines.map((line, index) => (
                // eslint-disable-next-line react/no-array-index-key
                <li key={index}>{line}</li>
              ))}
            </ul>
          </section>
        )}
      </div>
    );
  }

  return (
    <div className="appraisal">
      <header className="appraisal__header">
        <div>
          <h1 className="appraisal__title">Appraisal</h1>
          <p className="appraisal__subtitle">
            Paste items from your inventory, a contract, a cargo scan or a fitting to see what they fetch when sold
            straight into the buy orders.
          </p>
        </div>
      </header>
      <form
        className="appraisal__form"
        onSubmit={(event) => {
          event.preventDefault();
          appraise(hub);
        }}
      >
        <label className="appraisal__field appraisal__field--text">
          Items
          <textarea
            className="appraisal__textarea"
            value={text}
            onChange={(event) => handleTextChange(event.target.value)}
            placeholder={'Tritanium\t10000\n5 x Rifter\nHobgoblin I x10'}
            rows={10}
            spellCheck={false}
          />
        </label>
        <div className="appraisal__controls">
          <label className="appraisal__field">
            Hub
            <select className="appraisal__select" value={hub} onChange={(event) => handleHubChange(event.target.value)}>
              {hubOptions.map((option) => (
                <option key={option.slug} value={option.slug}>
                  {option.displayName}
                </option>
              ))}
            </select>
          </label>
          <button type="submit" className="appraisal__button appraisal__button--primary" disabled={result.status === 'loading'}>
            Appraise
          </button>
          <button type="button" className="appraisal__button" onClick={handleClear}>
            Clear
          </button>
        </div>
      </form>
      {renderResult()}
    </div>
  );
}

export default AppraisalPage;
