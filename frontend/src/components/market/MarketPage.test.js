import React from 'react';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import MarketPage from './MarketPage';

const API = 'http://localhost:8080';
const GROUPS_URL = `${API}/market/groups`;
const HUBS_URL = `${API}/market/hubs`;

const TREE = [
  {
    id: 475,
    name: 'Manufacture & Research',
    children: [
      {
        id: 1857,
        name: 'Minerals',
        children: [],
        items: [
          { typeId: 35, name: 'Pyerite' },
          { typeId: 34, name: 'Tritanium' },
        ],
      },
    ],
    items: [],
  },
  { id: 4, name: 'Ships', children: [], items: [{ typeId: 603, name: 'Merlin' }] },
  // ESI really has a market group with an empty name (2266).
  { id: 2266, name: '', children: [], items: [] },
];

const HUBS = [
  { slug: 'jita', displayName: 'Jita' },
  { slug: 'amarr', displayName: 'Amarr' },
];

const JITA_STATION = 'Jita IV - Moon 4 - Caldari Navy Assembly Plant';
const FAR_STATION = 'Perimeter II - Moon 1 - Caldari Navy Testing Facilities';
const ISSUED = new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString();

const ORDER_BOOK = {
  sellOrders: [
    { price: 4.55, volumeRemain: 1000000, minVolume: 1, range: 'region', locationId: '60003760', issued: ISSUED, duration: 90, locationName: JITA_STATION, atHubStation: true },
    { price: 4.4, volumeRemain: 5000, minVolume: 1, range: 'region', locationId: '60000001', issued: ISSUED, duration: 90, locationName: FAR_STATION, atHubStation: false },
  ],
  buyOrders: [
    { price: 4.1, volumeRemain: 250000, minVolume: 1, range: 'station', locationId: '60003760', issued: ISSUED, duration: 90, locationName: JITA_STATION, atHubStation: true },
  ],
};

const HISTORY = [
  { date: '2026-12-14', average: 4.0, highest: 4.2, lowest: 3.9, volume: 1000, orderCount: 10 },
  { date: '2026-12-15', average: 4.3, highest: 4.5, lowest: 4.1, volume: 6203771528, orderCount: 2284 },
];

function okJson(body) {
  return Promise.resolve({ ok: true, json: () => Promise.resolve(body) });
}

function mockApi({ groups = okJson(TREE) } = {}) {
  global.fetch = jest.fn((url) => {
    if (url === GROUPS_URL) return typeof groups === 'function' ? groups() : groups;
    if (url === HUBS_URL) return okJson(HUBS);
    if (url.includes('/orders?hub=')) return okJson(ORDER_BOOK);
    if (url.includes('/market-history?hub=')) return okJson(HISTORY);
    throw new Error(`Unexpected fetch to ${url}`);
  });
}

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{location.pathname + location.search}</div>;
}

function renderAt(entry) {
  return render(
    <MemoryRouter initialEntries={[entry]}>
      <Routes>
        <Route path="/market" element={<MarketPage />} />
        <Route path="/market/:typeId" element={<MarketPage />} />
      </Routes>
      <LocationProbe />
    </MemoryRouter>
  );
}

describe('MarketPage', () => {
  afterEach(() => {
    delete global.fetch;
    window.localStorage.clear();
  });

  test('shows the root market groups and a prompt to pick an item', async () => {
    mockApi();
    renderAt('/market');

    expect(await screen.findByRole('button', { name: 'Manufacture & Research' })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByRole('button', { name: 'Ships' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '(unnamed group)' })).toBeInTheDocument();
    expect(screen.getByText(/pick an item in the market browser/i)).toBeInTheDocument();
  });

  test('groups expand and collapse, revealing subgroups and items', async () => {
    mockApi();
    renderAt('/market');

    userEvent.click(await screen.findByRole('button', { name: 'Manufacture & Research' }));
    userEvent.click(screen.getByRole('button', { name: 'Minerals' }));
    expect(screen.getByRole('link', { name: 'Tritanium' })).toBeInTheDocument();

    userEvent.click(screen.getByRole('button', { name: 'Manufacture & Research' }));
    expect(screen.queryByRole('link', { name: 'Tritanium' })).not.toBeInTheDocument();
  });

  test('clicking an item opens it: name, group path, stats and both order tables for the hub', async () => {
    mockApi();
    renderAt('/market');

    userEvent.click(await screen.findByRole('button', { name: 'Manufacture & Research' }));
    userEvent.click(screen.getByRole('button', { name: 'Minerals' }));
    userEvent.click(screen.getByRole('link', { name: 'Tritanium' }));

    expect(screen.getByTestId('location')).toHaveTextContent('/market/34');
    expect(await screen.findByRole('heading', { level: 1, name: 'Tritanium' })).toBeInTheDocument();
    expect(screen.getByText('Manufacture & Research / Minerals')).toBeInTheDocument();
    expect(global.fetch).toHaveBeenCalledWith(`${API}/market/items/34/orders?hub=jita`);
    expect(global.fetch).toHaveBeenCalledWith(`${API}/market/items/34/market-history?hub=jita&days=365`);

    const sellers = await screen.findByRole('region', { name: 'Sellers' });
    expect(within(sellers).getByText('4.55')).toBeInTheDocument();
    expect(within(sellers).getByText('1,000,000')).toBeInTheDocument();
    expect(within(sellers).getByText(JITA_STATION)).toBeInTheDocument();
    const buyers = screen.getByRole('region', { name: 'Buyers' });
    expect(within(buyers).getByText('Station')).toBeInTheDocument();

    // Best prices come from hub-station orders only: 4.40 sits elsewhere in the region.
    expect(screen.getByText('4.55 ISK')).toBeInTheDocument();
    expect(screen.getByText('4.10 ISK')).toBeInTheDocument();
    expect(screen.getByText('9.89%')).toBeInTheDocument();
    expect(screen.getByText('6,203,771,528')).toBeInTheDocument();
  });

  test('orders elsewhere in the region are hidden until "only this station" is unticked', async () => {
    mockApi();
    renderAt('/market/34');

    const sellers = await screen.findByRole('region', { name: 'Sellers' });
    expect(within(sellers).queryByText(FAR_STATION)).not.toBeInTheDocument();

    userEvent.click(screen.getByRole('checkbox', { name: /only orders at/i }));

    expect(within(screen.getByRole('region', { name: 'Sellers' })).getByText(FAR_STATION)).toBeInTheDocument();
  });

  test('opening an item by URL unfolds its groups in the tree and marks it current', async () => {
    mockApi();
    renderAt('/market/34');

    const link = await screen.findByRole('link', { name: 'Tritanium' });
    expect(link).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('button', { name: 'Minerals' })).toHaveAttribute('aria-expanded', 'true');
  });

  test('search swaps the tree for matching items', async () => {
    mockApi();
    renderAt('/market');
    await screen.findByRole('button', { name: 'Ships' });

    userEvent.type(screen.getByRole('searchbox', { name: /search/i }), 'mer');

    const results = screen.getByRole('navigation', { name: 'Search results' });
    expect(within(results).getByRole('link', { name: 'Merlin' })).toHaveAttribute('href', '/market/603');
    expect(screen.queryByRole('button', { name: 'Ships' })).not.toBeInTheDocument();

    userEvent.clear(screen.getByRole('searchbox', { name: /search/i }));
    userEvent.type(screen.getByRole('searchbox', { name: /search/i }), 'zzz');
    expect(screen.getByText(/no items match/i)).toBeInTheDocument();
  });

  test('changing the hub refetches for that hub and keeps it in the URL and the item links', async () => {
    mockApi();
    renderAt('/market/34');
    await screen.findByRole('region', { name: 'Sellers' });

    const select = await screen.findByRole('combobox', { name: /trade hub/i });
    await waitFor(() => expect(select.options).toHaveLength(2));
    userEvent.selectOptions(select, 'amarr');

    expect(screen.getByTestId('location')).toHaveTextContent('/market/34?hub=amarr');
    await waitFor(() => expect(global.fetch).toHaveBeenCalledWith(`${API}/market/items/34/orders?hub=amarr`));
    expect(screen.getByRole('link', { name: 'Tritanium' })).toHaveAttribute('href', '/market/34?hub=amarr');
    // The panel remounts for the new hub; let its order book load before the test ends.
    expect(await screen.findByRole('region', { name: 'Sellers' })).toBeInTheDocument();
  });

  test('the price history tab draws the chart and switches range without refetching', async () => {
    mockApi();
    renderAt('/market/34');
    await screen.findByRole('region', { name: 'Sellers' });

    userEvent.click(screen.getByRole('tab', { name: 'Price history' }));

    expect(await screen.findByRole('img', { name: /average price over 2 days/i })).toBeInTheDocument();
    const historyCalls = global.fetch.mock.calls.filter(([url]) => url.includes('market-history')).length;
    userEvent.click(screen.getByRole('button', { name: '30 days' }));
    expect(screen.getByRole('button', { name: '30 days' })).toHaveAttribute('aria-pressed', 'true');
    expect(global.fetch.mock.calls.filter(([url]) => url.includes('market-history'))).toHaveLength(historyCalls);
  });

  test('"Add to Multibuy" puts the item in the sidebar Multibuy list', async () => {
    mockApi();
    renderAt('/market/34');
    await screen.findByRole('heading', { level: 1, name: 'Tritanium' });

    userEvent.click(screen.getByRole('button', { name: /add to multibuy/i }));
    userEvent.click(screen.getByRole('tab', { name: 'Multibuy (1)' }));

    expect(screen.getByRole('spinbutton', { name: /quantity of tritanium/i })).toHaveValue(1);
  });

  test('a failed group tree load is reported', async () => {
    mockApi({ groups: Promise.resolve({ ok: false, status: 502, json: () => Promise.resolve({}) }) });
    renderAt('/market');

    expect(await screen.findByRole('alert')).toHaveTextContent(/could not load market groups/i);
  });

  test('while the tree is still building, the browser says so', async () => {
    mockApi({ groups: () => new Promise(() => {}) });
    renderAt('/market');

    expect(screen.getByText(/loading market groups/i)).toBeInTheDocument();
    await act(async () => {});
  });
});
