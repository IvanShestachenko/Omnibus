# Operations Guide

This document is the source of truth for local runtime configuration and the GitLab/k3s
deployment. The application is a Spring Boot modular monolith with a separately built React
client and PostgreSQL 15.

## Required runtime configuration

The backend has no packaged database password or JWT signing key. Set:

- `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`;
- `JWT_PRIVATE_KEY` and `JWT_PUBLIC_KEY` as Spring resource locations such as
  `file:/absolute/path/jwt-private.pem`;
- optional `JWT_EXPIRATION`, in milliseconds; the default is 12 hours;
- optional `PORT`; local Maven defaults to `8081`, while the container defaults to `8080`.

Never use the test fixture keypair from `src/test/resources` outside automated tests. It is
publicly known and is not packaged in the runtime JAR.

## Local key generation

Generate an environment-specific RSA keypair outside tracked source directories:

```bash
mkdir -p .local/keys
openssl genpkey -algorithm RSA \
  -pkeyopt rsa_keygen_bits:3072 \
  -out .local/keys/jwt-private.pem
openssl pkey \
  -in .local/keys/jwt-private.pem \
  -pubout \
  -out .local/keys/jwt-public.pem
chmod 0600 .local/keys/jwt-private.pem
```

`.local/`, `.env`, and `.env.*` are ignored by Git.

## Docker Compose

Create an ignored `.env` file:

```dotenv
POSTGRES_DB=appdb
POSTGRES_USER=app
POSTGRES_PASSWORD=replace-with-a-random-local-password
JWT_PRIVATE_KEY_FILE=./.local/keys/jwt-private.pem
JWT_PUBLIC_KEY_FILE=./.local/keys/jwt-public.pem
```

Generate the database password with `openssl rand -base64 32`. Then validate and start:

```bash
docker compose config
docker compose up --build
```

The backend is available at `http://localhost:8080`; PostgreSQL binds only to
`127.0.0.1:5432`. Compose waits for PostgreSQL health before starting the backend. Both key
files are copied by a short-lived init service into a private named volume owned by the
non-root backend UID, then mounted read-only. This avoids the inconsistent `uid`/`gid` handling
of file-backed Compose secrets while keeping the source PEM files outside the image.

To load the large synthetic demonstration dataset, explicitly add this to `.env`:

```dotenv
SPRING_PROFILES_ACTIVE=demo
```

The default profile never executes `data.sql` and never runs `DatabaseSeeder`.

## Local Maven and frontend

With PostgreSQL already available:

```bash
export SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/appdb'
export SPRING_DATASOURCE_USERNAME='app'
export SPRING_DATASOURCE_PASSWORD='replace-with-the-same-password'
export JWT_PRIVATE_KEY="file:$PWD/.local/keys/jwt-private.pem"
export JWT_PUBLIC_KEY="file:$PWD/.local/keys/jwt-public.pem"
./mvnw spring-boot:run
```

Run the API Gateway in another terminal:

```bash
export JWT_PUBLIC_KEY="file:$PWD/.local/keys/jwt-public.pem"
export BACKEND_URI='http://localhost:8081'
./mvnw -f gateway/pom.xml spring-boot:run
```

The Gateway applies a fixed-window limit to every `/api/**` request except `OPTIONS` requests:
5,000 requests per client socket IP over five minutes by default. Configure it with
`GATEWAY_RATE_LIMIT_ENABLED`, `GATEWAY_RATE_LIMIT_REQUESTS_PER_WINDOW`,
`GATEWAY_RATE_LIMIT_WINDOW`, `GATEWAY_RATE_LIMIT_MAX_CLIENTS`, and
`GATEWAY_RATE_LIMIT_TRUSTED_PROXY_HOPS`. Allowed responses expose the limit, remaining quota, and
reset time. Requests above the quota return `429 Too Many Requests` with the same headers,
`Retry-After`, and the request trace ID.

This is deliberately a single-instance teaching implementation. Its state is reset when the
Gateway restarts, and each Gateway replica owns a separate quota. Keep one Gateway replica until
the state is moved to Redis. Local runs default to zero trusted proxy hops and therefore use the
direct socket address. The k3s Deployment sets one trusted hop for Traefik and uses the last
trusted `X-Forwarded-For` value. Do not increase this value unless another trusted proxy is added
in front of the Gateway.

The current teaching cluster treats workloads inside the cluster as trusted. A ClusterIP is not a
security boundary: until a NetworkPolicy is added, another pod can call the Gateway directly and
spoof `X-Forwarded-For`. A hardened deployment should allow Gateway ingress only from Traefik.

The Gateway handles CORS before rate-limit or authentication errors are returned. It accepts the
same `http://localhost:*` and `https://*.vercel.app` origin patterns as the backend and exposes
trace, rate-limit, and retry headers to browser clients.

The Gateway verifies JWT signatures without database access. The backend then performs one small
PostgreSQL existence-and-ban lookup for each valid JWT before creating its security context. This
keeps ban, unban, and account deletion consistent when backend replicas are added. A database
failure therefore fails closed for protected requests and also makes the backend unready. Do not
replace this check with per-pod authorization caches without shared invalidation.

The frontend requires Node.js `^20.19.0` or `>=22.12.0`:

```bash
cd frontend
npm ci
npm run lint
npm run audit:prod
npm run build
npm run dev
```

Production frontend builds require `VITE_API_BASE_URL`, including the `/api` suffix.
Configure it in the Vercel project's Production and Preview environments. The Vite build
intentionally fails when the value is absent, preventing a separately hosted client from
sending API calls to its own origin. Merge-request CI supplies
`https://ci-build.invalid/api` only for static build validation. If that artifact will be
deployed, override it with an unprotected, environment-scoped GitLab variable so source
branches can read the public, non-secret URL.

`audit:prod` fails on every unapproved high or critical production advisory. It contains one
exact exception for `GHSA-qwww-vcr4-c8h2`: that React Router advisory affects React Server
Components action handling, while this application is a client-only `BrowserRouter` SPA and does
not enable RSC or server/data-router actions. The exception is URL-specific, so other React Router
or transitive advisories still fail CI and it should be removed when an upstream fixed release is
available.

## GitLab CI/CD variables

Every non-main pipeline builds the API Gateway container without publishing it. The main-branch
pipeline builds and publishes separate backend and API Gateway images. The deploy job fails before
changing the cluster unless all of these variables are non-empty:

- `KUBE_CONFIG`: base64-encoded kubeconfig;
- `DB_USER`, `DB_PASSWORD`;
- `JWT_PRIVATE_KEY_B64`, `JWT_PUBLIC_KEY_B64`;
- `INGRESS_HOST`: DNS hostname already pointing at the ingress address;
- `TLS_CLUSTER_ISSUER`: installed cert-manager ClusterIssuer name.

The frontend build job accepts `VITE_API_BASE_URL`, the public Gateway URL including
`/api`; otherwise it uses the non-routable validation value described above.

Production deployment jobs share the `k3s-production` resource group and are therefore
serialized. Superseded pipelines are auto-cancelled while their jobs are still
interruptible; once a deployment starts it is deliberately non-interruptible, and the
newer deployment follows it.

Encode files without embedded newlines:

```bash
base64 < .local/keys/jwt-private.pem | tr -d '\n'
base64 < .local/keys/jwt-public.pem | tr -d '\n'
base64 < /path/to/kubeconfig | tr -d '\n'
```

Store credentials as masked/protected GitLab variables. The deployment renders only the
explicit placeholders in Secret, Deployment, and Ingress templates. Both application images are
pinned to `CI_COMMIT_SHA`; no `latest` image is applied to the cluster. Traefik publishes only
`/api` through the API Gateway. The backend remains reachable only through its ClusterIP Service,
and the Gateway receives only `public.pem`, never the JWT private key.

## Health, rollout, and rollback

- Liveness: `/actuator/health/liveness` for both applications.
- Backend readiness: `/actuator/health/readiness`; this includes PostgreSQL connectivity.
- Gateway readiness: `/actuator/health/readiness`; this checks the Gateway process. The deployment
  pipeline separately sends a public-route request through the Gateway before changing Ingress.
- The container image also defines a liveness `HEALTHCHECK`.

Useful diagnostics:

```bash
kubectl get pods -n omnibus
kubectl describe deployment/backend -n omnibus
kubectl describe deployment/api-gateway -n omnibus
kubectl logs deployment/backend -n omnibus
kubectl logs deployment/api-gateway -n omnibus
kubectl rollout status deployment/backend -n omnibus
kubectl rollout status deployment/api-gateway -n omnibus
```

Application rollback:

```bash
kubectl rollout undo deployment/backend -n omnibus
kubectl rollout undo deployment/api-gateway -n omnibus
kubectl rollout status deployment/backend -n omnibus
kubectl rollout status deployment/api-gateway -n omnibus
```

If the first Gateway release must be bypassed before it has usable revision history, temporarily
restore the previous direct-backend route:

```bash
kubectl patch ingress backend-ingress -n omnibus --type=json \
  -p='[{"op":"replace","path":"/spec/rules/0/http/paths/0/backend/service/name","value":"backend"}]'
```

This emergency path retains backend JWT authorization but loses Gateway rate limiting and trace
generation. Run the deployment pipeline again after fixing the Gateway so the normal route is
restored only after both application rollouts complete.

The Gateway has one steady-state replica. A rolling update preserves API availability but may
briefly run two pods with independent quotas, and replacement pods start with empty rate-limit
state. Do not roll out the Gateway during a rate-limit demonstration. Move the limiter to Redis
before making the Gateway permanently multi-replica.

Flyway migrations run during backend startup. Take a PostgreSQL backup before deploying schema
changes:

```bash
kubectl exec -n omnibus statefulset/postgres -- \
  sh -ec 'pg_dump -U "$POSTGRES_USER" "$POSTGRES_DB"' > omnibus-backup.sql
```

The supplied PostgreSQL StatefulSet uses a single `local-path` volume. It is suitable for the
documented single-node k3s deployment, but it is not a highly available database or a backup
strategy.

## Key rotation

Generate a new pair, update both GitLab variables, and deploy the backend and Gateway together. If
the deployment retries the same commit SHA, explicitly restart both applications after the Secret
has been updated because both processes load their keys only during startup:

```bash
kubectl rollout restart deployment/backend deployment/api-gateway -n omnibus
kubectl rollout status deployment/backend -n omnibus
kubectl rollout status deployment/api-gateway -n omnibus
```

They currently verify with one public key, so rotation invalidates existing sessions and users must
sign in again. Never copy the test fixture key into Compose, k3s, Railway, or another hosted
environment.
