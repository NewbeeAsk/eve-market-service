import React from 'react';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import InterHubPage from './InterHubPage';

const API = 'http://localhost:8080';
const HUBS_URL = `${API}/market/hubs`;
const TRADES_PREFIX = `${API}/market/inter-hub?`;

const HUBS = [
  { slug: 'jita', displayName: 'Jita' },
  { slug: 'amarr', displayName: 'Amarr' },
  { slug: 'dodixie', displayName: 'Dodixie' },
];

const PAGE = {
  content: [
    {
      typeId: 28659,
      name: 'Paladin',
      fromBuyPrice: 873400000,
      fromSellPrice: 935000000,
      toBuyPrice: 945200000,
      toSellPrice: 1049000000,
      instantProfitPct: 1.09,
      orderProfitPct: 20.1,
      fromTurnover: 33916000000,
      toTurnover: 11086400000,
    },
    {
      typeId: 28606,
      name: 'Orca',
      fromBuyPrice: 1177000000,
      fromSellPrice: 1297000000,
      toBuyPrice: 1089000000,
      toSellPrice: null,
      instantProfitPct: -16.04,
      orderProfitPct: null,
      fromTurnover: 27241000000,
      toTurnover: 12915000000,
    },
  ],
  page: 0,
  size: 20,
  totalElements: 2,
  tradeDate: '2026-12-16',
  fromDataAt: '2026-12-16T13:34:12Z',
  toDataAt: '2026-12-16T13:35:40Z',
};

function okJson(body) {
  return Promise.resolve({ ok: true, json: () => Promise.resolve(body) });
}

function mockApi(trades = () => okJson(PAGE)) {
  global.fetch = jest.fn((url) => {
    if (url === HUBS_URL) return okJson(HUBS);
    if (url.startsWith(TRADES_PREFIX)) return trades(url);
    throw new Error(`Unexpected fetch to ${url}`);
  });
}

// Waits for the request the last action started, so the test ends with the page settled.
async function settled() {
  await waitFor(() => expect(document.querySelector('.inter-hub__table-wrapper--busy')).toBeNull());
  await screen.findByRole('link', { name: 'Paladin' });
}

function tradeRequests() {
  return global.fetch.mock.calls.map(([url]) => url).filter((url) => url.startsWith(TRADES_PREFIX));
}

function lastTradeParams() {
  const requests = tradeRequests();
  return new URLSearchParams(requests[requests.length - 1].slice(TRADES_PREFIX.length));
}

function LocationProbe() {
  const location = useLocation();
  return <p data-testid="location">{`${location.pathname}${location.search}`}</p>;
}

function renderAt(entry = '/inter-hub') {
  return render(
    <MemoryRouter initialEntries={[entry]}>
      <Routes>
        <Route path="/inter-hub" element={<InterHubPage />} />
        <Route path="/inter-hub/:typeId" element={<p>Item page</p>} />
      </Routes>
      <LocationProbe />
    </MemoryRouter>
  );
}

describe('InterHubPage', () => {
  afterEach(() => {
    delete global.fetch;
    window.localStorage.clear();
  });

  test('loads Jita → Amarr sorted by order profit and shows both hubs\' prices and profit percentages', async () => {
    mockApi();
    renderAt();

    const row = (await screen.findByRole('link', { name: 'Paladin' })).closest('tr');
    expect(within(row).getByText('873.40M')).toBeInTheDocument();
    expect(within(row).getByText('1.05B')).toBeInTheDocument();
    expect(within(row).getByText('+1.1%')).toBeInTheDocument();
    expect(within(row).getByText('+20.1%')).toBeInTheDocument();
    expect(within(row).getByText('33.92B')).toBeInTheDocument();
    const orcaRow = screen.getByRole('link', { name: 'Orca' }).closest('tr');
    expect(within(orcaRow).getByText('−16.0%')).toBeInTheDocument();
    expect(within(orcaRow).getAllByText('—')).toHaveLength(2);

    const params = lastTradeParams();
    expect(params.get('from')).toBe('jita');
    expect(params.get('to')).toBe('amarr');
    expect(params.get('sort')).toBe('orderProfitPct');
    expect(params.get('order')).toBe('desc');
    expect(params.get('hideJunk')).toBe('true');
    expect(screen.getByRole('columnheader', { name: /order profit %/i })).toHaveAttribute('aria-sort', 'descending');
    expect(await screen.findByText('Data as of: Jita 16 Dec 13:34 · Amarr 16 Dec 13:35 (UTC)')).toBeInTheDocument();
    expect(screen.getByText('Page 1 of 1 · 2 items')).toBeInTheDocument();
  });

  test('the swap button reverses the route, and picking the other hub as From swaps too', async () => {
    mockApi();
    renderAt();
    await screen.findByRole('link', { name: 'Paladin' });

    userEvent.click(screen.getByRole('button', { name: /swap from and to/i }));
    await waitFor(() => expect(lastTradeParams().get('from')).toBe('amarr'));
    expect(lastTradeParams().get('to')).toBe('jita');
    expect(screen.getByTestId('location')).toHaveTextContent('/inter-hub?from=amarr&to=jita');

    userEvent.selectOptions(screen.getByRole('combobox', { name: /from \(buy\)/i }), 'jita');
    await waitFor(() => expect(lastTradeParams().get('from')).toBe('jita'));
    expect(lastTradeParams().get('to')).toBe('amarr');

    userEvent.selectOptions(screen.getByRole('combobox', { name: /to \(sell\)/i }), 'dodixie');
    await waitFor(() => expect(lastTradeParams().get('to')).toBe('dodixie'));
    expect(screen.getByRole('columnheader', { name: /^dodixie sell$/i })).toBeInTheDocument();
    await settled();
  });

  test('clicking a column header sorts by it; clicking again flips the order', async () => {
    mockApi();
    renderAt();
    await screen.findByRole('link', { name: 'Paladin' });

    userEvent.click(screen.getByRole('button', { name: /instant profit %/i }));
    await waitFor(() => expect(lastTradeParams().get('sort')).toBe('instantProfitPct'));
    expect(lastTradeParams().get('order')).toBe('desc');

    userEvent.click(screen.getByRole('button', { name: /instant profit %/i }));
    await waitFor(() => expect(lastTradeParams().get('order')).toBe('asc'));

    userEvent.click(screen.getByRole('button', { name: /^item/i }));
    await waitFor(() => expect(lastTradeParams().get('sort')).toBe('name'));
    expect(lastTradeParams().get('order')).toBe('asc');
    await settled();
  });

  test('range filters and the search box are sent after a pause, and reset to page 1', async () => {
    mockApi();
    renderAt('/inter-hub?page=3');
    await screen.findByRole('link', { name: 'Paladin' });
    const before = tradeRequests().length;

    userEvent.type(screen.getByRole('spinbutton', { name: /order profit % min/i }), '15');
    userEvent.type(screen.getByRole('spinbutton', { name: /amarr turnover min/i }), '1000');
    userEvent.type(screen.getByRole('textbox', { name: /search by item name/i }), 'pal');
    expect(tradeRequests()).toHaveLength(before);

    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 400));
    });
    const params = lastTradeParams();
    expect(params.get('orderProfitPctMin')).toBe('15');
    expect(params.get('toTurnoverMin')).toBe('1000');
    expect(params.get('q')).toBe('pal');
    expect(params.get('page')).toBe('0');
    expect(screen.getByTestId('location')).toHaveTextContent('orderProfitPctMin=15');
  });

  test('the junk filter is on by default and can be turned off', async () => {
    mockApi();
    renderAt();
    await screen.findByRole('link', { name: 'Paladin' });
    const checkbox = screen.getByRole('checkbox', { name: /hide junk orders/i });
    expect(checkbox).toBeChecked();

    userEvent.click(checkbox);

    await waitFor(() => expect(lastTradeParams().get('hideJunk')).toBe('false'));
    expect(screen.getByTestId('location')).toHaveTextContent('hideJunk=false');
    await settled();
  });

  test('the row button adds an item to the Multibuy list once, then removes it', async () => {
    mockApi();
    renderAt();
    const add = await screen.findByRole('button', { name: /add paladin to multibuy list/i });

    userEvent.click(add);

    expect(add).toHaveTextContent('−');
    expect(add).toHaveClass('inter-hub__add-button--added');
    expect(screen.getByRole('button', { name: /multibuy list/i, expanded: false })).toHaveTextContent('1');
    userEvent.click(screen.getByRole('button', { name: /remove paladin from multibuy list/i }));
    expect(screen.getByRole('button', { name: /multibuy list/i, expanded: false })).toHaveTextContent('0');
  });

  test('an item name opens its detail page for the same route', async () => {
    mockApi();
    renderAt('/inter-hub?from=amarr&to=jita');

    userEvent.click(await screen.findByRole('link', { name: 'Paladin' }));

    expect(screen.getByTestId('location')).toHaveTextContent('/inter-hub/28659?from=amarr&to=jita');
  });

  test('a route with no data yet says so', async () => {
    mockApi(() => okJson({ content: [], page: 0, size: 20, totalElements: 0, tradeDate: null, fromDataAt: null, toDataAt: null }));
    renderAt('/inter-hub?to=dodixie');

    expect(await screen.findByText(/no data for jita → dodixie yet/i)).toBeInTheDocument();
  });

  test('a rejected query shows the backend\'s message', async () => {
    mockApi(() =>
      Promise.resolve({ ok: false, status: 400, json: () => Promise.resolve({ message: 'orderProfitPctMin must not be greater than orderProfitPctMax' }) })
    );
    renderAt('/inter-hub?orderProfitPctMin=10&orderProfitPctMax=5');

    expect(await screen.findByRole('alert')).toHaveTextContent('orderProfitPctMin must not be greater than orderProfitPctMax');
  });
});
