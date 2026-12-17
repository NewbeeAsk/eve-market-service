import { useEffect, useState } from 'react';
import { getApiBaseUrl } from '../config/apiBaseUrl';

// Function, not a const: the base URL must be read fresh on every call (see getApiBaseUrl's own
// comment) rather than frozen once at this module's import time.
function getHubsEndpoint() {
  return `${getApiBaseUrl()}/market/hubs`;
}

// eve-034 increment 2: shared by both TradingProfitDashboard (hub selector) and ItemDetailPage
// (hub display name lookup) - a single hook rather than each page duplicating this fetch, since
// both need the exact same data in the exact same shape (GET /market/hubs, see HubDto). Fetched
// once per mounted consumer (not cached/shared across consumers - this project has no existing
// cross-component data-cache idiom to follow, and GET /market/hubs is cheap/static config, not
// worth building one for here).
//
// On fetch failure, `hubs` simply stays [] rather than throwing - every caller (the dashboard's
// selector, the detail page's display-name lookup) already has its own graceful fallback for an
// empty/not-yet-loaded hub list, so there's no reason for this hook itself to surface an error
// state beyond that.
export function useHubs() {
  const [hubs, setHubs] = useState([]);
  const [status, setStatus] = useState('loading');

  useEffect(() => {
    let ignore = false;
    fetch(getHubsEndpoint())
      .then((response) => {
        if (!response.ok) {
          throw new Error(`Request failed with status ${response.status}`);
        }
        return response.json();
      })
      .then((body) => {
        if (ignore) {
          return;
        }
        setHubs(body);
        setStatus('success');
      })
      .catch(() => {
        if (ignore) {
          return;
        }
        setStatus('error');
      });
    return () => {
      ignore = true;
    };
  }, []);

  return { hubs, status };
}
