import express, { Request, Response, NextFunction } from 'express';
import cors from 'cors';
import dotenv from 'dotenv';
import apiRouter from './routes/api';
import { resolveJwtSecret } from './middleware/auth';

dotenv.config();

// Fail closed in production if JWT_SECRET is missing or weak
resolveJwtSecret();

const app = express();
const PORT = Number(process.env.PORT || 3000);
const isProduction = process.env.NODE_ENV === 'production';

const allowedOrigins = (process.env.CORS_ORIGINS || '')
  .split(',')
  .map((o) => o.trim())
  .filter((o) => o.length > 0);

app.disable('x-powered-by');

app.use((_req, res, next) => {
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('X-Frame-Options', 'DENY');
  next();
});

app.use(
  cors({
    origin(origin, callback) {
      // Allow native mobile / non-browser requests with no Origin header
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
  })
);

app.use(express.json({ limit: '2mb' }));

app.use('/api', (_req, res, next) => {
  res.setHeader('Cache-Control', 'no-store');
  next();
});

app.get('/health', (_req, res) => {
  res.json({
    status: 'ok',
    service: 'AlMizan Accounting API',
    timestamp: new Date().toISOString(),
  });
});

app.use('/api/v1', apiRouter);

app.use((_req, res) => {
  res.status(404).json({ error: 'المسار المطلوب غير موجود' });
});

app.use((err: any, _req: Request, res: Response, _next: NextFunction) => {
  if (err && err.type === 'entity.too.large') {
    return res.status(413).json({ error: 'حجم البيانات المرسلة يتجاوز الحد المسموح به' });
  }
  if (err instanceof SyntaxError && (err as any).status === 400 && 'body' in err) {
    return res.status(400).json({ error: 'تنسيق JSON غير صالح' });
  }
  if (err && err.message === 'Origin not allowed by CORS') {
    return res.status(403).json({ error: 'مصدر الطلب غير مسموح به' });
  }
  return res.status(500).json({ error: 'حدث خطأ داخلي في الخادم' });
});

app.listen(PORT, () => {
  console.log(`AlMizan Accounting Backend API listening on port ${PORT}`);
});

