import React, { useEffect } from 'react';
import { Link, useLocation } from 'react-router-dom';
import './NavBar.css';

// Where each section was last left (path + query string), so switching sections and back restores
// its filters, sort, page, hub and open item - every page keeps that state in its URL. Kept in
// sessionStorage: it survives reloads within the tab, and a new tab starts clean.
export const NAV_LAST_LOCATION_KEY = 'eve.navLastLocation';

// eve-035: the top bar shared by every page. "Trading Profits" covers the dashboard and the item
// detail pages it links to (/items/...), "Market" covers /market and /market/:typeId,
// "Inter-Hub Trading" (eve-037) covers /inter-hub and /inter-hub/:typeId, "Appraisal" (eve-043)
// is /appraisal.
const LINKS = [
  {
    id: 'profits',
    to: '/',
    label: 'Trading Profits',
    isActive: (path) => path === '/' || path.startsWith('/items/'),
    // Only the dashboard itself is remembered, not an item page opened from it.
    remembers: (path) => path === '/',
  },
  {
    id: 'market',
    to: '/market',
    label: 'Market',
    isActive: (path) => path === '/market' || path.startsWith('/market/'),
    remembers: (path) => path === '/market' || path.startsWith('/market/'),
  },
  {
    id: 'interhub',
    to: '/inter-hub',
    label: 'Inter-Hub Trading',
    isActive: (path) => path === '/inter-hub' || path.startsWith('/inter-hub/'),
    // Like Trading Profits: the list is remembered, not an item opened from it.
    remembers: (path) => path === '/inter-hub',
  },
  {
    id: 'appraisal',
    to: '/appraisal',
    label: 'Appraisal',
    isActive: (path) => path === '/appraisal',
    remembers: (path) => path === '/appraisal',
  },
];

function readLastLocations() {
  try {
    const parsed = JSON.parse(window.sessionStorage.getItem(NAV_LAST_LOCATION_KEY) || '{}');
    return parsed && typeof parsed === 'object' ? parsed : {};
  } catch (error) {
    return {};
  }
}

function NavBar() {
  const { pathname, search } = useLocation();
  const lastLocations = readLastLocations();

  useEffect(() => {
    const link = LINKS.find((l) => l.remembers(pathname));
    if (!link) {
      return;
    }
    const stored = readLastLocations();
    stored[link.id] = `${pathname}${search}`;
    window.sessionStorage.setItem(NAV_LAST_LOCATION_KEY, JSON.stringify(stored));
  }, [pathname, search]);

  return (
    <header className="navbar">
      <div className="navbar__brand">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="#7c5cff" strokeWidth="2" aria-hidden="true">
          <path d="M12 2 21 7v10l-9 5-9-5V7z" />
          <path d="M12 22V12M21 7l-9 5-9-5" />
        </svg>
        EVE Service
      </div>
      <nav aria-label="Main" className="navbar__links">
        {LINKS.map((link) => {
          const active = link.isActive(pathname);
          // The section on screen links to the current URL itself (storage is only written after
          // this render); others to where they were left. Only same-site paths are trusted.
          const stored = link.remembers(pathname) ? `${pathname}${search}` : lastLocations[link.id];
          const target = typeof stored === 'string' && stored.startsWith('/') && !stored.startsWith('//') ? stored : link.to;
          return (
            <Link
              key={link.id}
              to={target}
              className={`navbar__link${active ? ' navbar__link--active' : ''}`}
              aria-current={active ? 'page' : undefined}
            >
              {link.label}
            </Link>
          );
        })}
      </nav>
    </header>
  );
}

export default NavBar;
