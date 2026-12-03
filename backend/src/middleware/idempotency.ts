import crypto from 'crypto';
import { Request, Response, NextFunction } from 'express';
import { prisma } from '../services/accountingService';

const IDEMPOTENCY_TTL_MS = 24 * 60 * 60 * 1000;

function computeRequestHash(req: Request): string {
  const payload = JSON.stringify({
    method: req.method,
    path: req.path,
    body: req.body ?? null,
  });
  return crypto.createHash('sha256').update(payload).digest('hex');
}

/**
 * Optional idempotency guard activated when client sends an `Idempotency-Key` header.
 * Requests without the header pass through unchanged for backward compatibility.
 */
export function idempotencyGuard() {
  return async (req: Request, res: Response, next: NextFunction) => {
    const rawKey = req.header('Idempotency-Key')?.trim();
    if (!rawKey) return next();

    if (rawKey.length < 8 || rawKey.length > 128) {
      return res.status(400).json({
        error: 'قيمة مفتاح Idempotency-Key يجب أن تكون بين 8 و 128 حرفاً',
        code: 'INVALID_IDEMPOTENCY_KEY',
      });
    }

    const userId = req.auth?.id;
    if (!userId) return next();

    const method = req.method.toUpperCase();
    const path = req.baseUrl + req.path;
    const requestHash = computeRequestHash(req);

    try {
      const existing = await prisma.idempotencyRecord.findUnique({
        where: {
          userId_method_path_idempotencyKey: {
            userId,
            method,
            path,
            idempotencyKey: rawKey,
          },
        },
      });

      if (existing && existing.expiresAt > new Date()) {
        if (existing.requestHash !== requestHash) {
          return res.status(409).json({
            error: 'مفتاح Idempotency-Key مستخدم مسبقاً مع بيانات طلب مختلفة',
            code: 'IDEMPOTENCY_CONFLICT',
          });
        }
        res.setHeader('X-Idempotent-Replayed', 'true');
        return res.status(existing.statusCode).json(existing.responseBody ?? { ok: true });
      }
    } catch {
      // Do not fail business operation if idempotency lookup encounters a transient error
      return next();
    }

    const originalJson = res.json.bind(res);
    let capturedBody: unknown = undefined;
    (res as any).json = (body: unknown) => {
      capturedBody = body;
      return originalJson(body);
    };

    res.on('finish', () => {
      if (res.statusCode >= 200 && res.statusCode < 300) {
        const expiresAt = new Date(Date.now() + IDEMPOTENCY_TTL_MS);
        prisma.idempotencyRecord
          .upsert({
            where: {
              userId_method_path_idempotencyKey: {
                userId,
                method,
                path,
                idempotencyKey: rawKey,
              },
            },
            update: {
              requestHash,
              statusCode: res.statusCode,
              responseBody: (capturedBody ?? null) as any,
              expiresAt,
            },
            create: {
              userId,
              method,
              path,
              idempotencyKey: rawKey,
              requestHash,
              statusCode: res.statusCode,
              responseBody: (capturedBody ?? null) as any,
              expiresAt,
            },
          })
          .catch(() => {});
      }
    });

    return next();
  };
}
