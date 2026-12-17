// Backend API base URL, resolved at CALL time (not module-load time) so that a runtime override
// set after this module is first imported - e.g. by a test, or by the real
// public/env-config.js script tag loading before the app bundle - is always honored.
//
// This is deliberately NOT a CRA build-time REACT_APP_* var: this app is built once into a
// Docker image (frontend/eve_web/Dockerfile), and a build-time var would require rebuilding the
// image per deployment target. Instead, `window._env_` is populated at container *startup* by
// docker-entrypoint.d/40-env-config.sh running `envsubst` over public/env-config.js against the API_BASE_URL
// environment variable (see deployment/docker-compose.yml's `frontend` service).
//
// Jest/jsdom never loads env-config.js, and `window._env_` is also absent under `npm start` -
// the localhost:8080 fallback here preserves this project's previous hardcoded local-dev/test
// behavior in both cases.
const DEFAULT_API_BASE_URL = 'http://localhost:8080';

// `npm start` (CRA dev server) and any non-Docker static host (e.g. `serve -s build`) serve the
// committed public/env-config.js template verbatim - only the Docker/nginx path
// (docker-entrypoint.d/40-env-config.sh, via envsubst) actually substitutes the placeholder
// before nginx starts. A value that still starts with '${' is therefore not a real override,
// just the uninterpolated template text, and must be treated as unset.
function isUnsubstitutedPlaceholder(value) {
  return typeof value === 'string' && value.startsWith('${');
}

export function getApiBaseUrl() {
  const configured = window._env_?.API_BASE_URL;
  if (!configured || isUnsubstitutedPlaceholder(configured)) {
    return DEFAULT_API_BASE_URL;
  }
  return configured;
}
