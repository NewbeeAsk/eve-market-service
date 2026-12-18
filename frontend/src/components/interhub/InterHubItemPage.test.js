import React from 'react';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import InterHubItemPage from './InterHubItemPage';

const API = 'http://localhost:8080';
const HUBS_URL = `${API}/market/hubs`;

const HISTORY = {
  typeId: 28659,
  name: 'Paladin',
  points: [
    {
      date: '2026-12-15',
      fromBuyPrice: 881000000,
      fromSellPrice: 934000000,
      toBuyPrice: 943700000,
      toSellPrice: 1003000000,
      instantProfitPct: 1.04,
      orderProfitPct: 13.85,
      fromTurnover: 51950100000,
      toTurnover: 7962200000,
    },
    {
      date: '2026-12-16',
      fromBuyPrice: 873400000,
      fromSellPrice: 935000000,
      toBuyPrice: 945200000,
      toSellPrice: 1049000000,
      instantProfitPct: 1.09,
      orderProfitPct: 20.1,
      fromTurnover: 33916000000,
      toTurnover: 11086400000,
    },
  ],
};

function okJson(body) {
  return Promise.resolve({ ok: true, json: () => Promise.resolve(body) });
}

function mockApi(history = HISTORY) {
  global.fetch = jest.fn((url) => {
    if (url === HUBS_URL) return okJson([{ slug: 'jita', displayName: 'Jita' }, { slug: 'amarr', displayName: 'Amarr' }]);
    if (url.startsWith(`${API}/market/inter-hub/items/`)) return okJson(history);
    throw new Error(`Unexpected fetch to ${url}`);
  });
}

function LocationProbe() {
  const location = useLocation();
  return <p data-testid="location">{`${location.pathname}${location.search}`}</p>;
}

function renderAt(entry) {
  return render(
    <MemoryRouter initialEntries={[entry]}>
      <Routes>
        <Route path="/inter-hub/:typeId" element={<InterHubItemPage />} />
        <Route path="/inter-hub" element={<p>List page</p>} />
      </Routes>
      <LocationProbe />
    </MemoryRouter>
  );
}

describe('InterHubItemPage', () => {
  afterEach(() => {
    delete global.fetch;
    window.localStorage.clear();
  });

  test('shows the item, today\'s prices and profits, the chart and the daily rows newest first', async () => {
    mockApi();
    renderAt('/inter-hub/28659');

    expect(await screen.findByRole('heading', { name: 'Paladin', level: 1 })).toBeInTheDocument();
    expect(global.fetch).toHaveBeenCalledWith(`${API}/market/inter-hub/items/28659/history?from=jita&to=amarr&days=30`);
    expect(screen.getByText('Order profit %', { selector: '.inter-hub__tile-label' }).nextSibling).toHaveTextContent('+20.1%');
    expect(screen.getByRole('img', { name: /prices over 2 days/i })).toBeInTheDocument();
    expect(screen.getByText('2 of 30 days so far: the history fills up as daily syncs run.')).toBeInTheDocument();

    const rows = within(screen.getByRole('region', { name: /daily rows/i })).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('16 Dec 2026');
    expect(rows[2]).toHaveTextContent('15 Dec 2026');
    expect(rows[2]).toHaveTextContent('+13.9%');
  });

  test('the range buttons narrow the chart and the rows', async () => {
    mockApi({ ...HISTORY, points: Array.from({ length: 10 }, (_, index) => ({ ...HISTORY.points[1], date: `2026-12-${String(index + 7).padStart(2, '0')}` })) });
    renderAt('/inter-hub/28659');
    await screen.findByRole('heading', { name: 'Paladin', level: 1 });
    expect(within(screen.getByRole('region', { name: /daily rows/i })).getAllByRole('row')).toHaveLength(11);

    userEvent.click(screen.getByRole('button', { name: '7d' }));

    expect(screen.getByRole('button', { name: '7d' })).toHaveAttribute('aria-pressed', 'true');
    expect(within(screen.getByRole('region', { name: /daily rows/i })).getAllByRole('row')).toHaveLength(8);
    expect(screen.getByRole('img', { name: /prices over 7 days/i })).toBeInTheDocument();
  });

  test('the reverse-route link and the Multibuy button', async () => {
    mockApi();
    renderAt('/inter-hub/28659?from=amarr&to=jita');
    await screen.findByRole('heading', { name: 'Paladin', level: 1 });
    expect(global.fetch).toHaveBeenCalledWith(`${API}/market/inter-hub/items/28659/history?from=amarr&to=jita&days=30`);

    userEvent.click(screen.getByRole('button', { name: '+ Add to Multibuy' }));
    expect(screen.getByRole('button', { name: '− Remove from Multibuy' })).toBeInTheDocument();
    expect(JSON.parse(window.localStorage.getItem('eve.multibuyList'))).toEqual([{ typeId: 28659, name: 'Paladin', quantity: 1 }]);

    userEvent.click(screen.getByRole('link', { name: /jita → amarr/i }));
    expect(screen.getByTestId('location')).toHaveTextContent(/^\/inter-hub\/28659$/);
    expect(await screen.findByRole('link', { name: /amarr → jita/i })).toBeInTheDocument();
  });

  test('says so when the route has no rows for the item', async () => {
    mockApi({ typeId: 28659, name: 'Paladin', points: [] });
    renderAt('/inter-hub/28659');

    expect(await screen.findByText('No data for Paladin on Jita → Amarr in the last 30 days.')).toBeInTheDocument();
  });

  test('the back link returns to the list', async () => {
    mockApi();
    renderAt('/inter-hub/28659');
    await screen.findByRole('heading', { name: 'Paladin', level: 1 });

    userEvent.click(screen.getByRole('link', { name: /back to inter-hub trading/i }));

    expect(screen.getByText('List page')).toBeInTheDocument();
  });
});
