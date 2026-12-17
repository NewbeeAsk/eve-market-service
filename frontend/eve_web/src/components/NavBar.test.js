import React from 'react';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import NavBar, { NAV_LAST_LOCATION_KEY } from './NavBar';

function LocationProbe() {
  const location = useLocation();
  return <p data-testid="location">{`${location.pathname}${location.search}`}</p>;
}

function renderAt(initialEntry) {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <NavBar />
      <Routes>
        <Route path="*" element={<LocationProbe />} />
      </Routes>
    </MemoryRouter>
  );
}

describe('NavBar', () => {
  afterEach(() => {
    window.sessionStorage.clear();
  });

  test('marks the current section as active', () => {
    renderAt('/market/34');
    expect(screen.getByRole('link', { name: 'Market' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('link', { name: 'Trading Profits' })).not.toHaveAttribute('aria-current');
  });

  test('switching sections and back keeps the dashboard filters', () => {
    renderAt('/?q=trit&spreadPercentMin=10&hub=amarr');

    userEvent.click(screen.getByRole('link', { name: 'Market' }));
    expect(screen.getByTestId('location')).toHaveTextContent(/^\/market$/);

    userEvent.click(screen.getByRole('link', { name: 'Trading Profits' }));
    expect(screen.getByTestId('location')).toHaveTextContent('/?q=trit&spreadPercentMin=10&hub=amarr');
  });

  test('remembers the market item and hub that were open', () => {
    window.sessionStorage.setItem(NAV_LAST_LOCATION_KEY, JSON.stringify({ market: '/market/34?hub=dodixie' }));
    renderAt('/');

    expect(screen.getByRole('link', { name: 'Market' })).toHaveAttribute('href', '/market/34?hub=dodixie');
  });

  test('an item page opened from the dashboard does not replace the remembered dashboard URL', () => {
    window.sessionStorage.setItem(NAV_LAST_LOCATION_KEY, JSON.stringify({ profits: '/?q=trit' }));
    renderAt('/items/34');

    expect(screen.getByRole('link', { name: 'Trading Profits' })).toHaveAttribute('href', '/?q=trit');
  });

  test('the Inter-Hub Trading tab is active on its list and item pages and remembers the list', () => {
    window.sessionStorage.setItem(NAV_LAST_LOCATION_KEY, JSON.stringify({ interhub: '/inter-hub?from=amarr&to=jita' }));
    renderAt('/inter-hub/28659?from=amarr&to=jita');

    const link = screen.getByRole('link', { name: 'Inter-Hub Trading' });
    expect(link).toHaveAttribute('aria-current', 'page');
    expect(link).toHaveAttribute('href', '/inter-hub?from=amarr&to=jita');
  });

  test('ignores a stored location that points off the site', () => {
    window.sessionStorage.setItem(NAV_LAST_LOCATION_KEY, JSON.stringify({ market: '//evil.example/x' }));
    renderAt('/');

    expect(screen.getByRole('link', { name: 'Market' })).toHaveAttribute('href', '/market');
  });
});
