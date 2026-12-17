FROM node:20-alpine AS build
WORKDIR /app
COPY package.json package-lock.json* ./
RUN npm install --legacy-peer-deps
COPY . .
RUN npm run build

FROM nginx:1.27-alpine
# envsubst (used by docker-entrypoint.d/40-env-config.sh to rewrite env-config.js at container
# startup) already ships in this base image - no extra package needed.
COPY --from=build /app/build /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf
# A hook script, not a custom ENTRYPOINT: the stock image's own entrypoint runs every executable
# in /docker-entrypoint.d/ (in filename order) before execing nginx itself, so this still runs
# alongside the image's own built-in hooks instead of replacing them.
COPY docker-entrypoint.d/40-env-config.sh /docker-entrypoint.d/40-env-config.sh
RUN chmod +x /docker-entrypoint.d/40-env-config.sh
# Default preserves this project's previous hardcoded local-dev behavior when no override is
# given (e.g. plain `docker compose up` with no API_BASE_URL set).
ENV API_BASE_URL=http://localhost:8080
EXPOSE 80
