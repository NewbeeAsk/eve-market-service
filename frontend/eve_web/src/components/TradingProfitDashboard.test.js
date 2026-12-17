import React from 'react';
import { act, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import TradingProfitDashboard from './TradingProfitDashboard';
import ItemDetailPage from './ItemDetailPage';

// Every row is now a react-router <Link> (eve-015, navigable to /items/:typeId), which throws
// without an enclosing Router - every render() below wraps the component in a MemoryRouter for
// exactly that reason, not because any of these existing tests exercise routing themselves.
function renderDashboard() {
  return render(
    <MemoryRouter>
      <TradingProfitDashboard />
    </MemoryRouter>
  );
}

// Renders a fresh TradingProfitDashboard instance whose enclosing router already starts at
// `initialEntry` - used to simulate a hard reload/bookmarked-URL load, since a brand-new
// component mount against a URL that already carries query params is exactly what a real
// browser reload produces (no unmount/remount choreography needed to prove this case).
function renderDashboardAt(initialEntry) {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <TradingProfitDashboard />
    </MemoryRouter>
  );
}

const PROFITS_URL_PREFIX = 'http://localhost:8080/market/profits';
// eve-041: manual sync disabled - used only by the commented-out manual sync tests below.
// const SYNC_TRIGGER_URL = 'http://localhost:8080/market/sync';
// const SYNC_STATUS_URL = 'http://localhost:8080/market/sync/status';
const HUBS_URL = 'http://localhost:8080/market/hubs';
const EMPTY_PROFITS_RESPONSE = { content: [], page: 0, size: 20, totalElements: 0 };
const FIVE_HUBS_RESPONSE = [
  { slug: 'jita', displayName: 'Jita' },
  { slug: 'amarr', displayName: 'Amarr' },
  { slug: 'dodixie', displayName: 'Dodixie' },
  { slug: 'rens', displayName: 'Rens' },
  { slug: 'hek', displayName: 'Hek' },
];

function okJson(body) {
  return Promise.resolve({ ok: true, json: () => Promise.resolve(body) });
}

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe('TradingProfitDashboard', () => {
  beforeEach(() => {
    global.fetch = jest.fn();
  });

  afterEach(() => {
    delete global.fetch;
    // Cleans up the runtime API-base-URL override one test below sets on window._env_, so it
    // can't leak into any other test in this file.
    delete window._env_;
    // The Multibuy list persists in localStorage, which jsdom keeps for the whole test file -
    // without this an item added in one test would still be listed in the next.
    window.localStorage.clear();
  });

  test('renders a loading indicator while the request is in flight', () => {
    global.fetch.mockReturnValue(new Promise(() => {}));

    renderDashboard();

    expect(screen.getByText(/loading/i)).toBeInTheDocument();
  });

  test('renders a table row with the correct values for each item on a successful response', async () => {
    global.fetch.mockResolvedValue({
      ok: true,
      json: () =>
        Promise.resolve({
          content: [
            {
              typeId: 34,
              name: 'Tritanium',
              buyPrice: 4.5,
              sellPrice: 5.25,
              spreadPercent: 16.67,
              dailyCashFlow: 125000.5,
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
        }),
    });

    renderDashboard();

    expect(await screen.findByText('Tritanium')).toBeInTheDocument();
    expect(screen.getByText('4.5')).toBeInTheDocument();
    expect(screen.getByText('5.25')).toBeInTheDocument();
    expect(screen.getByText('16.67')).toBeInTheDocument();
    expect(screen.getByText('125000.5')).toBeInTheDocument();
  });

  test('renders each row as a real, keyboard-accessible link that navigates to the item detail page', async () => {
    global.fetch.mockResolvedValue({
      ok: true,
      json: () =>
        Promise.resolve({
          content: [
            {
              typeId: 34,
              name: 'Tritanium',
              buyPrice: 4.5,
              sellPrice: 5.25,
              spreadPercent: 16.67,
              dailyCashFlow: 125000.5,
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
        }),
    });

    render(
      <MemoryRouter initialEntries={['/']}>
        <Routes>
          <Route path="/" element={<TradingProfitDashboard />} />
          <Route path="/items/:typeId" element={<div>Item Detail Page Stub</div>} />
        </Routes>
      </MemoryRouter>
    );

    const link = await screen.findByRole('link', { name: 'Tritanium' });
    expect(link).toHaveAttribute('href', '/items/34');

    await userEvent.click(link);

    expect(await screen.findByText('Item Detail Page Stub')).toBeInTheDocument();
  });

  test('renders an explicit empty-state message when the list of items is empty', async () => {
    global.fetch.mockResolvedValue({
      ok: true,
      json: () =>
        Promise.resolve({
          content: [],
          page: 0,
          size: 20,
          totalElements: 0,
        }),
    });

    renderDashboard();

    expect(await screen.findByText(/no trading profit data/i)).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
  });

  test('renders a visible error message when the fetch fails, without crashing', async () => {
    global.fetch.mockRejectedValue(new Error('network error'));

    renderDashboard();

    expect(await screen.findByRole('alert')).toHaveTextContent(/unable to load/i);
  });

  test('renders the error message when the response is not ok (non-2xx status)', async () => {
    global.fetch.mockResolvedValue({
      ok: false,
      status: 500,
      json: () => Promise.resolve({}),
    });

    renderDashboard();

    expect(await screen.findByRole('alert')).toHaveTextContent(/unable to load/i);
  });

  test("renders the backend's specific error message (not the generic one) when the response is a 400 with an error body", async () => {
    global.fetch.mockResolvedValue({
      ok: false,
      status: 400,
      json: () => Promise.resolve({ message: 'buyPriceMin must not be greater than buyPriceMax' }),
    });

    renderDashboard();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('buyPriceMin must not be greater than buyPriceMax');
    expect(alert).not.toHaveTextContent(/unable to load/i);
  });

  test("renders the generic error message (not Spring's bare reason phrase) for a 4xx response with Spring's default error body", async () => {
    global.fetch.mockResolvedValue({
      ok: false,
      status: 400,
      json: () =>
        Promise.resolve({
          timestamp: '2026-11-19T00:00:00.000+00:00',
          status: 400,
          error: 'Bad Request',
          path: '/market/profits',
        }),
    });

    renderDashboard();

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent(/unable to load/i);
    expect(alert).not.toHaveTextContent('Bad Request');
  });

  test('typing in the search box triggers a fetch with the q parameter after the debounce', async () => {
    global.fetch.mockResolvedValue({
      ok: true,
      json: () =>
        Promise.resolve({ content: [], page: 0, size: 20, totalElements: 0 }),
    });

    renderDashboard();
    await screen.findByText(/no trading profit data/i);

    expect(global.fetch).toHaveBeenCalledWith(
      'http://localhost:8080/market/profits?page=0&size=20'
    );

    const searchInput = screen.getByRole('textbox', { name: /search by item name/i });

    await act(async () => {
      userEvent.type(searchInput, 'Tritanium');
      // Wait comfortably past the component's 300ms search debounce.
      await new Promise((resolve) => setTimeout(resolve, 400));
    });

    expect(global.fetch).toHaveBeenLastCalledWith(
      'http://localhost:8080/market/profits?page=0&size=20&q=Tritanium'
    );
    // One profits fetch for the initial mount, one for the debounced search — proves
    // the debounce actually coalesces keystrokes instead of firing per key. Scoped to the
    // profits URL (not a bare call-count assertion) since mount also fires one hub-list fetch
    // (useHubs, eve-034) that would otherwise inflate this count without actually bearing on
    // what this test is proving.
    const profitsCalls = global.fetch.mock.calls.filter(([url]) => url.startsWith(PROFITS_URL_PREFIX));
    expect(profitsCalls).toHaveLength(2);
  });

  test('fetches from window._env_.API_BASE_URL when a runtime API base override is configured (eve-004)', async () => {
    window._env_ = { API_BASE_URL: 'http://eve-backend.example.com:9090' };
    global.fetch.mockResolvedValue({
      ok: true,
      json: () => Promise.resolve(EMPTY_PROFITS_RESPONSE),
    });

    renderDashboard();
    await screen.findByText(/no trading profit data/i);

    expect(global.fetch).toHaveBeenCalledWith(
      'http://eve-backend.example.com:9090/market/profits?page=0&size=20'
    );
  });

  test('shows a search-specific empty message (not the generic empty state) when a search returns no matches', async () => {
    global.fetch.mockResolvedValue({
      ok: true,
      json: () =>
        Promise.resolve({ content: [], page: 0, size: 20, totalElements: 0 }),
    });

    renderDashboard();
    await screen.findByText(/no trading profit data/i);

    const searchInput = screen.getByRole('textbox', { name: /search by item name/i });

    await act(async () => {
      userEvent.type(searchInput, 'Zydrine');
      // Wait comfortably past the component's 300ms search debounce.
      await new Promise((resolve) => setTimeout(resolve, 400));
    });

    expect(await screen.findByText('No items match "Zydrine".')).toBeInTheDocument();
    expect(
      screen.queryByText('No trading profit data available yet. The daily update job may not have run.')
    ).not.toBeInTheDocument();
  });

  test('composes an active search term with an active sort into a single fetch', async () => {
    global.fetch.mockResolvedValue({
      ok: true,
      json: () =>
        Promise.resolve({
          content: [
            {
              typeId: 34,
              name: 'Tritanium',
              buyPrice: 4.5,
              sellPrice: 5.25,
              spreadPercent: 16.67,
              dailyCashFlow: 125000.5,
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
        }),
    });

    renderDashboard();
    await screen.findByText('Tritanium');

    const searchInput = screen.getByRole('textbox', { name: /search by item name/i });

    await act(async () => {
      userEvent.type(searchInput, 'Trit');
      // Wait comfortably past the component's 300ms search debounce.
      await new Promise((resolve) => setTimeout(resolve, 400));
    });
    await screen.findByText('Tritanium');

    userEvent.click(screen.getByRole('button', { name: /spread %/i }));

    await waitFor(() => {
      expect(global.fetch).toHaveBeenLastCalledWith(
        'http://localhost:8080/market/profits?page=0&size=20&q=Trit&sort=spreadPercent&order=asc'
      );
    });

    await screen.findByText('Tritanium');
  });

  test('clicking the Spread % and Daily Cash Flow headers sorts and toggles order', async () => {
    global.fetch.mockResolvedValue({
      ok: true,
      json: () =>
        Promise.resolve({
          content: [
            {
              typeId: 34,
              name: 'Tritanium',
              buyPrice: 4.5,
              sellPrice: 5.25,
              spreadPercent: 16.67,
              dailyCashFlow: 125000.5,
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
        }),
    });

    renderDashboard();
    await screen.findByText('Tritanium');

    userEvent.click(screen.getByRole('button', { name: /spread %/i }));

    await waitFor(() => {
      expect(global.fetch).toHaveBeenLastCalledWith(
        expect.stringContaining('sort=spreadPercent')
      );
    });
    expect(global.fetch).toHaveBeenLastCalledWith(expect.stringContaining('order=asc'));

    await screen.findByText('Tritanium');
    expect(screen.getByRole('button', { name: /spread %/i })).toHaveTextContent('▲');

    userEvent.click(screen.getByRole('button', { name: /spread %/i }));

    await waitFor(() => {
      expect(global.fetch).toHaveBeenLastCalledWith(expect.stringContaining('order=desc'));
    });
    expect(global.fetch).toHaveBeenLastCalledWith(
      expect.stringContaining('sort=spreadPercent')
    );

    await screen.findByText('Tritanium');
    userEvent.click(screen.getByRole('button', { name: /spread %/i }));

    await waitFor(() => {
      expect(global.fetch).toHaveBeenLastCalledWith(expect.stringContaining('order=asc'));
    });
    expect(global.fetch).toHaveBeenLastCalledWith(
      expect.stringContaining('sort=spreadPercent')
    );

    await screen.findByText('Tritanium');
    userEvent.click(screen.getByRole('button', { name: /daily cash flow/i }));

    await waitFor(() => {
      expect(global.fetch).toHaveBeenLastCalledWith(
        expect.stringContaining('sort=dailyCashFlow')
      );
    });
    expect(global.fetch).toHaveBeenLastCalledWith(expect.stringContaining('order=asc'));

    await screen.findByText('Tritanium');
  });

  // useHubs() fires exactly once on mount, before the profits-fetch effect (hook-registration
  // order mirrors the component body's top-to-bottom order) - so with queued mockResolvedValueOnce
  // responses consumed strictly in call order, call #1 is always the hubs fetch. Every caller
  // below queues a 5-hub response first so the bodies it actually cares about land on the
  // profits calls they're meant for, not shifted by one.
  function mockFetchResponses(...bodies) {
    global.fetch.mockResolvedValueOnce({ ok: true, json: () => Promise.resolve(FIVE_HUBS_RESPONSE) });
    bodies.forEach((body) => {
      global.fetch.mockResolvedValueOnce({ ok: true, json: () => Promise.resolve(body) });
    });
  }

  test('shows page info and disables the previous button on the first page when there are multiple pages', async () => {
    mockFetchResponses({
      content: [
        {
          typeId: 34,
          name: 'Tritanium',
          buyPrice: 4.5,
          sellPrice: 5.25,
          spreadPercent: 16.67,
          dailyCashFlow: 125000.5,
        },
      ],
      page: 0,
      size: 20,
      totalElements: 50,
    });

    renderDashboard();
    await screen.findByText('Tritanium');

    expect(screen.getByText('Page 1 of 3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /previous/i })).toBeDisabled();
    expect(screen.getByRole('button', { name: /next/i })).toBeEnabled();
  });

  test('clicking next requests the next page and clicking previous returns to the prior page', async () => {
    mockFetchResponses(
      {
        content: [
          {
            typeId: 34,
            name: 'Tritanium',
            buyPrice: 4.5,
            sellPrice: 5.25,
            spreadPercent: 16.67,
            dailyCashFlow: 125000.5,
          },
        ],
        page: 0,
        size: 20,
        totalElements: 50,
      },
      {
        content: [
          {
            typeId: 35,
            name: 'Pyerite',
            buyPrice: 1.5,
            sellPrice: 2.25,
            spreadPercent: 10,
            dailyCashFlow: 5000,
          },
        ],
        page: 1,
        size: 20,
        totalElements: 50,
      },
      {
        content: [
          {
            typeId: 34,
            name: 'Tritanium',
            buyPrice: 4.5,
            sellPrice: 5.25,
            spreadPercent: 16.67,
            dailyCashFlow: 125000.5,
          },
        ],
        page: 0,
        size: 20,
        totalElements: 50,
      }
    );

    renderDashboard();
    await screen.findByText('Tritanium');

    userEvent.click(screen.getByRole('button', { name: /next/i }));

    await screen.findByText('Pyerite');
    expect(global.fetch).toHaveBeenLastCalledWith(
      'http://localhost:8080/market/profits?page=1&size=20'
    );
    expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /previous/i })).toBeEnabled();
    expect(screen.getByRole('button', { name: /next/i })).toBeEnabled();

    userEvent.click(screen.getByRole('button', { name: /previous/i }));

    await screen.findByText('Tritanium');
    expect(global.fetch).toHaveBeenLastCalledWith(
      'http://localhost:8080/market/profits?page=0&size=20'
    );
    expect(screen.getByText('Page 1 of 3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /previous/i })).toBeDisabled();
  });

  test('disables the next button once the last page is reached', async () => {
    mockFetchResponses(
      {
        content: [
          {
            typeId: 34,
            name: 'Tritanium',
            buyPrice: 4.5,
            sellPrice: 5.25,
            spreadPercent: 16.67,
            dailyCashFlow: 125000.5,
          },
        ],
        page: 0,
        size: 20,
        totalElements: 25,
      },
      {
        content: [
          {
            typeId: 35,
            name: 'Pyerite',
            buyPrice: 1.5,
            sellPrice: 2.25,
            spreadPercent: 10,
            dailyCashFlow: 5000,
          },
        ],
        page: 1,
        size: 20,
        totalElements: 25,
      }
    );

    renderDashboard();
    await screen.findByText('Tritanium');

    userEvent.click(screen.getByRole('button', { name: /next/i }));

    await screen.findByText('Pyerite');
    expect(screen.getByText('Page 2 of 2')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /next/i })).toBeDisabled();
    expect(screen.getByRole('button', { name: /previous/i })).toBeEnabled();
  });

  test('typing a new search query resets pagination back to page 0', async () => {
    mockFetchResponses(
      {
        content: [
          {
            typeId: 34,
            name: 'Tritanium',
            buyPrice: 4.5,
            sellPrice: 5.25,
            spreadPercent: 16.67,
            dailyCashFlow: 125000.5,
          },
        ],
        page: 0,
        size: 20,
        totalElements: 50,
      },
      {
        content: [
          {
            typeId: 35,
            name: 'Pyerite',
            buyPrice: 1.5,
            sellPrice: 2.25,
            spreadPercent: 10,
            dailyCashFlow: 5000,
          },
        ],
        page: 1,
        size: 20,
        totalElements: 50,
      },
      {
        content: [
          {
            typeId: 34,
            name: 'Tritanium',
            buyPrice: 4.5,
            sellPrice: 5.25,
            spreadPercent: 16.67,
            dailyCashFlow: 125000.5,
          },
        ],
        page: 0,
        size: 20,
        totalElements: 1,
      }
    );

    renderDashboard();
    await screen.findByText('Tritanium');

    userEvent.click(screen.getByRole('button', { name: /next/i }));
    await screen.findByText('Pyerite');
    expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();

    const searchInput = screen.getByRole('textbox', { name: /search by item name/i });

    await act(async () => {
      userEvent.type(searchInput, 'Trit');
      // Wait comfortably past the component's 300ms search debounce.
      await new Promise((resolve) => setTimeout(resolve, 400));
    });

    await screen.findByText('Tritanium');
    expect(global.fetch).toHaveBeenLastCalledWith(
      'http://localhost:8080/market/profits?page=0&size=20&q=Trit'
    );
    expect(screen.getByText('Page 1 of 1')).toBeInTheDocument();
  });

  test('clicking a sort header resets pagination back to page 0', async () => {
    mockFetchResponses(
      {
        content: [
          {
            typeId: 34,
            name: 'Tritanium',
            buyPrice: 4.5,
            sellPrice: 5.25,
            spreadPercent: 16.67,
            dailyCashFlow: 125000.5,
          },
        ],
        page: 0,
        size: 20,
        totalElements: 50,
      },
      {
        content: [
          {
            typeId: 35,
            name: 'Pyerite',
            buyPrice: 1.5,
            sellPrice: 2.25,
            spreadPercent: 10,
            dailyCashFlow: 5000,
          },
        ],
        page: 1,
        size: 20,
        totalElements: 50,
      },
      {
        content: [
          {
            typeId: 34,
            name: 'Tritanium',
            buyPrice: 4.5,
            sellPrice: 5.25,
            spreadPercent: 16.67,
            dailyCashFlow: 125000.5,
          },
        ],
        page: 0,
        size: 20,
        totalElements: 50,
      }
    );

    renderDashboard();
    await screen.findByText('Tritanium');

    userEvent.click(screen.getByRole('button', { name: /next/i }));
    await screen.findByText('Pyerite');
    expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();

    userEvent.click(screen.getByRole('button', { name: /spread %/i }));

    await waitFor(() => {
      expect(global.fetch).toHaveBeenLastCalledWith(
        'http://localhost:8080/market/profits?page=0&size=20&sort=spreadPercent&order=asc'
      );
    });
    await screen.findByText('Tritanium');
    expect(screen.getByText('Page 1 of 3')).toBeInTheDocument();
  });

  // eve-041: manual sync is disabled (frontend button and backend POST /market/sync are commented
  // out); these tests are kept commented out to restore together with it.
  /*
  describe('manual sync trigger', () => {
    test('shows an enabled "Sync now" button with no status message before any sync is triggered', async () => {
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      expect(screen.getByRole('button', { name: /sync now/i })).toBeEnabled();
      expect(
        screen.queryByText(/sync (started|already running|in progress|complete)/i)
      ).not.toBeInTheDocument();
    });

    test('disables the button and shows "Sync started" immediately after a 202 trigger response', async () => {
      let resolveStatus;
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return Promise.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        }
        if (url === SYNC_STATUS_URL) {
          return new Promise((resolve) => {
            resolveStatus = resolve;
          });
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      expect(await screen.findByText('Sync started…')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /sync now/i })).toBeDisabled();

      await act(async () => {
        resolveStatus(okJson({ running: false, lastCompletedAt: null }));
      });
    });

    test('disables the button and shows "Sync already running" after a 409 trigger response', async () => {
      let resolveStatus;
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return Promise.resolve({
            status: 409,
            json: () => Promise.resolve({ status: 'already_running' }),
          });
        }
        if (url === SYNC_STATUS_URL) {
          return new Promise((resolve) => {
            resolveStatus = resolve;
          });
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      expect(await screen.findByText('Sync already running…')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /sync now/i })).toBeDisabled();

      await act(async () => {
        resolveStatus(okJson({ running: false, lastCompletedAt: null }));
      });
    });

    test('fetches sync-trigger and sync-status from window._env_.API_BASE_URL when a runtime API base override is configured (eve-004)', async () => {
      window._env_ = { API_BASE_URL: 'http://eve-backend.example.com:9090' };
      const OVERRIDDEN_SYNC_TRIGGER_URL = 'http://eve-backend.example.com:9090/market/sync';
      const OVERRIDDEN_SYNC_STATUS_URL = 'http://eve-backend.example.com:9090/market/sync/status';
      global.fetch.mockImplementation((url) => {
        if (url.startsWith('http://eve-backend.example.com:9090/market/profits')) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === OVERRIDDEN_SYNC_TRIGGER_URL) {
          return Promise.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        }
        if (url === OVERRIDDEN_SYNC_STATUS_URL) {
          return okJson({ running: false, lastCompletedAt: '2026-11-18T00:00:00Z' });
        }
        // The hub-list fetch (useHubs) also reads the overridden base URL at call time, so it
        // lands at the OVERRIDDEN host here, not the plain HUBS_URL constant (localhost:8080).
        if (url === 'http://eve-backend.example.com:9090/market/hubs') {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      expect(await screen.findByText('Sync complete')).toBeInTheDocument();
      expect(global.fetch).toHaveBeenCalledWith(OVERRIDDEN_SYNC_TRIGGER_URL, { method: 'POST' });
      expect(global.fetch).toHaveBeenCalledWith(OVERRIDDEN_SYNC_STATUS_URL);
    });

    test('treats an immediate "not running" status check right after triggering as already complete', async () => {
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return Promise.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        }
        if (url === SYNC_STATUS_URL) {
          return okJson({ running: false, lastCompletedAt: '2026-11-18T00:00:00Z' });
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      expect(await screen.findByText('Sync complete')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /sync now/i })).toBeEnabled();
    });

    test(
      'once polling observes the sync finish, shows sync complete, re-enables the button, and refetches the profits list',
      async () => {
        const statusQueue = [
          { running: true, lastCompletedAt: null },
          { running: false, lastCompletedAt: '2026-11-18T00:00:00Z' },
        ];
        let profitsCallCount = 0;
        global.fetch.mockImplementation((url) => {
          if (url.startsWith(PROFITS_URL_PREFIX)) {
            profitsCallCount += 1;
            return okJson(EMPTY_PROFITS_RESPONSE);
          }
          if (url === SYNC_TRIGGER_URL) {
            return Promise.resolve({
              status: 202,
              json: () => Promise.resolve({ status: 'started' }),
            });
          }
          if (url === SYNC_STATUS_URL) {
            const body = statusQueue.length > 1 ? statusQueue.shift() : statusQueue[0];
            return okJson(body);
          }
          if (url === HUBS_URL) {
            return okJson([]);
          }
          throw new Error(`Unexpected fetch to ${url}`);
        });

        renderDashboard();
        await screen.findByText(/no trading profit data/i);
        const profitsCallsBeforeSync = profitsCallCount;

        userEvent.click(screen.getByRole('button', { name: /sync now/i }));

        await screen.findByText('Sync in progress…');
        expect(screen.getByRole('button', { name: /sync now/i })).toBeDisabled();

        await act(async () => {
          await new Promise((resolve) => setTimeout(resolve, 3200));
        });

        expect(await screen.findByText('Sync complete')).toBeInTheDocument();
        expect(screen.getByRole('button', { name: /sync now/i })).toBeEnabled();
        expect(profitsCallCount).toBeGreaterThan(profitsCallsBeforeSync);
      },
      10000
    );

    test('shows an error and re-enables the button when the sync trigger request fails on the network', async () => {
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return Promise.reject(new Error('network error'));
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      expect(await screen.findByText(/unable to start sync/i)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /sync now/i })).toBeEnabled();
    });

    test('shows an error and re-enables the button when checking sync status fails on the network', async () => {
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return Promise.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        }
        if (url === SYNC_STATUS_URL) {
          return Promise.reject(new Error('network error'));
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      expect(await screen.findByText(/unable to check sync status/i)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /sync now/i })).toBeEnabled();
    });

    test(
      'does not send a second sync-status request while the first is still pending, even after the old fixed-interval period elapses',
      async () => {
        const firstStatusCall = deferred();
        let statusCallCount = 0;
        global.fetch.mockImplementation((url) => {
          if (url.startsWith(PROFITS_URL_PREFIX)) {
            return okJson(EMPTY_PROFITS_RESPONSE);
          }
          if (url === SYNC_TRIGGER_URL) {
            return Promise.resolve({
              status: 202,
              json: () => Promise.resolve({ status: 'started' }),
            });
          }
          if (url === SYNC_STATUS_URL) {
            statusCallCount += 1;
            return firstStatusCall.promise;
          }
          if (url === HUBS_URL) {
            return okJson([]);
          }
          throw new Error(`Unexpected fetch to ${url}`);
        });

        renderDashboard();
        await screen.findByText(/no trading profit data/i);

        userEvent.click(screen.getByRole('button', { name: /sync now/i }));

        await waitFor(() => expect(statusCallCount).toBe(1));

        // Wait comfortably past the old fixed 3000ms interval period while the
        // first status request is still unresolved.
        await act(async () => {
          await new Promise((resolve) => setTimeout(resolve, 3200));
        });

        expect(statusCallCount).toBe(1);

        await act(async () => {
          firstStatusCall.resolve(okJson({ running: false, lastCompletedAt: null }));
        });

        expect(await screen.findByText('Sync complete')).toBeInTheDocument();
      },
      10000
    );

    test(
      'stops polling sync status after the component unmounts',
      async () => {
        global.fetch.mockImplementation((url) => {
          if (url.startsWith(PROFITS_URL_PREFIX)) {
            return okJson(EMPTY_PROFITS_RESPONSE);
          }
          if (url === SYNC_TRIGGER_URL) {
            return Promise.resolve({
              status: 202,
              json: () => Promise.resolve({ status: 'started' }),
            });
          }
          if (url === SYNC_STATUS_URL) {
            return okJson({ running: true, lastCompletedAt: null });
          }
          if (url === HUBS_URL) {
            return okJson([]);
          }
          throw new Error(`Unexpected fetch to ${url}`);
        });

        const { unmount } = renderDashboard();
        await screen.findByText(/no trading profit data/i);

        userEvent.click(screen.getByRole('button', { name: /sync now/i }));
        await screen.findByText('Sync in progress…');

        const statusCallsAtUnmount = global.fetch.mock.calls.filter(
          ([url]) => url === SYNC_STATUS_URL
        ).length;

        unmount();

        await new Promise((resolve) => setTimeout(resolve, 3200));

        const statusCallsAfterWait = global.fetch.mock.calls.filter(
          ([url]) => url === SYNC_STATUS_URL
        ).length;
        expect(statusCallsAfterWait).toBe(statusCallsAtUnmount);
      },
      10000
    );

    test('does not leak a polling loop when the component unmounts while the sync trigger POST is still in flight', async () => {
      const triggerCall = deferred();
      let statusCallCount = 0;
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return triggerCall.promise;
        }
        if (url === SYNC_STATUS_URL) {
          statusCallCount += 1;
          return okJson({ running: true, lastCompletedAt: null });
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      const { unmount } = renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      unmount();

      // The POST resolves only after the component is gone.
      await act(async () => {
        triggerCall.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        await Promise.resolve();
      });

      // Give any (incorrectly) started polling loop a chance to fire.
      await new Promise((resolve) => setTimeout(resolve, 3200));

      expect(statusCallCount).toBe(0);
    });

    test('treats a missing or malformed "running" field as an error instead of silently treating it as complete', async () => {
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return Promise.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        }
        if (url === SYNC_STATUS_URL) {
          return okJson({ lastCompletedAt: null });
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      expect(await screen.findByText(/invalid sync status response/i)).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /sync now/i })).toBeEnabled();
    });

    test('ignores a successful sync-status response that resolves after the component has unmounted', async () => {
      const firstStatusCall = deferred();
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return Promise.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        }
        if (url === SYNC_STATUS_URL) {
          return firstStatusCall.promise;
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      const { unmount } = renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));
      await screen.findByText('Sync started…');

      const fetchCallsAtUnmount = global.fetch.mock.calls.length;

      unmount();

      await act(async () => {
        firstStatusCall.resolve(okJson({ running: true, lastCompletedAt: null }));
        await Promise.resolve();
      });

      // No new timeout/fetch should have been scheduled from the stale response.
      expect(global.fetch.mock.calls.length).toBe(fetchCallsAtUnmount);
    });

    test('ignores a failed sync-status response that resolves after the component has unmounted', async () => {
      const firstStatusCall = deferred();
      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === SYNC_TRIGGER_URL) {
          return Promise.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        }
        if (url === SYNC_STATUS_URL) {
          return firstStatusCall.promise;
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      const { unmount } = renderDashboard();
      await screen.findByText(/no trading profit data/i);

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));
      await screen.findByText('Sync started…');

      unmount();

      // Must not throw and must not attempt further state updates.
      await act(async () => {
        firstStatusCall.reject(new Error('stale network error'));
        await Promise.resolve();
      });
    });
  });
  */

  test('shows no "Sync now" button: manual sync is disabled, syncs run only on the backend schedule (eve-041)', async () => {
    global.fetch.mockResolvedValue({
      ok: true,
      json: () => Promise.resolve({ content: [], page: 0, size: 20, totalElements: 0 }),
    });

    renderDashboard();

    await screen.findByText(/no trading profit data/i);
    expect(screen.queryByRole('button', { name: /sync now/i })).not.toBeInTheDocument();
    expect(global.fetch).not.toHaveBeenCalledWith(expect.stringContaining('/market/sync'), expect.anything());
  });

  describe('profits fetch response ordering', () => {
    test('discards a stale, slower-resolving profits response that is superseded by a newer search request', async () => {
      const initialCall = deferred();
      const searchCall = deferred();
      global.fetch.mockImplementation((url) => {
        if (url === 'http://localhost:8080/market/profits?page=0&size=20') {
          return initialCall.promise;
        }
        if (url === 'http://localhost:8080/market/profits?page=0&size=20&q=Trit') {
          return searchCall.promise;
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();

      expect(screen.getByText(/loading/i)).toBeInTheDocument();

      const searchInput = screen.getByRole('textbox', { name: /search by item name/i });
      await act(async () => {
        userEvent.type(searchInput, 'Trit');
        // Wait comfortably past the component's 300ms search debounce so the
        // second (newer) request is actually sent while the first is still pending.
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      // The newer, search-filtered request resolves first (fast).
      await act(async () => {
        searchCall.resolve(
          okJson({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: 0,
            size: 20,
            totalElements: 1,
          })
        );
      });

      expect(await screen.findByText('Tritanium')).toBeInTheDocument();

      // The stale initial (unfiltered) request finally resolves after the
      // newer search request already won. It must be discarded.
      await act(async () => {
        initialCall.resolve(
          okJson({
            content: [
              {
                typeId: 35,
                name: 'Pyerite',
                buyPrice: 1.5,
                sellPrice: 2.25,
                spreadPercent: 10,
                dailyCashFlow: 5000,
              },
            ],
            page: 0,
            size: 20,
            totalElements: 50,
          })
        );
      });

      expect(screen.getByText('Tritanium')).toBeInTheDocument();
      expect(screen.queryByText('Pyerite')).not.toBeInTheDocument();
    });

    test('discards a stale profits request that fails after being superseded by a newer, successful request', async () => {
      const initialCall = deferred();
      const searchCall = deferred();
      global.fetch.mockImplementation((url) => {
        if (url === 'http://localhost:8080/market/profits?page=0&size=20') {
          return initialCall.promise;
        }
        if (url === 'http://localhost:8080/market/profits?page=0&size=20&q=Trit') {
          return searchCall.promise;
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();

      const searchInput = screen.getByRole('textbox', { name: /search by item name/i });
      await act(async () => {
        userEvent.type(searchInput, 'Trit');
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      // The newer, search-filtered request succeeds first.
      await act(async () => {
        searchCall.resolve(
          okJson({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: 0,
            size: 20,
            totalElements: 1,
          })
        );
      });

      expect(await screen.findByText('Tritanium')).toBeInTheDocument();

      // The stale initial request finally fails after the newer request
      // already won. It must be discarded, not shown as an error.
      await act(async () => {
        initialCall.reject(new Error('stale network error'));
      });

      expect(screen.getByText('Tritanium')).toBeInTheDocument();
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    });
  });

  describe('range filter inputs', () => {
    test('typing in a range filter debounces and adds it to the fetch URL', async () => {
      global.fetch.mockResolvedValue({
        ok: true,
        json: () => Promise.resolve({ content: [], page: 0, size: 20, totalElements: 0 }),
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      const buyPriceMinInput = screen.getByRole('spinbutton', { name: /buy price min/i });

      await act(async () => {
        userEvent.type(buyPriceMinInput, '10');
        // Wait comfortably past the component's 300ms filter debounce.
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      expect(global.fetch).toHaveBeenLastCalledWith(
        'http://localhost:8080/market/profits?page=0&size=20&buyPriceMin=10'
      );
    });

    test('typing values into all eight range filter inputs includes all of them in the fetch URL', async () => {
      global.fetch.mockResolvedValue({
        ok: true,
        json: () => Promise.resolve({ content: [], page: 0, size: 20, totalElements: 0 }),
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      await act(async () => {
        userEvent.type(screen.getByRole('spinbutton', { name: /buy price min/i }), '1');
        userEvent.type(screen.getByRole('spinbutton', { name: /buy price max/i }), '2');
        userEvent.type(screen.getByRole('spinbutton', { name: /sell price min/i }), '3');
        userEvent.type(screen.getByRole('spinbutton', { name: /sell price max/i }), '4');
        userEvent.type(screen.getByRole('spinbutton', { name: /spread % min/i }), '5');
        userEvent.type(screen.getByRole('spinbutton', { name: /spread % max/i }), '6');
        userEvent.type(screen.getByRole('spinbutton', { name: /cash flow min/i }), '7');
        userEvent.type(screen.getByRole('spinbutton', { name: /cash flow max/i }), '8');
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      expect(global.fetch).toHaveBeenLastCalledWith(
        'http://localhost:8080/market/profits?page=0&size=20&buyPriceMin=1&buyPriceMax=2' +
          '&sellPriceMin=3&sellPriceMax=4&spreadPercentMin=5&spreadPercentMax=6' +
          '&cashFlowMin=7&cashFlowMax=8'
      );
    });

    test('clearing a range filter value removes it from the fetch URL', async () => {
      global.fetch.mockResolvedValue({
        ok: true,
        json: () => Promise.resolve({ content: [], page: 0, size: 20, totalElements: 0 }),
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      const cashFlowMinInput = screen.getByRole('spinbutton', { name: /cash flow min/i });

      await act(async () => {
        userEvent.type(cashFlowMinInput, '100');
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      expect(global.fetch).toHaveBeenLastCalledWith(
        'http://localhost:8080/market/profits?page=0&size=20&cashFlowMin=100'
      );

      await act(async () => {
        userEvent.clear(cashFlowMinInput);
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      expect(global.fetch).toHaveBeenLastCalledWith(
        'http://localhost:8080/market/profits?page=0&size=20'
      );
    });

    test('changing a range filter resets pagination back to page 0', async () => {
      mockFetchResponses(
        {
          content: [
            {
              typeId: 34,
              name: 'Tritanium',
              buyPrice: 4.5,
              sellPrice: 5.25,
              spreadPercent: 16.67,
              dailyCashFlow: 125000.5,
            },
          ],
          page: 0,
          size: 20,
          totalElements: 50,
        },
        {
          content: [
            {
              typeId: 35,
              name: 'Pyerite',
              buyPrice: 1.5,
              sellPrice: 2.25,
              spreadPercent: 10,
              dailyCashFlow: 5000,
            },
          ],
          page: 1,
          size: 20,
          totalElements: 50,
        },
        {
          content: [
            {
              typeId: 34,
              name: 'Tritanium',
              buyPrice: 4.5,
              sellPrice: 5.25,
              spreadPercent: 16.67,
              dailyCashFlow: 125000.5,
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
        }
      );

      renderDashboard();
      await screen.findByText('Tritanium');

      userEvent.click(screen.getByRole('button', { name: /next/i }));
      await screen.findByText('Pyerite');
      expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();

      const sellPriceMaxInput = screen.getByRole('spinbutton', { name: /sell price max/i });

      await act(async () => {
        userEvent.type(sellPriceMaxInput, '50');
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      await screen.findByText('Tritanium');
      expect(global.fetch).toHaveBeenLastCalledWith(
        'http://localhost:8080/market/profits?page=0&size=20&sellPriceMax=50'
      );
      expect(screen.getByText('Page 1 of 1')).toBeInTheDocument();
    });
  });

  describe('hub selector (eve-034)', () => {
    // eve-041: manual sync disabled - kept commented out to restore with it.
    /*
    test('"Sync now" triggers a sync of the selected hub, not always Jita', async () => {
      let resolveStatus;
      global.fetch.mockImplementation((url) => {
        if (url === HUBS_URL) {
          return okJson(FIVE_HUBS_RESPONSE);
        }
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        if (url === `${SYNC_TRIGGER_URL}?hub=amarr`) {
          return Promise.resolve({ status: 202, json: () => Promise.resolve({ status: 'started' }) });
        }
        if (url === SYNC_STATUS_URL) {
          return new Promise((resolve) => {
            resolveStatus = resolve;
          });
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboardAt('/?hub=amarr');
      await screen.findByText(/no trading profit data/i);
      expect(await screen.findByRole('combobox', { name: /trade hub/i })).toHaveValue('amarr');

      userEvent.click(screen.getByRole('button', { name: /sync now/i }));

      expect(await screen.findByText('Sync started…')).toBeInTheDocument();
      expect(global.fetch).toHaveBeenCalledWith(`${SYNC_TRIGGER_URL}?hub=amarr`, { method: 'POST' });
      expect(global.fetch).not.toHaveBeenCalledWith(SYNC_TRIGGER_URL, { method: 'POST' });

      await act(async () => {
        resolveStatus(okJson({ running: false, lastCompletedAt: null }));
      });
    });
    */

    test('renders all 5 hubs fetched from GET /market/hubs as selector options', async () => {
      global.fetch.mockImplementation((url) => {
        if (url === HUBS_URL) {
          return okJson(FIVE_HUBS_RESPONSE);
        }
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      const select = await screen.findByRole('combobox', { name: /trade hub/i });
      const optionLabels = Array.from(select.options).map((option) => option.textContent);
      expect(optionLabels).toEqual(['Jita', 'Amarr', 'Dodixie', 'Rens', 'Hek']);
    });

    test('defaults to jita when the URL has no hub param, matching the old pre-eve-034 fetch exactly', async () => {
      global.fetch.mockImplementation((url) => {
        if (url === HUBS_URL) {
          return okJson(FIVE_HUBS_RESPONSE);
        }
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(EMPTY_PROFITS_RESPONSE);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText(/no trading profit data/i);

      const select = await screen.findByRole('combobox', { name: /trade hub/i });
      expect(select).toHaveValue('jita');
      // Exactly the same URL this fetch produced before eve-034 - no `hub` param at all.
      expect(global.fetch).toHaveBeenCalledWith('http://localhost:8080/market/profits?page=0&size=20');
    });

    test('selecting a different hub updates the URL, refetches with hub=..., and resets to page 0', async () => {
      global.fetch.mockImplementation((url) => {
        if (url === HUBS_URL) {
          return okJson(FIVE_HUBS_RESPONSE);
        }
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: 1,
            size: 20,
            totalElements: 50,
          });
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      // Starts on a non-default page (restored from the URL, eve-029) so that selecting a hub
      // resetting it back to 0 is actually observable, instead of coincidentally "already 0".
      renderDashboardAt('/?page=1');
      await screen.findByText('Tritanium');
      expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();

      const select = await screen.findByRole('combobox', { name: /trade hub/i });
      await act(async () => {
        userEvent.selectOptions(select, 'amarr');
      });

      await waitFor(() => {
        expect(global.fetch).toHaveBeenLastCalledWith(
          'http://localhost:8080/market/profits?page=0&size=20&hub=amarr'
        );
      });
    });

    test("each row's link to the item detail page carries the currently selected hub as a query param", async () => {
      global.fetch.mockImplementation((url) => {
        if (url === HUBS_URL) {
          return okJson(FIVE_HUBS_RESPONSE);
        }
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: 0,
            size: 20,
            totalElements: 1,
          });
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText('Tritanium');

      const select = screen.getByRole('combobox', { name: /trade hub/i });
      await act(async () => {
        userEvent.selectOptions(select, 'amarr');
      });
      await screen.findByText('Tritanium');

      const link = screen.getByRole('link', { name: 'Tritanium' });
      expect(link).toHaveAttribute('href', '/items/34?hub=amarr');
    });

    test("a row's link omits the hub query param entirely when the selected hub is still the default jita", async () => {
      global.fetch.mockImplementation((url) => {
        if (url === HUBS_URL) {
          return okJson(FIVE_HUBS_RESPONSE);
        }
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: 0,
            size: 20,
            totalElements: 1,
          });
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderDashboard();
      await screen.findByText('Tritanium');

      const link = screen.getByRole('link', { name: 'Tritanium' });
      expect(link).toHaveAttribute('href', '/items/34');
    });
  });

  describe('state persistence via URL (eve-029)', () => {
    test('restores search, a range filter, page, and sort from the URL on mount (simulated reload)', async () => {
      global.fetch.mockResolvedValue({
        ok: true,
        json: () =>
          Promise.resolve({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: 1,
            size: 20,
            totalElements: 50,
          }),
      });

      renderDashboardAt('/?q=Trit&page=1&sort=spreadPercent&order=asc&buyPriceMin=1');
      await screen.findByText('Tritanium');

      expect(screen.getByRole('textbox', { name: /search by item name/i })).toHaveValue('Trit');
      expect(screen.getByRole('spinbutton', { name: /buy price min/i })).toHaveValue(1);
      expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /spread %/i })).toHaveTextContent('▲');
      expect(global.fetch).toHaveBeenCalledWith(
        'http://localhost:8080/market/profits?page=1&size=20&q=Trit&sort=spreadPercent&order=asc&buyPriceMin=1'
      );
    });

    test('search, a range filter, a non-default page, and a non-default sort all survive navigating to an item detail page and back', async () => {
      function renderApp() {
        return render(
          <MemoryRouter initialEntries={['/']}>
            <Routes>
              <Route path="/" element={<TradingProfitDashboard />} />
              <Route path="/items/:typeId" element={<ItemDetailPage />} />
            </Routes>
          </MemoryRouter>
        );
      }

      global.fetch.mockImplementation((url) => {
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          const requestedPage = new URL(url).searchParams.get('page');
          return okJson({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: Number(requestedPage),
            size: 20,
            totalElements: 50,
          });
        }
        if (url.startsWith('http://localhost:8080/market/items/')) {
          return okJson([
            {
              name: 'Tritanium',
              date: '2026-11-19T00:00:00.000Z',
              buyPrice: 4.5,
              sellPrice: 5.25,
              percentageProfit: 16.67,
              cashFlow: 125000.5,
            },
          ]);
        }
        if (url === HUBS_URL) {
          return okJson([]);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      renderApp();
      await screen.findByText('Tritanium');

      const searchInput = screen.getByRole('textbox', { name: /search by item name/i });
      await act(async () => {
        userEvent.type(searchInput, 'Trit');
        await new Promise((resolve) => setTimeout(resolve, 400));
      });
      await screen.findByText('Tritanium');

      const buyPriceMinInput = screen.getByRole('spinbutton', { name: /buy price min/i });
      await act(async () => {
        userEvent.type(buyPriceMinInput, '1');
        await new Promise((resolve) => setTimeout(resolve, 400));
      });
      await screen.findByText('Tritanium');

      userEvent.click(screen.getByRole('button', { name: /spread %/i }));
      await waitFor(() => {
        expect(global.fetch).toHaveBeenLastCalledWith(expect.stringContaining('sort=spreadPercent'));
      });
      await screen.findByText('Tritanium');

      userEvent.click(screen.getByRole('button', { name: /next/i }));
      await waitFor(() => expect(screen.getByText('Page 2 of 3')).toBeInTheDocument());
      await screen.findByText('Tritanium');

      const link = screen.getByRole('link', { name: 'Tritanium' });
      await userEvent.click(link);

      const backLink = await screen.findByRole('link', { name: /back to dashboard/i });
      await userEvent.click(backLink);

      await screen.findByText('Tritanium');
      expect(screen.getByRole('textbox', { name: /search by item name/i })).toHaveValue('Trit');
      expect(screen.getByRole('spinbutton', { name: /buy price min/i })).toHaveValue(1);
      expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: /spread %/i })).toHaveTextContent('▲');
    });

    test('under React.StrictMode, a page restored from the URL on mount survives past the debounce window (no spurious page=0 refetch)', async () => {
      global.fetch.mockResolvedValue({
        ok: true,
        json: () =>
          Promise.resolve({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: 1,
            size: 20,
            totalElements: 50,
          }),
      });

      render(
        <React.StrictMode>
          <MemoryRouter initialEntries={['/?q=Trit&page=1']}>
            <TradingProfitDashboard />
          </MemoryRouter>
        </React.StrictMode>
      );

      await screen.findByText('Tritanium');
      expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();

      // Wait comfortably past the component's 300ms search/filter debounce windows - this is
      // exactly the window in which the old ref-based "skip first run" guard misfired under
      // StrictMode's mount->cleanup->mount effect replay (the ref keeps its value across the
      // replay, so the second invocation no longer sees itself as "the first run" and the
      // debounce fires anyway, resetting page back to 0).
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
      const pageZeroFetches = global.fetch.mock.calls.filter(([url]) => url.includes('page=0'));
      expect(pageZeroFetches).toHaveLength(0);
    });

    // Mirrors the StrictMode test immediately above, for the new eve-034 hub state: a hub
    // restored from the URL on mount must also survive StrictMode's mount->cleanup->mount effect
    // replay without a spurious page=0 refetch (the same failure class eve-029 fixed for
    // search/filters/page/sort - this proves it holds with `hub` present in the URL too).
    test('under React.StrictMode, a hub (and page) restored from the URL on mount survive past the debounce window', async () => {
      global.fetch.mockImplementation((url) => {
        if (url === HUBS_URL) {
          return okJson(FIVE_HUBS_RESPONSE);
        }
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson({
            content: [
              {
                typeId: 34,
                name: 'Tritanium',
                buyPrice: 4.5,
                sellPrice: 5.25,
                spreadPercent: 16.67,
                dailyCashFlow: 125000.5,
              },
            ],
            page: 1,
            size: 20,
            totalElements: 50,
          });
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });

      render(
        <React.StrictMode>
          <MemoryRouter initialEntries={['/?hub=amarr&page=1']}>
            <TradingProfitDashboard />
          </MemoryRouter>
        </React.StrictMode>
      );

      await screen.findByText('Tritanium');
      expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
      expect(await screen.findByRole('combobox', { name: /trade hub/i })).toHaveValue('amarr');

      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 400));
      });

      expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
      expect(screen.getByRole('combobox', { name: /trade hub/i })).toHaveValue('amarr');
      const defaultHubFetches = global.fetch.mock.calls.filter(
        ([url]) => url.startsWith(PROFITS_URL_PREFIX) && !url.includes('hub=amarr')
      );
      expect(defaultHubFetches).toHaveLength(0);
    });
  });

  describe('Multibuy list', () => {
    const TWO_ITEMS_PAGE = {
      content: [
        { typeId: 34, name: 'Tritanium', buyPrice: 4.5, sellPrice: 5.25, spreadPercent: 16.67, dailyCashFlow: 125000.5 },
        { typeId: 35, name: 'Pyerite', buyPrice: 9, sellPrice: 10, spreadPercent: 11.1, dailyCashFlow: 5000 },
      ],
      page: 0,
      size: 20,
      totalElements: 2,
    };

    function mockTwoItemsPage() {
      global.fetch.mockImplementation((url) => {
        if (url === HUBS_URL) {
          return okJson(FIVE_HUBS_RESPONSE);
        }
        if (url.startsWith(PROFITS_URL_PREFIX)) {
          return okJson(TWO_ITEMS_PAGE);
        }
        throw new Error(`Unexpected fetch to ${url}`);
      });
    }

    afterEach(() => {
      delete navigator.clipboard;
    });

    function openMultibuyList() {
      userEvent.click(screen.getByRole('button', { name: /multibuy list/i, expanded: false }));
      return screen.getByRole('region', { name: /multibuy list/i });
    }

    test('is collapsed by default, and the toggle shows how many items it holds', async () => {
      mockTwoItemsPage();
      renderDashboard();
      await screen.findByText('Tritanium');

      expect(screen.queryByRole('region', { name: /multibuy list/i })).not.toBeInTheDocument();
      const toggle = screen.getByRole('button', { name: /multibuy list/i, expanded: false });
      expect(toggle).toHaveTextContent('0');

      userEvent.click(screen.getByRole('button', { name: /add tritanium to multibuy list/i }));
      userEvent.click(screen.getByRole('button', { name: /add pyerite to multibuy list/i }));
      expect(toggle).toHaveTextContent('2');

      userEvent.click(toggle);
      expect(toggle).toHaveAttribute('aria-expanded', 'true');
      expect(screen.getByRole('region', { name: /multibuy list/i })).toBeInTheDocument();

      userEvent.click(toggle);
      expect(screen.queryByRole('region', { name: /multibuy list/i })).not.toBeInTheDocument();
    });

    test('the + adds the item once and turns into a red − that removes it again', async () => {
      mockTwoItemsPage();
      renderDashboard();
      await screen.findByText('Tritanium');

      const tritaniumButton = screen.getByRole('button', { name: /add tritanium to multibuy list/i });
      expect(tritaniumButton).toHaveTextContent('+');
      expect(tritaniumButton).not.toHaveClass('dashboard__add-button--added');

      userEvent.click(tritaniumButton);
      const list = openMultibuyList();
      expect(within(list).getByRole('spinbutton', { name: /quantity of tritanium/i })).toHaveValue(1);
      expect(tritaniumButton).toHaveAccessibleName(/remove tritanium from multibuy list/i);
      expect(tritaniumButton).toHaveTextContent('−');
      expect(tritaniumButton).toHaveClass('dashboard__add-button--added');
      expect(screen.getByRole('button', { name: /add pyerite to multibuy list/i })).not.toHaveClass(
        'dashboard__add-button--added'
      );

      userEvent.click(tritaniumButton);
      expect(screen.getByRole('button', { name: /multibuy list/i, expanded: false })).toHaveTextContent('0');
      expect(tritaniumButton).toHaveAccessibleName(/add tritanium to multibuy list/i);
      expect(tritaniumButton).toHaveTextContent('+');
    });

    test('the open list closes on a click outside it or on Escape, but not on a click inside it', async () => {
      mockTwoItemsPage();
      renderDashboard();
      await screen.findByText('Tritanium');
      userEvent.click(screen.getByRole('button', { name: /add tritanium to multibuy list/i }));

      const list = openMultibuyList();
      userEvent.click(within(list).getByRole('spinbutton', { name: /quantity of tritanium/i }));
      expect(screen.getByRole('region', { name: /multibuy list/i })).toBeInTheDocument();

      userEvent.click(screen.getByText('Pyerite'));
      expect(screen.queryByRole('region', { name: /multibuy list/i })).not.toBeInTheDocument();

      openMultibuyList();
      userEvent.keyboard('{Escape}');
      expect(screen.queryByRole('region', { name: /multibuy list/i })).not.toBeInTheDocument();
    });

    test('removing an item from the list turns its row button back into +', async () => {
      mockTwoItemsPage();
      renderDashboard();
      await screen.findByText('Tritanium');
      userEvent.click(screen.getByRole('button', { name: /add tritanium to multibuy list/i }));

      userEvent.click(within(openMultibuyList()).getByRole('button', { name: /^remove tritanium$/i }));

      expect(screen.getByRole('button', { name: /add tritanium to multibuy list/i })).toHaveTextContent('+');
    });

    test('starts empty, with a hint on how to add items', async () => {
      mockTwoItemsPage();
      renderDashboard();
      await screen.findByText('Tritanium');

      const list = openMultibuyList();
      expect(within(list).getByText(/use \+ on a row to add items/i)).toBeInTheDocument();
    });

    test('Copy for Multibuy sits by the toggle and copies the list in EVE\'s "Name xQuantity" format while it is collapsed', async () => {
      const writeText = jest.fn(() => Promise.resolve());
      Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
      mockTwoItemsPage();
      renderDashboard();
      await screen.findByText('Tritanium');

      userEvent.click(screen.getByRole('button', { name: /add tritanium to multibuy list/i }));
      userEvent.click(screen.getByRole('button', { name: /add pyerite to multibuy list/i }));
      expect(screen.queryByRole('region', { name: /multibuy list/i })).not.toBeInTheDocument();
      userEvent.click(screen.getByRole('button', { name: /copy for multibuy/i }));

      expect(writeText).toHaveBeenCalledWith('Tritanium x1\nPyerite x1');
      expect(await screen.findByText(/copied 2 items/i)).toBeInTheDocument();
    });

    test('Clear by the toggle empties the list; with an empty list Copy and Clear are hidden', async () => {
      mockTwoItemsPage();
      renderDashboard();
      await screen.findByText('Tritanium');
      expect(screen.queryByRole('button', { name: /^clear$/i })).not.toBeInTheDocument();

      userEvent.click(screen.getByRole('button', { name: /add pyerite to multibuy list/i }));
      userEvent.click(screen.getByRole('button', { name: /^clear$/i }));

      expect(screen.getByRole('button', { name: /multibuy list/i, expanded: false })).toHaveTextContent('0');
      expect(screen.queryByRole('button', { name: /copy for multibuy/i })).not.toBeInTheDocument();
    });

    test('the list survives a reload (fresh mount)', async () => {
      mockTwoItemsPage();
      const { unmount } = renderDashboard();
      await screen.findByText('Tritanium');
      userEvent.click(screen.getByRole('button', { name: /add pyerite to multibuy list/i }));
      unmount();

      renderDashboard();
      await screen.findByText('Tritanium');

      const list = openMultibuyList();
      expect(within(list).getByRole('spinbutton', { name: /quantity of pyerite/i })).toHaveValue(1);
    });
  });
});
