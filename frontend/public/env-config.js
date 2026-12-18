// Uninterpolated template committed to the repo and shipped as-is inside the Docker image. At
// container *startup* (not build time - see docker-entrypoint.d/40-env-config.sh), `envsubst` rewrites this file
// in place, substituting the API_BASE_URL environment variable's real value for the one
// placeholder below (deliberately not spelled out literally here as dollar-brace text, since
// envsubst performs a plain, file-wide substitution - writing it again in this comment would
// get rewritten too, corrupting the comment on every container start). Loaded by index.html
// before the app bundle, so src/config/apiBaseUrl.js can read window._env_.API_BASE_URL at call
// time.
window._env_ = {
  API_BASE_URL: "${API_BASE_URL}",
};
