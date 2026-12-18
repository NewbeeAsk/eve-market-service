import { useEffect, useState } from 'react';
import { getApiBaseUrl } from '../config/apiBaseUrl';

function getGroupsEndpoint() {
  return `${getApiBaseUrl()}/market/groups`;
}

// eve-035: the market group tree for the Market page's browser (GET /market/groups). The backend
// builds it from ~2,100 ESI calls and caches it for 24h, warming it at startup - so right after a
// backend restart this request can take minutes; the caller shows a loading state meanwhile.
export function useMarketGroups() {
  const [state, setState] = useState({ status: 'loading', tree: [], error: '' });

  useEffect(() => {
    let ignore = false;
    fetch(getGroupsEndpoint())
      .then((response) => {
        if (!response.ok) {
          throw new Error(`Request failed with status ${response.status}`);
        }
        return response.json();
      })
      .then((tree) => {
        if (!ignore) {
          setState({ status: 'success', tree, error: '' });
        }
      })
      .catch((error) => {
        if (!ignore) {
          setState({ status: 'error', tree: [], error: error.message });
        }
      });
    return () => {
      ignore = true;
    };
  }, []);

  return state;
}
