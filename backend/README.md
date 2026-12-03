# AlMizan ERP — External Backend API (`/backend`)

Production-ready Node.js + TypeScript + Express + Prisma ORM + PostgreSQL REST API for **AlMizan Accounting & Inventory Mobile** (`/api/v1`).

---

## 1. Environment Configuration (`.env`)

Copy `.env.example` to `.env` inside `/backend`:

```bash
cp .env.example .env
```

Required variables:
- `PORT`: HTTP listen port (default `3000`). Put Nginx / Caddy TLS in front of this port in production.
- `NODE_ENV`: `production` or `development`.
- `DATABASE_URL`: PostgreSQL connection URL (e.g., `postgresql://USER:PASSWORD@localhost:5432/almizan_erp?schema=public`).
- `JWT_SECRET`: Strong random secret (`openssl rand -hex 32`). **Required in production** — the server refuses to start without a valid non-default secret in `NODE_ENV=production`.
- `CORS_ORIGINS`: Comma-separated allowed browser origins (optional; native Android apps do not send an `Origin` header).

> **Security Note:** Never commit `.env` or real secrets into version control.

---

## 2. Non-Destructive Database Migration & Seed

> **Mandatory Backup Rule:** Always take a PostgreSQL snapshot before running migrations on any existing database:
> ```bash
> pg_dump "$DATABASE_URL" -Fc -f "almizan_backup_$(date +%Y%m%d_%H%M%S).dump"
> ```

1. Install dependencies & generate Prisma Client:
   ```bash
   npm install
   npm run prisma:generate
   ```
2. Apply migrations non-destructively (safe for production):
   ```bash
   npx prisma migrate deploy
   ```
   *(For local development schema iteration only: `npm run prisma:migrate` — never run `prisma migrate reset` or `prisma db push --force-reset` against existing data.)*
3. Seed default accounts, fiscal year/periods, currencies, tax configs, branch/warehouse, and admin user (idempotent — safe on re-runs):
   ```bash
   npm run prisma:seed
   ```
4. Build & run:
   ```bash
   npm run build
   npm start
   ```

---

## 3. API Health, OpenAPI Docs & Hardening Features

- **Health Check:** `GET /health` and `GET /api/v1/health` (verifies database connectivity via `SELECT 1`; returns `200` when ready or `503` if DB is unreachable).
- **OpenAPI Specification:** `GET /api/v1/docs.json` and interactive HTML viewer at `GET /api/v1/docs`.
- **Auth & RBAC:** JWT (`Bearer`) with `jti` revocation (`POST /api/v1/auth/logout`), session rotation (`POST /api/v1/auth/refresh`), self-service password change (`POST /api/v1/auth/change-password` bumping `tokenVersion`), fine-grained `sectionRoute:action` permissions, and branch isolation (`403`).
- **Rate Limiting:** Sliding-window protection on `POST /api/v1/auth/login`, `POST /api/v1/auth/change-password`, and authenticated `/api/v1/*` routes (`429` + `Retry-After`).
- **Idempotency:** Optional `Idempotency-Key` header persisted in `idempotency_records` (`409` on payload mismatch, `X-Idempotent-Replayed: true` on safe replay).
- **Concurrency & Precision:** All monetary, quantity, tax, and exchange-rate fields stored as PostgreSQL `DECIMAL` (`Prisma.Decimal`) and posted atomically inside `prisma.$transaction` with conditional `status` claim (`409 Conflict` on concurrent double-posting).

---

## 4. Production HTTPS Reverse Proxy (Recommended)

Android **Release** builds reject plain `http://` external URLs (enforced by both `network_security_config.xml` and `AccountingRepository.validateAndNormalizeExternalUrl`). Terminate TLS using Caddy or Nginx:

### Caddy (`/etc/caddy/Caddyfile`)
```caddy
api.example.com {
    reverse_proxy 127.0.0.1:3000
}
```

### Nginx
```nginx
server {
    listen 443 ssl http2;
    server_name api.example.com;

    ssl_certificate     /etc/letsencrypt/live/api.example.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/api.example.com/privkey.pem;

    location / {
        proxy_pass http://127.0.0.1:3000;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
    }
}
```

---

## 5. Connecting from the Android App

- **Production / Physical Device:** `https://api.example.com/api/v1/`
- **Android Emulator (Debug APK only):** `http://10.0.2.2:3000/api/v1/`

---

## 6. Verification & Automated Tests

```bash
npm run build   # TypeScript type-check & compile
npm test        # Express/API integration & accounting logic test suite
```
