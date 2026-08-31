# Deployment — Oracle Cloud Infrastructure

The demonstration environment runs the full stack with Docker Compose on a single Oracle Cloud
instance. This is separate from the k3s path in [OPERATIONS.md](OPERATIONS.md), which is driven by
GitLab CI; the Oracle host is provisioned and updated by hand.

## Instance

| Property | Value |
|---|---|
| Region | `eu-madrid-1` (Spain Central) |
| Shape | `VM.Standard.A1.Flex` — Ampere **ARM64**, Always Free |
| Resources | 4 OCPU, 24 GB RAM, 97 GB boot volume |
| Image | Ubuntu 22.04 LTS |
| Private address | `10.0.0.47` in subnet `10.0.0.0/24` |
| SSH user | `ubuntu` |
| Application root | `/home/ubuntu/omni` |

The shape is ARM64, so every image in the stack must publish an `arm64` variant. All of them do:
`postgres:15-alpine`, `redis:7.2.14-alpine`, `apache/kafka:4.1.2`,
`quay.io/debezium/connect:3.5.2.Final`, `eclipse-temurin:21-*`, `node:22-alpine`, `caddy:2.8-alpine`,
`alpine:3.21`, `curlimages/curl:8.12.1`. Verify with `docker manifest inspect` before adding a new
image, because the whole allowance of the Always Free ARM tier is already used by this one instance
and a second A1 instance cannot be created alongside it.

## Network exposure

Only ports 80 and 443 are published to the internet. Everything else listens on loopback and is
reachable only through an SSH tunnel.

| Port | Service | Bound to |
|---|---|---|
| 80 | `web` — Caddy: plain-HTTP fallback, static client + `/api` proxy | `0.0.0.0` |
| 443 | `web` — Caddy: HTTPS static client + `/api` proxy | `0.0.0.0` |
| 8080 | `gateway` | `127.0.0.1` |
| 8081 | `app` — Core Backend | `127.0.0.1` |
| 8082 | `payment-service` | `127.0.0.1` |
| 8083 | `debezium-connect` | `127.0.0.1` |
| 55432 | `postgres` | `127.0.0.1` |

PostgreSQL is published on 55432 rather than 5432 only because the host already runs another
PostgreSQL on the default port; inside the Compose network the database is still `postgres:5432`.

### Two firewalls, not one

Traffic has to pass **both** an Oracle-side and an OS-side filter. The Oracle Console shows only
the first, which makes the second an easy thing to miss.

1. **Security List / NSG** — Console → Networking → Virtual cloud networks → VCN → Security →
   Security Lists. Add TCP ingress rules from `0.0.0.0/0` for destination ports 80 and 443.
2. **`iptables` on the instance** — not visible anywhere in the Console.

Ubuntu images on Oracle ship with a restrictive chain that ends in a catch-all `REJECT`. Rules
appended with `iptables -A` land *after* that REJECT and never match, which looks identical to a
correctly opened port until something actually tries to connect. Insert before the REJECT instead:

```bash
sudo iptables -I INPUT 5 -p tcp -m state --state NEW \
  -m multiport --dports 80,443 -j ACCEPT
```

Then persist, or the rule is lost on reboot:

```bash
sudo netfilter-persistent save
```

Dead rules are easy to spot — their packet counters never leave zero:

```bash
sudo iptables -L INPUT -n -v --line-numbers
```

Diagnosing which layer blocks a port, from outside the host:

| Symptom of `nc -vz <ip> <port>` | Cause |
|---|---|
| Hangs, then times out | Security List / NSG — the cloud layer drops silently |
| Immediate `No route to host` | `iptables` REJECT on the instance |
| Immediate `Connection refused` | Nothing listening, or Compose bound the port to loopback |

## Configuration

`/home/ubuntu/omni/.env` is not in Git and holds the deployment's secrets. It differs from a local
`.env` in these values:

```
COMPOSE_PROFILES=prod
VITE_API_BASE_URL=/api
WEB_BIND_ADDRESS=0.0.0.0
WEB_PORT=80
WEB_TLS_PORT=443
PUBLIC_HOSTNAME=omnibus.79.72.58.230.nip.io
GATEWAY_RATE_LIMIT_TRUSTED_PROXY_HOPS=1
CORS_ALLOWED_ORIGINS=http://localhost:*,https://*.vercel.app,http://79.72.58.230,https://omnibus.79.72.58.230.nip.io
POSTGRES_PORT=55432
SPRING_PROFILES_ACTIVE=demo
```

Four of these are load-bearing and worth understanding before changing them:

- **`CORS_ALLOWED_ORIGINS` must contain the public host.** Serving the client and the API from one
  origin removes the browser's cross-origin checks but not Spring's: the CORS filters validate the
  `Origin` header regardless and answer an unlisted origin with 403 before the handler runs.
  Browsers attach `Origin` to every non-GET request, same-origin ones included — so a missing entry
  shows up as working page loads with failing registration and login.
- **`GATEWAY_RATE_LIMIT_TRUSTED_PROXY_HOPS=1`** — behind Caddy every request otherwise appears to
  come from Caddy's container IP, and all clients would share one rate-limit bucket.
- **`PUBLIC_HOSTNAME` enables automatic HTTPS.** Caddy obtains and renews the Let's Encrypt
  certificate for this hostname and stores it in the persistent `caddy_data` volume. A bare IP
  cannot receive a publicly trusted certificate.
- **`WEB_BIND_ADDRESS=0.0.0.0`** — the only service that may leave loopback.

Secrets (`POSTGRES_PASSWORD`, `INTERNAL_SYSTEM_TOKEN`) and the JWT keypair under `.local/keys/` are
generated on the instance and are not shared with any developer machine.

## First-time provisioning

```bash
sudo install -m 0755 -d /etc/apt/keyrings
curl -fsSL https://download.docker.com/linux/ubuntu/gpg | sudo gpg --dearmor --yes -o /etc/apt/keyrings/docker.gpg
echo "deb [arch=arm64 signed-by=/etc/apt/keyrings/docker.gpg] https://download.docker.com/linux/ubuntu jammy stable" | sudo tee /etc/apt/sources.list.d/docker.list
sudo apt-get update && sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo usermod -aG docker ubuntu && sudo systemctl enable --now docker
```

Then generate the keypair and `.env` on the instance as described in the
[README](../README.md#option-a--docker-compose-recommended), set the values listed above, and start
the stack:

```bash
docker compose up --build -d
```

## Updating a running deployment

```bash
ssh -i ~/.ssh/oracle ubuntu@<public-ip> 'cd ~/omni && git pull && docker compose up --build -d'
```

Rebuilding only what changed is faster than the full stack — the Java images take several minutes
on 4 ARM cores:

```bash
docker compose up --build -d app gateway
```

## Known rough edges

**Demo seeding blocks CDC startup.** With `SPRING_PROFILES_ACTIVE=demo` the seeder holds long
transactions for roughly three minutes after the backend already reports healthy. Debezium's
`CREATE_REPLICATION_SLOT` waits for every in-flight transaction to drain, so the connector retries
during that window and `debezium-init` waits it out. This is expected on a first boot with an empty
volume; the connector reaches `RUNNING` on its own once seeding commits.

**HTTPS depends on the hostname, not the IP.** Reached by bare IP the host still answers over plain
HTTP, because no certificate authority will issue for an address. Set `PUBLIC_HOSTNAME` and Caddy
obtains a Let's Encrypt certificate for it automatically; the deployment uses
`omnibus.79.72.58.230.nip.io`, since nip.io resolves `<anything>.<ip>.nip.io` to that IP and costs
nothing. Whatever is set there must also appear in `CORS_ALLOWED_ORIGINS` with the `https://`
scheme, or Spring answers the client's requests with 403.

The plain-HTTP site on `:80` is kept deliberately as a fallback, so a failed issuance degrades to
the previous behaviour instead of taking the demonstration down. Certificates live in the
`caddy_data` volume rather than tmpfs: Let's Encrypt rate-limits duplicate issuance, and a restart
would otherwise re-request on every boot.

**No container memory limits.** The Core Backend's JVM runs with `MaxRAMPercentage=75` against the
host's full 24 GB and has been observed holding roughly 9.7 GB. It is not close to exhausting the
machine, but nothing protects the other containers from it.

**Shared database role.** Both services connect as `app`, which is a PostgreSQL superuser. The
schemas are separated but the privileges are not, so either service can read and write the other's
tables.
