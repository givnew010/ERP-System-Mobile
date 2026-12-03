import express from 'express';
import cors from 'cors';
import apiRouter from './routes/api';
import { prisma } from './services/accountingService';
import { expressErrorMiddleware, notFoundHandler } from './middleware/errorHandler';
import { buildOpenApiSpec, renderDocsHtml } from './docs/openapi';

export function createApp() {
  const app = express();
  const isProduction = process.env.NODE_ENV === 'production';

  const allowedOrigins = (process.env.CORS_ORIGINS || '')
    .split(',')
    .map((o) => o.trim())
    .filter((o) => o.length > 0);

  app.disable('x-powered-by');
  app.set('trust proxy', 1);

  // Baseline HTTP security headers
  app.use((_req, res, next) => {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('X-Frame-Options', 'DENY');
    res.setHeader('Referrer-Policy', 'no-referrer');
    next();
  });

  app.use(
    cors({
      origin(origin, callback) {
        // Native mobile / server-to-server requests send no Origin header
        if (!origin) return callback(null, true);
        if (!isProduction && allowedOrigins.length === 0) {
          return callback(null, true);
        }
        if (allowedOrigins.includes(origin)) {
          return callback(null, true);
        }
        return callback(new Error('Origin not allowed by CORS'));
      },
      credentials: false,
      methods: ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS'],
      allowedHeaders: ['Content-Type', 'Authorization', 'Idempotency-Key'],
    })
  );

  app.use(express.json({ limit: '2mb' }));

  // Lightweight structured request logging (never logs Authorization, passwords, or JWTs)
  if (process.env.NODE_ENV !== 'test') {
    app.use((req, res, next) => {
      const start = Date.now();
      res.on('finish', () => {
        const ms = Date.now() - start;
        console.log(`${req.method} ${req.originalUrl} -> ${res.statusCode} (${ms}ms)`);
      });
      next();
    });
  }

  app.use('/api', (_req, res, next) => {
    res.setHeader('Cache-Control', 'no-store');
    next();
  });

  const healthHandler = async (_req: express.Request, res: express.Response) => {
    let dbStatus = 'connected';
    let httpStatus = 200;
    try {
      await prisma.$queryRaw`SELECT 1`;
    } catch {
      dbStatus = 'disconnected';
      httpStatus = 503;
    }
    return res.status(httpStatus).json({
      ok: httpStatus === 200,
      status: httpStatus === 200 ? 'ok' : 'degraded',
      service: 'AlMizan Accounting API',
      version: '1.5.0',
      database: dbStatus,
      timestamp: new Date().toISOString(),
    });
  };

  app.get('/health', healthHandler);
  app.get('/api/v1/health', healthHandler);

  app.get('/api/v1/docs.json', (_req, res) => {
    res.json(buildOpenApiSpec('/api/v1'));
  });
  app.get('/api/v1/docs', (_req, res) => {
    res.setHeader('Content-Type', 'text/html; charset=utf-8');
    res.send(renderDocsHtml());
  });

  app.use('/api/v1', apiRouter);

  app.use(notFoundHandler);
  app.use(expressErrorMiddleware);

  return app;
}
