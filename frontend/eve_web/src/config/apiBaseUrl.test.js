import { getApiBaseUrl } from './apiBaseUrl';

// Jest/jsdom never loads public/env-config.js (that's an nginx/Docker runtime concern, not a
// build-time one - see docker-entrypoint.d/40-env-config.sh), so `window._env_` starts every test run undefined.
// Each test restores it afterward so one test's override can't leak into another.
describe('getApiBaseUrl', () => {
  const originalEnv = window._env_;

  afterEach(() => {
    window._env_ = originalEnv;
  });

  test('returns the localhost:8080 default when window._env_ is undefined', () => {
    delete window._env_;

    expect(getApiBaseUrl()).toBe('http://localhost:8080');
  });

  test('returns the localhost:8080 default when window._env_.API_BASE_URL is not set', () => {
    window._env_ = {};

    expect(getApiBaseUrl()).toBe('http://localhost:8080');
  });

  test('returns window._env_.API_BASE_URL when it is set', () => {
    window._env_ = { API_BASE_URL: 'http://eve-backend.example.com:8080' };

    expect(getApiBaseUrl()).toBe('http://eve-backend.example.com:8080');
  });

  // `npm start` (CRA dev server) and any non-Docker static host serve public/env-config.js
  // verbatim - only the Docker/nginx/envsubst path (docker-entrypoint.d/40-env-config.sh)
  // actually substitutes the placeholder. Without this check, the uninterpolated template's
  // literal string "${API_BASE_URL}" would be treated as a real, truthy override.
  test('returns the default when window._env_.API_BASE_URL still holds the unsubstituted ${API_BASE_URL} placeholder', () => {
    window._env_ = { API_BASE_URL: '${API_BASE_URL}' };

    expect(getApiBaseUrl()).toBe('http://localhost:8080');
  });
});
