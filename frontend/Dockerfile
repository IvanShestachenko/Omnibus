# Production frontend: Vite builds static assets, Caddy serves them and fronts the API.
# Serving the client and proxying /api from one origin means the browser never issues a
# cross-origin request, so no Gateway CORS entry is needed for the deployment host.
FROM node:22-alpine AS build
WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci

COPY . .

# Baked into the bundle at build time, so it must be set before `npm run build`.
# A relative "/api" keeps the client on whatever origin served it.
ARG VITE_API_BASE_URL=/api
ENV VITE_API_BASE_URL=$VITE_API_BASE_URL
RUN npm run build

FROM caddy:2.8-alpine

COPY --from=build /app/dist /srv
COPY Caddyfile /etc/caddy/Caddyfile

EXPOSE 80

HEALTHCHECK --start-period=10s --interval=30s --timeout=3s --retries=3 \
    CMD ["wget", "--quiet", "--spider", "http://127.0.0.1:80/"]

STOPSIGNAL SIGTERM
