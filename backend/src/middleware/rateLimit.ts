import { Request, Response, NextFunction } from 'express';

interface RateLimitOptions {
  windowMs: number;
  max: number;
  keyPrefix: string;
  message: string;
}

interface BucketEntry {
  timestamps: number[];
}

const stores = new Map<string, Map<string, BucketEntry>>();

export function clearRateLimitStores() {
  for (const store of stores.values()) {
    store.clear();
  }
}

export function createRateLimiter(options: RateLimitOptions) {
  let store = stores.get(options.keyPrefix);
  if (!store) {
    store = new Map<string, BucketEntry>();
    stores.set(options.keyPrefix, store);
  }

  return (req: Request, res: Response, next: NextFunction) => {
    const now = Date.now();
    const cutoff = now - options.windowMs;
    const forwarded = req.headers['x-forwarded-for'];
    const clientIp =
      typeof forwarded === 'string' && forwarded.trim()
        ? forwarded.split(',')[0].trim()
        : req.ip || req.socket.remoteAddress || 'unknown';
    const userPart =
      req.auth?.id != null
        ? `u:${req.auth.id}`
        : typeof req.body?.username === 'string'
          ? `n:${req.body.username.trim().toLowerCase()}`
          : 'anon';
    const key = `${options.keyPrefix}:${clientIp}:${userPart}`;

    const entry = store!.get(key) ?? { timestamps: [] };
    entry.timestamps = entry.timestamps.filter((t) => t > cutoff);

    if (entry.timestamps.length >= options.max) {
      const oldest = entry.timestamps[0] ?? now;
      const retryAfterSec = Math.max(1, Math.ceil((oldest + options.windowMs - now) / 1000));
      res.setHeader('Retry-After', String(retryAfterSec));
      return res.status(429).json({
        error: options.message,
        code: 'RATE_LIMIT_EXCEEDED',
        retryAfterSeconds: retryAfterSec,
      });
    }

    entry.timestamps.push(now);
    store!.set(key, entry);

    // Occasional cleanup to prevent unbounded map growth
    if (store!.size > 5000) {
      for (const [k, v] of store!.entries()) {
        if (v.timestamps.every((t) => t <= cutoff)) {
          store!.delete(k);
        }
      }
    }

    return next();
  };
}

export const loginRateLimiter = createRateLimiter({
  windowMs: 60_000,
  max: Number(process.env.LOGIN_RATE_LIMIT_MAX || 12),
  keyPrefix: 'login',
  message: 'تم تجاوز الحد الأقصى لمحاولات تسجيل الدخول، يرجى المحاولة لاحقاً',
});

export const passwordChangeRateLimiter = createRateLimiter({
  windowMs: 60_000,
  max: Number(process.env.PASSWORD_RATE_LIMIT_MAX || 8),
  keyPrefix: 'pwd',
  message: 'تم تجاوز الحد الأقصى لمحاولات تغيير كلمة المرور، يرجى المحاولة لاحقاً',
});

export const apiRateLimiter = createRateLimiter({
  windowMs: 60_000,
  max: Number(process.env.API_RATE_LIMIT_MAX || 300),
  keyPrefix: 'api',
  message: 'تم إرسال عدد كبير من الطلبات، يرجى التمهل والمحاولة لاحقاً',
});
