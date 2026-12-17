import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom';
import ItemDetailPage from './ItemDetailPage';

const HISTORY_URL = 'http://localhost:8080/market/items/42/history?days=7';
const ORDERS_URL = 'http://localhost:8080/market/items/42/orders';
const HUBS_URL = 'http://localhost:8080/market/hubs';
const FIVE_HUBS_RESPONSE = [
  { slug: 'jita', displayName: 'Jita' },
  { slug: 'amarr', displayName: 'Amarr' },
  { slug: 'dodixie', displayName: 'Dodixie' },
  { slug: 'rens', displayName: 'Rens' },
  { slug: 'hek', displayName: 'Hek' },
];

function sevenPoints() {
  const points = [];
  for (let i = 6; i >= 0; i -= 1) {
    const date = new Date(Date.UTC(2026, 10, 19 - i)).toISOString();
    points.push({
      name: 'Tritanium',
      date,
      buyPrice: 10 + i,
      sellPrice: 20 + i,
      percentageProfit: 100 - i * 2,
      cashFlow: 1000 + i * 10,
    });
  }
  return points;
}

function renderPage(initialEntry = '/items/42') {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <Routes>
        <Route path="/items/:typeId" element={<ItemDetailPage />} />
        <Route path="/" element={<div>Dashboard Stub</div>} />
      </Routes>
    </MemoryRouter>
  );
}

// 3 sell orders / 2 buy orders - deliberately more than 1 per side so a column-mapping bug
// (e.g. swapping price/volumeRemain, or mixing up which array feeds which table) would actually
// be caught by asserting on a non-first row too.
function sellOrdersFixture() {
  return [
    { price: 5.12, volumeRemain: 1200, minVolume: 1, range: 'region', locationId: 60003760, issued: '2026-11-20T10:00:00.000Z', duration: 90 },
    { price: 5.2, volumeRemain: 800, minVolume: 1, range: 'region', locationId: 60003761, issued: '2026-11-21T08:30:00.000Z', duration: 30 },
    { price: 5.35, volumeRemain: 500, minVolume: 10, range: 'region', locationId: 60003760, issued: '2026-11-19T12:00:00.000Z', duration: 7 },
  ];
}

function buyOrdersFixture() {
  return [
    { price: 4.8, volumeRemain: 2000, minVolume: 1, range: '10', locationId: 60003762, issued: '2026-11-18T09:00:00.000Z', duration: 90 },
    { price: 4.75, volumeRemain: 1500, minVolume: 5, range: '20', locationId: 60003763, issued: '2026-11-17T15:45:00.000Z', duration: 14 },
  ];
}

function mockFetchByUrl({ historyBody = sevenPoints(), ordersImpl, hubsBody = FIVE_HUBS_RESPONSE } = {}) {
  global.fetch.mockImplementation((url) => {
    // Matches the history URL regardless of an appended `&hub=...` (eve-034) - callers that care
    // about the exact URL still assert on it separately via toHaveBeenCalledWith.
    if (url === HISTORY_URL || url.startsWith(`${HISTORY_URL}&hub=`)) {
      return Promise.resolve({ ok: true, json: () => Promise.resolve(historyBody) });
    }
    if (url === HUBS_URL) {
      return Promise.resolve({ ok: true, json: () => Promise.resolve(hubsBody) });
    }
    if (url === ORDERS_URL) {
      return ordersImpl(url);
    }
    return Promise.reject(new Error(`Unexpected fetch URL in test: ${url}`));
  });
}

// Returns a row's cell text content as an ordered array (Price, Quantity, Min Qty, Location,
// Expires) - a per-cell, per-position comparison, unlike toHaveTextContent's substring match
// against the whole row, which cannot distinguish "value X is somewhere in this row" from
// "value X is in the correct column" (e.g. a Quantity/Min Qty column swap would still contain
// the same substrings, just in the wrong cells - see the MEDIUM-1 code-review finding).
function cellTexts(row) {
  return within(row)
    .getAllByRole('cell')
    .map((cell) => cell.textContent);
}

// eve-034 code-review fix (Medium-1): useHubs() fires its own GET /market/hubs fetch on every
// renderPage() call, independently of whatever else a given test waits for. Waits for that
// specific fetch to have been issued, via the same act()-wrapped polling waitFor already uses
// elsewhere in this file - called by every affected test below right before it finishes, so the
// hub-list fetch's own setHubs/setStatus update lands inside a tracked act() scope instead of
// after the test function has already returned.
async function waitForHubsFetch() {
  await waitFor(() => {
    expect(global.fetch).toHaveBeenCalledWith(HUBS_URL);
  });
}

function parsePolylinePoints(pointsAttr) {
  return pointsAttr
    .trim()
    .split(' ')
    .map((pair) => pair.split(',').map(Number));
}

describe('ItemDetailPage', () => {
  beforeEach(() => {
    global.fetch = jest.fn();
  });

  afterEach(() => {
    delete global.fetch;
    // Cleans up the runtime API-base-URL override the eve-004 test below sets on window._env_,
    // so it can't leak into any other test in this file.
    delete window._env_;
  });

  test('renders a loading indicator while the request is in flight', () => {
    global.fetch.mockReturnValue(new Promise(() => {}));

    renderPage();

    expect(screen.getByText(/loading/i)).toBeInTheDocument();
  });

  test('renders a visible error message when the fetch fails, without crashing', async () => {
    global.fetch.mockRejectedValue(new Error('network error'));

    renderPage();

    expect(await screen.findByRole('alert')).toHaveTextContent(/unable to load/i);
  });

  test('renders a visible error message when the response is not ok', async () => {
    global.fetch.mockResolvedValue({ ok: false, status: 500, json: () => Promise.resolve({}) });

    renderPage();

    expect(await screen.findByRole('alert')).toHaveTextContent(/unable to load/i);
  });

  test('renders the real EVE item icon pointing at the evetech images CDN', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const icon = await screen.findByTestId('item-icon');
    expect(icon).toHaveAttribute('src', 'https://images.evetech.net/types/42/icon');
  });

  test('falls back to the letter placeholder badge when the icon image fails to load', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const icon = await screen.findByTestId('item-icon');
    fireEvent.error(icon);

    expect(screen.queryByTestId('item-icon')).not.toBeInTheDocument();
    expect(screen.getByText('T')).toBeInTheDocument();
  });

  test('resets the icon fallback state when navigating to a different item', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    render(
      <MemoryRouter initialEntries={['/items/42']}>
        <Routes>
          <Route
            path="/items/:typeId"
            element={
              <>
                <Link to="/items/43">Go to item 43</Link>
                <ItemDetailPage />
              </>
            }
          />
        </Routes>
      </MemoryRouter>
    );

    const firstIcon = await screen.findByTestId('item-icon');
    expect(firstIcon).toHaveAttribute('src', 'https://images.evetech.net/types/42/icon');
    fireEvent.error(firstIcon);
    expect(screen.queryByTestId('item-icon')).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('link', { name: /go to item 43/i }));

    const secondIcon = await screen.findByTestId('item-icon');
    expect(secondIcon).toHaveAttribute('src', 'https://images.evetech.net/types/43/icon');
  });

  test('renders the header stats from the latest history point', async () => {
    // eve-034: the subtitle now shows the selected hub's display name (looked up from
    // GET /market/hubs), not the old hardcoded "The Forge" - with no hub param in the URL and no
    // matching entry yet fetched, it falls back to the raw "jita" slug (see the dedicated
    // hub-display-name tests below for the fetched-list case).
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    expect(await screen.findByRole('heading', { name: 'Tritanium' })).toBeInTheDocument();
    expect(screen.getByText(/jita/)).toBeInTheDocument();
    expect(screen.getByText(/Type ID 42/)).toBeInTheDocument();
    // Scoped to the stat tiles via testid: the snapshot table's latest row repeats these same
    // numbers, so an unscoped getByText would match both and throw on ambiguity.
    expect(screen.getByTestId('stat-buyPrice')).toHaveTextContent('10');
    expect(screen.getByTestId('stat-sellPrice')).toHaveTextContent('20');
    expect(screen.getByTestId('stat-spreadPercent')).toHaveTextContent('100');
    expect(screen.getByTestId('stat-cashFlow')).toHaveTextContent('1000');
  });

  test('renders all 7 snapshot rows, oldest first, with the correct columns', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const rows = await screen.findAllByTestId('snapshot-row');
    expect(rows).toHaveLength(7);
    expect(rows[0]).toHaveTextContent('16');
    expect(rows[6]).toHaveTextContent('10');
  });

  test('defaults to the Spread % metric selected', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const spreadButton = await screen.findByRole('button', { name: /spread %/i });
    expect(spreadButton).toHaveAttribute('aria-pressed', 'true');
  });

  test('switching the chart toggle changes which metric is plotted', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const spreadButton = await screen.findByRole('button', { name: /spread %/i });
    const cashFlowButton = screen.getByRole('button', { name: /cash flow/i });
    const chartBefore = screen.getByTestId('chart-polyline-primary').getAttribute('points');

    await userEvent.click(cashFlowButton);

    expect(cashFlowButton).toHaveAttribute('aria-pressed', 'true');
    expect(spreadButton).toHaveAttribute('aria-pressed', 'false');
    const chartAfter = screen.getByTestId('chart-polyline-primary').getAttribute('points');
    expect(chartAfter).not.toEqual(chartBefore);
  });

  test('the Price toggle plots two series (buy and sell)', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const priceButton = await screen.findByRole('button', { name: /^price$/i });
    await userEvent.click(priceButton);

    expect(screen.getByTestId('chart-polyline-primary')).toBeInTheDocument();
    expect(screen.getByTestId('chart-polyline-secondary')).toBeInTheDocument();
  });

  test('the Price toggle scales buy and sell against one shared range, so sell (always higher) renders above buy at every point', async () => {
    // sevenPoints() has sellPrice strictly greater than buyPrice at every point. Under correct
    // shared-range scaling, "higher price" must mean "smaller y" (higher on screen) for sell
    // relative to buy at every single index. Under the old independent-per-series scaling bug,
    // buy and sell each fill the full chart height on their own, so their y's come out IDENTICAL
    // (both ranges happen to span 6 in the fixture) instead of reflecting the real price gap.
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const priceButton = await screen.findByRole('button', { name: /^price$/i });
    await userEvent.click(priceButton);

    const primaryPoints = parsePolylinePoints(screen.getByTestId('chart-polyline-primary').getAttribute('points'));
    const secondaryPoints = parsePolylinePoints(screen.getByTestId('chart-polyline-secondary').getAttribute('points'));
    expect(primaryPoints).toHaveLength(7);
    primaryPoints.forEach(([, buyY], index) => {
      const [, sellY] = secondaryPoints[index];
      expect(sellY).toBeLessThan(buyY);
    });
  });

  test('the Price toggle shows a visible Buy/Sell legend distinguishing the two line colors', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const priceButton = await screen.findByRole('button', { name: /^price$/i });
    await userEvent.click(priceButton);

    // Scoped to the chart legend specifically (data-testid), since the Recorded Snapshots table
    // below already has its own unrelated "Buy"/"Sell" column headers with the same text.
    const legend = screen.getByTestId('chart-legend');
    expect(legend).toHaveTextContent('Buy');
    expect(legend).toHaveTextContent('Sell');
  });

  test('the legend is not shown when a single-series metric (not Price) is selected', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    await screen.findByRole('button', { name: /spread %/i });

    expect(screen.queryByTestId('chart-legend')).not.toBeInTheDocument();
  });

  test('annotates the latest point on the chart with its value and date', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    expect(await screen.findByTestId('chart-latest-annotation')).toHaveTextContent('100');
  });

  test('formats the latest annotation date explicitly in UTC, never the viewer local timezone', async () => {
    // A fixed UTC instant whose UTC calendar date differs from local time in common western
    // timezones (e.g. US) if rendered with the viewer's local timezone instead of UTC - this
    // proves the bug (local-tz rendering can show the wrong calendar day) is fixed.
    const points = sevenPoints();
    points[points.length - 1] = { ...points[points.length - 1], date: '2026-11-19T23:30:00.000Z' };
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(points) });

    renderPage();

    const annotation = await screen.findByTestId('chart-latest-annotation');
    expect(annotation).toHaveTextContent('2026-11-19');
  });

  test('the back link navigates to the dashboard', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const backLink = await screen.findByRole('link', { name: /back to dashboard/i });
    expect(backLink).toHaveAttribute('href', '/');

    await userEvent.click(backLink);

    expect(await screen.findByText('Dashboard Stub')).toBeInTheDocument();
  });

  test('the back link preserves the dashboard search string that was captured when navigating here (eve-029)', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    render(
      <MemoryRouter
        initialEntries={[{ pathname: '/items/42', state: { fromSearch: '?q=Trit&page=1' } }]}
      >
        <Routes>
          <Route path="/items/:typeId" element={<ItemDetailPage />} />
          <Route path="/" element={<div>Dashboard Stub</div>} />
        </Routes>
      </MemoryRouter>
    );

    const backLink = await screen.findByRole('link', { name: /back to dashboard/i });
    expect(backLink).toHaveAttribute('href', '/?q=Trit&page=1');
    // The back link renders on the very first render, before either the history or hub-list
    // fetch settles - without this, the test (and this file's own act() warning count) would be
    // racing the hub-list fetch's own setHubs/setStatus update landing after the test ends.
    await waitForHubsFetch();
  });

  test('fetches history for the type_id from the URL with days=7', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    await screen.findByRole('heading', { name: 'Tritanium' });
    expect(global.fetch).toHaveBeenCalledWith(HISTORY_URL);
  });

  test('fetches from window._env_.API_BASE_URL when a runtime API base override is configured (eve-004)', async () => {
    window._env_ = { API_BASE_URL: 'http://eve-backend.example.com:9090' };
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    await screen.findByRole('heading', { name: 'Tritanium' });
    expect(global.fetch).toHaveBeenCalledWith(
      'http://eve-backend.example.com:9090/market/items/42/history?days=7'
    );
  });

  test('renders an explicit empty-state message when there is no recorded history', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve([]) });

    renderPage();

    expect(await screen.findByText(/no historical data/i)).toBeInTheDocument();
  });

  describe('hub (eve-034)', () => {
    test('reads hub from its own URL and uses it in both the history fetch URL and the header display name', async () => {
      mockFetchByUrl();

      renderPage('/items/42?hub=amarr');

      expect(await screen.findByRole('heading', { name: 'Tritanium' })).toBeInTheDocument();
      expect(global.fetch).toHaveBeenCalledWith(
        'http://localhost:8080/market/items/42/history?days=7&hub=amarr'
      );
      expect(screen.getByText(/Amarr/)).toBeInTheDocument();
    });

    test('defaults to jita when the URL has no hub param, matching the old pre-eve-034 fetch exactly', async () => {
      mockFetchByUrl();

      renderPage();

      expect(await screen.findByRole('heading', { name: 'Tritanium' })).toBeInTheDocument();
      // Exactly the same URL this fetch produced before eve-034 - no `hub` param at all.
      expect(global.fetch).toHaveBeenCalledWith(HISTORY_URL);
      expect(screen.getByText(/Jita/)).toBeInTheDocument();
    });

    test('falls back to the raw hub slug when the hub list has not loaded yet', async () => {
      global.fetch.mockImplementation((url) => {
        if (url === HISTORY_URL) {
          return Promise.resolve({ ok: true, json: () => Promise.resolve(sevenPoints()) });
        }
        if (url === HUBS_URL) {
          // Never resolves - simulates the hub list still being in flight when the header renders.
          return new Promise(() => {});
        }
        return Promise.reject(new Error(`Unexpected fetch URL in test: ${url}`));
      });

      renderPage();

      expect(await screen.findByRole('heading', { name: 'Tritanium' })).toBeInTheDocument();
      expect(screen.getByText(/jita/)).toBeInTheDocument();
    });

    test('falls back to the raw hub slug when the fetched hub list has no matching entry', async () => {
      mockFetchByUrl({ hubsBody: [] });

      renderPage('/items/42?hub=amarr');

      expect(await screen.findByRole('heading', { name: 'Tritanium' })).toBeInTheDocument();
      expect(screen.getByText(/amarr/)).toBeInTheDocument();
    });

    test('does not add a hub param to the orders-tab fetch even when a non-default hub is selected (backend not yet hub-aware)', async () => {
      mockFetchByUrl({
        ordersImpl: () =>
          Promise.resolve({
            ok: true,
            json: () => Promise.resolve({ buyOrders: buyOrdersFixture(), sellOrders: sellOrdersFixture() }),
          }),
      });

      renderPage('/items/42?hub=amarr');
      await screen.findByRole('heading', { name: 'Tritanium' });

      userEvent.click(screen.getByRole('button', { name: /market orders/i }));

      await waitFor(() => expect(global.fetch).toHaveBeenCalledWith(ORDERS_URL));
    });

    test('shows a note that the Market Orders tab is Jita-only when a non-default hub is selected', async () => {
      mockFetchByUrl({
        ordersImpl: () =>
          Promise.resolve({
            ok: true,
            json: () => Promise.resolve({ buyOrders: [], sellOrders: [] }),
          }),
      });

      renderPage('/items/42?hub=amarr');
      await screen.findByRole('heading', { name: 'Tritanium' });

      userEvent.click(screen.getByRole('button', { name: /market orders/i }));

      expect(await screen.findByTestId('orders-hub-mismatch-note')).toBeInTheDocument();
    });

    test('shows no Jita-only note on the Market Orders tab when the default hub (jita) is selected', async () => {
      mockFetchByUrl({
        ordersImpl: () =>
          Promise.resolve({
            ok: true,
            json: () => Promise.resolve({ buyOrders: [], sellOrders: [] }),
          }),
      });

      renderPage();
      await screen.findByRole('heading', { name: 'Tritanium' });

      userEvent.click(screen.getByRole('button', { name: /market orders/i }));
      await waitFor(() => expect(global.fetch).toHaveBeenCalledWith(ORDERS_URL));

      expect(screen.queryByTestId('orders-hub-mismatch-note')).not.toBeInTheDocument();
    });
  });
});

describe('ItemDetailPage trend chart grid and axis labels', () => {
  beforeEach(() => {
    global.fetch = jest.fn();
  });

  afterEach(() => {
    delete global.fetch;
  });

  test('renders 4 horizontal gridlines with numeric % labels for the default Spread % metric', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    await screen.findByRole('heading', { name: 'Tritanium' });
    const gridlines = screen.getAllByTestId('chart-gridline');
    expect(gridlines).toHaveLength(4);
    const labels = screen.getAllByTestId('chart-y-label').map((el) => el.textContent);
    expect(labels).toEqual(['100%', '96%', '92%', '88%']);
  });

  test('gridline labels rescale to plain numbers (no % suffix) when switching to the Cash Flow toggle', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const cashFlowButton = await screen.findByRole('button', { name: /cash flow/i });
    await userEvent.click(cashFlowButton);

    const labels = screen.getAllByTestId('chart-y-label').map((el) => el.textContent);
    expect(labels).toEqual(['1060', '1040', '1020', '1000']);
  });

  test('the Price toggle grids against the same shared buy/sell range used by the two polylines', async () => {
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(sevenPoints()) });

    renderPage();

    const priceButton = await screen.findByRole('button', { name: /^price$/i });
    await userEvent.click(priceButton);

    const labels = screen.getAllByTestId('chart-y-label').map((el) => el.textContent);
    expect(labels).toHaveLength(4);
    // chartRange spans sellPrice's max (26) down to buyPrice's min (10) - the same range already
    // proven (by the existing Price-toggle shared-scaling test) to scale both polylines together.
    expect(labels[0]).toBe('26');
    expect(labels[3]).toBe('10');
    labels.forEach((label) => expect(label).not.toMatch(/%/));

    // Ties the top gridline's y1 directly to the sell polyline's own min-y (sevenPoints()'s
    // highest sellPrice, 26, is chartRange.max and occurs at the sell series' first/oldest point)
    // to catch future drift if gridlines and polylines were ever scaled against different ranges.
    const topGridlineY = screen.getAllByTestId('chart-gridline')[0].getAttribute('y1');
    const secondaryPoints = parsePolylinePoints(
      screen.getByTestId('chart-polyline-secondary').getAttribute('points')
    );
    const [, sellMinY] = secondaryPoints[0];
    expect(Number(topGridlineY)).toBeCloseTo(sellMinY, 2);
  });

  test('renders one short MM-DD x-axis date label per snapshot point, oldest first, derived from UTC', async () => {
    // Fixture dates are deliberately NOT midnight UTC. Midnight-UTC fixtures only catch a
    // UTC-getters-swapped-for-local-getters regression under negative-offset timezones (e.g. US) -
    // a reviewer on EET (UTC+2) proved midnight fixtures still pass even with local getters swapped
    // in, since +2h from midnight stays on the same calendar day. Using one boundary timestamp just
    // after midnight UTC (catches a negative-offset regression, which shifts the date backward) and
    // one just before the next midnight UTC (catches a positive-offset regression, which shifts the
    // date forward) makes this test fail under local-getter swaps regardless of which timezone
    // CI/dev machines run in - mirrors the 'formats the latest annotation date explicitly in UTC'
    // test's boundary-timestamp pattern above.
    const points = sevenPoints();
    points[0] = { ...points[0], date: '2026-11-13T00:30:00.000Z' };
    points[points.length - 1] = { ...points[points.length - 1], date: '2026-11-19T23:30:00.000Z' };
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(points) });

    renderPage();

    await screen.findByRole('heading', { name: 'Tritanium' });
    const xLabels = screen.getAllByTestId('chart-x-label').map((el) => el.textContent);
    expect(xLabels).toHaveLength(7);
    expect(xLabels[0]).toBe('11-13');
    expect(xLabels[6]).toBe('11-19');
  });

  test('renders a single gridline (not 4 stacked/duplicate) and no duplicate-key console error when the series is flat (min === max)', async () => {
    // A single-point history is a realistic, non-contrived way to hit range.min === range.max
    // (so is any multi-point series that never changed) - under the old computeGridlineValues,
    // step = 0/(COUNT-1) = 0, so all 4 computed values are identical, producing <g key={value}>
    // with 4 duplicate keys (React "same key" console errors) and 4 gridlines stacked on each other.
    const consoleErrorSpy = jest.spyOn(console, 'error').mockImplementation(() => {});
    const [flatPoint] = sevenPoints();
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve([flatPoint]) });

    renderPage();

    await screen.findByRole('heading', { name: 'Tritanium' });
    const gridlines = screen.getAllByTestId('chart-gridline');
    expect(gridlines).toHaveLength(1);

    const sawDuplicateKeyWarning = consoleErrorSpy.mock.calls.some((call) =>
      call.some((arg) => typeof arg === 'string' && arg.includes('same key'))
    );
    expect(sawDuplicateKeyWarning).toBe(false);

    consoleErrorSpy.mockRestore();
  });

  test('formats large Cash Flow gridline labels with compact notation instead of the full unformatted number', async () => {
    // Real Cash Flow values (average * volume) can be in the billions, which at ~12 characters in
    // a 9px font is wider than CHART_PADDING_LEFT - SVG clips overflow by default, so a billions-
    // scale value must render compacted (e.g. "1.06B"), not as the full digit string.
    const points = sevenPoints().map((point, index) => ({
      ...point,
      cashFlow: 1_000_000_000 + index * 10_000_000,
    }));
    global.fetch.mockResolvedValue({ ok: true, json: () => Promise.resolve(points) });

    renderPage();

    const cashFlowButton = await screen.findByRole('button', { name: /cash flow/i });
    await userEvent.click(cashFlowButton);

    const labels = screen.getAllByTestId('chart-y-label').map((el) => el.textContent);
    expect(labels).toHaveLength(4);
    labels.forEach((label) => {
      expect(label).not.toMatch(/^\d{4,}(\.\d+)?$/);
    });
    expect(labels[labels.length - 1]).toMatch(/B$/);
  });
});

describe('ItemDetailPage market orders tab', () => {
  beforeEach(() => {
    global.fetch = jest.fn();
  });

  afterEach(() => {
    delete global.fetch;
    // Cleans up the runtime API-base-URL override the eve-004 override test below sets on
    // window._env_, so it can't leak into any other test in this file.
    delete window._env_;
  });

  async function renderAndSwitchToMarketOrders() {
    renderPage();
    await screen.findByRole('heading', { name: 'Tritanium' });
    const ordersTab = screen.getByRole('button', { name: /market orders/i });
    await userEvent.click(ordersTab);
    return ordersTab;
  }

  test('does not fetch the orders endpoint on initial mount, before the Market Orders tab is selected', async () => {
    mockFetchByUrl({ ordersImpl: () => Promise.reject(new Error('should not be called')) });

    renderPage();

    await screen.findByRole('heading', { name: 'Tritanium' });
    expect(global.fetch).not.toHaveBeenCalledWith(ORDERS_URL);
  });

  test('renders a loading indicator while the orders request is in flight', async () => {
    mockFetchByUrl({ ordersImpl: () => new Promise(() => {}) });

    await renderAndSwitchToMarketOrders();

    expect(screen.getByText(/loading market orders/i)).toBeInTheDocument();
  });

  test('fetches the exact orders URL for the type_id from the route', async () => {
    mockFetchByUrl({
      ordersImpl: () =>
        Promise.resolve({
          ok: true,
          json: () => Promise.resolve({ buyOrders: buyOrdersFixture(), sellOrders: sellOrdersFixture() }),
        }),
    });

    await renderAndSwitchToMarketOrders();

    await screen.findByTestId('sell-orders-table');
    expect(global.fetch).toHaveBeenCalledWith(ORDERS_URL);
  });

  test('fetches the orders endpoint from window._env_.API_BASE_URL when a runtime API base override is configured (eve-004)', async () => {
    window._env_ = { API_BASE_URL: 'http://eve-backend.example.com:9090' };
    const OVERRIDDEN_HISTORY_URL = 'http://eve-backend.example.com:9090/market/items/42/history?days=7';
    const OVERRIDDEN_ORDERS_URL = 'http://eve-backend.example.com:9090/market/items/42/orders';
    global.fetch.mockImplementation((url) => {
      if (url === OVERRIDDEN_HISTORY_URL) {
        return Promise.resolve({ ok: true, json: () => Promise.resolve(sevenPoints()) });
      }
      if (url === OVERRIDDEN_ORDERS_URL) {
        return Promise.resolve({
          ok: true,
          json: () => Promise.resolve({ buyOrders: buyOrdersFixture(), sellOrders: sellOrdersFixture() }),
        });
      }
      return Promise.reject(new Error(`Unexpected fetch URL in test: ${url}`));
    });

    await renderAndSwitchToMarketOrders();

    await screen.findByTestId('sell-orders-table');
    expect(global.fetch).toHaveBeenCalledWith(OVERRIDDEN_ORDERS_URL);
  });

  test('renders both the Sell Orders and Buy Orders tables with the correct columns per row', async () => {
    mockFetchByUrl({
      ordersImpl: () =>
        Promise.resolve({
          ok: true,
          json: () => Promise.resolve({ buyOrders: buyOrdersFixture(), sellOrders: sellOrdersFixture() }),
        }),
    });

    await renderAndSwitchToMarketOrders();

    // Per-cell, exact-order comparison (not toHaveTextContent's whole-row substring match) so a
    // Quantity/Min Qty column swap is actually caught - see the MEDIUM-1 code-review finding.
    const sellRows = await screen.findAllByTestId('sell-order-row');
    expect(sellRows).toHaveLength(3);
    expect(cellTexts(sellRows[0])).toEqual(['5.12', '1200', '1', '60003760', '90 days']);
    // Second row proves column mapping isn't accidentally reusing the first row's values.
    expect(cellTexts(sellRows[1])).toEqual(['5.2', '800', '1', '60003761', '30 days']);
    // Third row has a distinct minVolume (10, not 1) so a Quantity/Min Qty swap can't hide behind
    // every fixture row happening to share the same Min Qty value.
    expect(cellTexts(sellRows[2])).toEqual(['5.35', '500', '10', '60003760', '7 days']);

    const buyRows = screen.getAllByTestId('buy-order-row');
    expect(buyRows).toHaveLength(2);
    expect(cellTexts(buyRows[0])).toEqual(['4.8', '2000', '1', '60003762', '90 days']);
    expect(cellTexts(buyRows[1])).toEqual(['4.75', '1500', '5', '60003763', '14 days']);
  });

  test('renders the Price/Quantity/Min Qty/Location/Duration column headers for both order tables', async () => {
    mockFetchByUrl({
      ordersImpl: () =>
        Promise.resolve({
          ok: true,
          json: () => Promise.resolve({ buyOrders: buyOrdersFixture(), sellOrders: sellOrdersFixture() }),
        }),
    });

    await renderAndSwitchToMarketOrders();

    const expectedHeaders = ['Price', 'Quantity', 'Min Qty', 'Location', 'Duration'];
    const sellTable = await screen.findByTestId('sell-orders-table');
    const buyTable = screen.getByTestId('buy-orders-table');
    expect(within(sellTable).getAllByRole('columnheader').map((th) => th.textContent)).toEqual(
      expectedHeaders
    );
    expect(within(buyTable).getAllByRole('columnheader').map((th) => th.textContent)).toEqual(
      expectedHeaders
    );
  });

  test('renders an explicit empty state when both buyOrders and sellOrders are empty arrays', async () => {
    mockFetchByUrl({
      ordersImpl: () =>
        Promise.resolve({ ok: true, json: () => Promise.resolve({ buyOrders: [], sellOrders: [] }) }),
    });

    await renderAndSwitchToMarketOrders();

    expect(await screen.findByText(/no open market orders/i)).toBeInTheDocument();
    expect(screen.queryByTestId('sell-orders-table')).not.toBeInTheDocument();
    expect(screen.queryByTestId('buy-orders-table')).not.toBeInTheDocument();
  });

  test('renders a visible error message when the orders fetch rejects', async () => {
    mockFetchByUrl({ ordersImpl: () => Promise.reject(new Error('network error')) });

    await renderAndSwitchToMarketOrders();

    expect(await screen.findByRole('alert')).toHaveTextContent(/unable to load market orders/i);
  });

  test('renders a visible error message when the orders response is not ok (e.g. a 502 upstream mapping)', async () => {
    mockFetchByUrl({
      ordersImpl: () => Promise.resolve({ ok: false, status: 502, json: () => Promise.resolve({}) }),
    });

    await renderAndSwitchToMarketOrders();

    expect(await screen.findByRole('alert')).toHaveTextContent(/unable to load market orders/i);
  });

  test('the Price History tab (default) is unaffected and still shows the trend chart/snapshots, not the orders tables', async () => {
    mockFetchByUrl({ ordersImpl: () => Promise.reject(new Error('should not be called')) });

    renderPage();

    await screen.findByRole('heading', { name: 'Tritanium' });
    expect(screen.getByText('Profit Trend — Last 7 Days')).toBeInTheDocument();
    expect(screen.queryByTestId('sell-orders-table')).not.toBeInTheDocument();
  });

  // MEDIUM-2 (code review): the order book is live ESI data entirely unrelated to price history,
  // so the Market Orders tab must stay reachable even when price history has zero snapshots (a
  // real, valid "200 []" per eve-015) or when the history fetch itself fails.
  test('the Market Orders tab remains reachable and functional when price history is empty (200 [])', async () => {
    mockFetchByUrl({
      historyBody: [],
      ordersImpl: () =>
        Promise.resolve({
          ok: true,
          json: () => Promise.resolve({ buyOrders: buyOrdersFixture(), sellOrders: sellOrdersFixture() }),
        }),
    });

    renderPage();

    expect(await screen.findByText(/no historical data/i)).toBeInTheDocument();

    const ordersTab = screen.getByRole('button', { name: /market orders/i });
    await userEvent.click(ordersTab);

    await screen.findByTestId('sell-orders-table');
    expect(global.fetch).toHaveBeenCalledWith(ORDERS_URL);
  });

  test('the Market Orders tab remains reachable and functional when the price-history fetch fails', async () => {
    global.fetch.mockImplementation((url) => {
      if (url === HISTORY_URL) {
        return Promise.reject(new Error('network error'));
      }
      if (url === ORDERS_URL) {
        return Promise.resolve({
          ok: true,
          json: () => Promise.resolve({ buyOrders: buyOrdersFixture(), sellOrders: sellOrdersFixture() }),
        });
      }
      return Promise.reject(new Error(`Unexpected fetch URL in test: ${url}`));
    });

    renderPage();

    expect(await screen.findByRole('alert')).toHaveTextContent(/unable to load/i);

    const ordersTab = screen.getByRole('button', { name: /market orders/i });
    await userEvent.click(ordersTab);

    await screen.findByTestId('sell-orders-table');
    expect(global.fetch).toHaveBeenCalledWith(ORDERS_URL);
  });

  // LOW-3 (code review): the effect's [typeId, sectionTab] deps + early-return guard + `ignore`
  // flag cleanup are correct, but had zero test coverage. These 2 tests prove genuine
  // refetch-on-reselect and the ignore-flag race guard actually work, not just that the code exists.
  test('refetches the orders endpoint each time the Market Orders tab is reselected', async () => {
    mockFetchByUrl({
      ordersImpl: () =>
        Promise.resolve({
          ok: true,
          json: () => Promise.resolve({ buyOrders: buyOrdersFixture(), sellOrders: sellOrdersFixture() }),
        }),
    });

    await renderAndSwitchToMarketOrders();
    await screen.findByTestId('sell-orders-table');
    expect(global.fetch.mock.calls.filter(([url]) => url === ORDERS_URL)).toHaveLength(1);

    await userEvent.click(screen.getByRole('button', { name: /price history/i }));
    await userEvent.click(screen.getByRole('button', { name: /market orders/i }));

    await screen.findByTestId('sell-orders-table');
    expect(global.fetch.mock.calls.filter(([url]) => url === ORDERS_URL)).toHaveLength(2);
  });

  test('discards a stale orders response when a newer fetch has already resolved (ignore-flag race guard)', async () => {
    let resolveFirst;
    let resolveSecond;
    let ordersCallCount = 0;

    global.fetch.mockImplementation((url) => {
      if (url === HISTORY_URL) {
        return Promise.resolve({ ok: true, json: () => Promise.resolve(sevenPoints()) });
      }
      if (url === ORDERS_URL) {
        ordersCallCount += 1;
        if (ordersCallCount === 1) {
          return new Promise((resolve) => {
            resolveFirst = resolve;
          });
        }
        return new Promise((resolve) => {
          resolveSecond = resolve;
        });
      }
      return Promise.reject(new Error(`Unexpected fetch URL in test: ${url}`));
    });

    renderPage();
    await screen.findByRole('heading', { name: 'Tritanium' });

    await userEvent.click(screen.getByRole('button', { name: /market orders/i })); // fetch #1, held open
    await userEvent.click(screen.getByRole('button', { name: /price history/i })); // sets ignore=true on #1
    await userEvent.click(screen.getByRole('button', { name: /market orders/i })); // fetch #2, held open

    // Resolve the SECOND (fresher) fetch first, with distinct data.
    resolveSecond({
      ok: true,
      json: () =>
        Promise.resolve({
          buyOrders: [],
          sellOrders: [
            { price: 9.99, volumeRemain: 1, minVolume: 1, range: 'region', locationId: 1, issued: '2026-11-01T00:00:00.000Z', duration: 1 },
          ],
        }),
    });

    await screen.findByTestId('sell-orders-table');
    expect(screen.getByTestId('sell-order-row')).toHaveTextContent('9.99');

    // Now resolve the FIRST (now-stale) fetch, with different data - the ignore flag must
    // discard it instead of letting it clobber the fresher, already-rendered response.
    resolveFirst({
      ok: true,
      json: () =>
        Promise.resolve({
          buyOrders: [],
          sellOrders: [
            { price: 1.11, volumeRemain: 1, minVolume: 1, range: 'region', locationId: 1, issued: '2026-11-01T00:00:00.000Z', duration: 1 },
          ],
        }),
    });

    // Flush any pending microtasks from the stale resolution, then confirm it never overwrote
    // the fresher, already-rendered response.
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 0));
    });
    expect(screen.getByTestId('sell-order-row')).toHaveTextContent('9.99');
  });
});
