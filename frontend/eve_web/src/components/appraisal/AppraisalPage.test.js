import React from 'react';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import AppraisalPage, { APPRAISAL_TEXT_KEY, formatIsk, formatVolume } from './AppraisalPage';

const API = 'http://localhost:8080';
const HUBS_URL = `${API}/market/hubs`;
const APPRAISAL_URL = `${API}/market/appraisal`;

const HUBS = [
  { slug: 'jita', displayName: 'Jita' },
  { slug: 'amarr', displayName: 'Amarr' },
];

const RESULT = {
  hub: 'jita',
  items: [
    {
      typeId: 587,
      name: 'Rifter',
      quantity: 2,
      unitVolume: 2500,
      totalVolume: 5000,
      buyPrice: 300000,
      buyTotal: 600000,
      sellPrice: 400000,
      sellTotal: 800000,
    },
    {
      typeId: 40,
      name: 'Megacyte',
      quantity: 3,
      unitVolume: null,
      totalVolume: null,
      buyPrice: null,
      buyTotal: null,
      sellPrice: null,
      sellTotal: null,
    },
  ],
  unknownLines: ['Not A Real Item 5'],
  buyTotal: 600000,
  sellTotal: 800000,
  splitTotal: 700000,
  volumeTotal: 5000,
  pricesAsOf: '2026-12-17T12:04:02Z',
};

function okJson(body) {
  return Promise.resolve({ ok: true, json: () => Promise.resolve(body) });
}

function mockApi(appraisal = () => okJson(RESULT)) {
  global.fetch = jest.fn((url, options) => {
    if (url === HUBS_URL) return okJson(HUBS);
    if (url === APPRAISAL_URL) return appraisal(JSON.parse(options.body));
    throw new Error(`Unexpected fetch to ${url}`);
  });
}

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{`${location.pathname}${location.search}`}</div>;
}

async function renderPage(path = '/appraisal') {
  const view = render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/appraisal" element={<AppraisalPage />} />
      </Routes>
      <LocationProbe />
    </MemoryRouter>
  );
  // The hub list loads on mount; waiting for it keeps its state update inside the test.
  await screen.findByRole('option', { name: 'Amarr' });
  return view;
}

function appraisalBodies() {
  return global.fetch.mock.calls.filter(([url]) => url === APPRAISAL_URL).map(([, options]) => JSON.parse(options.body));
}

beforeEach(() => {
  window.sessionStorage.clear();
});

afterEach(() => {
  delete global.fetch;
});

test('formats ISK and volumes in full', () => {
  expect(formatIsk(606000)).toBe('606,000.00 ISK');
  expect(formatIsk(null)).toBe('—');
  expect(formatVolume(5015.5)).toBe('5,015.5 m³');
  expect(formatVolume(undefined)).toBe('—');
});

test('posts the pasted list for Jita and shows totals, rows and unrecognised lines', async () => {
  mockApi();
  await renderPage();

  await userEvent.type(screen.getByLabelText('Items'), '2 x Rifter');
  await userEvent.click(screen.getByRole('button', { name: 'Appraise' }));

  expect(await screen.findByTestId('quick-sell-total')).toHaveTextContent('600,000.00 ISK');
  expect(appraisalBodies()).toEqual([{ hub: 'jita', text: '2 x Rifter' }]);

  const totals = screen.getByRole('region', { name: 'Totals' });
  expect(within(totals).getByText('Quick sell (Jita buy)')).toBeInTheDocument();
  expect(within(totals).getByText('700,000.00 ISK')).toBeInTheDocument();
  expect(within(totals).getByText('5,000 m³')).toBeInTheDocument();
  expect(within(totals).getByText(/1 of 2 item types priced/)).toHaveTextContent('17 Dec 12:04 UTC');

  const rows = screen.getAllByRole('row');
  expect(within(rows[1]).getByRole('link', { name: 'Rifter' })).toHaveAttribute('href', '/market/587');
  expect(within(rows[1]).getByText('300,000.00 ISK')).toBeInTheDocument();
  expect(within(rows[2]).getAllByText('—')).toHaveLength(5);

  const unknown = screen.getByRole('region', { name: 'Not recognised' });
  expect(within(unknown).getByText('Not A Real Item 5')).toBeInTheDocument();
});

test('changing the hub after appraising puts it in the URL and revalues the list there', async () => {
  mockApi((body) => okJson({ ...RESULT, hub: body.hub }));
  await renderPage();

  await userEvent.type(screen.getByLabelText('Items'), 'Rifter');
  await userEvent.click(screen.getByRole('button', { name: 'Appraise' }));
  await screen.findByTestId('quick-sell-total');

  await userEvent.selectOptions(screen.getByLabelText('Hub'), 'amarr');

  await waitFor(() => expect(appraisalBodies()).toHaveLength(2));
  expect(appraisalBodies()[1]).toEqual({ hub: 'amarr', text: 'Rifter' });
  expect(screen.getByTestId('location')).toHaveTextContent('/appraisal?hub=amarr');
  expect(await screen.findByText('Quick sell (Amarr buy)')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Rifter' })).toHaveAttribute('href', '/market/587?hub=amarr');
});

test('changing the hub before appraising does not send anything', async () => {
  mockApi();
  await renderPage();

  await userEvent.selectOptions(screen.getByLabelText('Hub'), 'amarr');

  expect(screen.getByTestId('location')).toHaveTextContent('/appraisal?hub=amarr');
  expect(appraisalBodies()).toHaveLength(0);
});

test('an empty list is not sent', async () => {
  mockApi();
  await renderPage();

  await userEvent.click(screen.getByRole('button', { name: 'Appraise' }));

  expect(screen.getByRole('alert')).toHaveTextContent('Paste at least one item.');
  expect(appraisalBodies()).toHaveLength(0);
});

test("shows the backend's message when it rejects the list", async () => {
  mockApi(() =>
    Promise.resolve({ ok: false, status: 400, json: () => Promise.resolve({ message: 'The list is too long - at most 1000 lines' }) })
  );
  await renderPage();

  await userEvent.type(screen.getByLabelText('Items'), 'Rifter');
  await userEvent.click(screen.getByRole('button', { name: 'Appraise' }));

  expect(await screen.findByRole('alert')).toHaveTextContent('The list is too long - at most 1000 lines');
});

test('keeps the pasted list across visits within the tab, and Clear empties it', async () => {
  mockApi();
  const { unmount } = await renderPage();
  await userEvent.type(screen.getByLabelText('Items'), 'Rifter');
  unmount();

  await renderPage();
  expect(screen.getByLabelText('Items')).toHaveValue('Rifter');

  await userEvent.click(screen.getByRole('button', { name: 'Clear' }));
  expect(screen.getByLabelText('Items')).toHaveValue('');
  expect(window.sessionStorage.getItem(APPRAISAL_TEXT_KEY)).toBe('');
});
