import bcrypt from 'bcryptjs';
import crypto from 'crypto';

export const BCRYPT_WORK_FACTOR = 12;

export function isBcryptHash(stored: string): boolean {
  return /^\$2[aby]\$\d{2}\$.{20,}$/.test(stored);
}

export function validateNewPassword(password: string): string | null {
  if (!password || password.trim().length === 0) {
    return 'كلمة المرور مطلوبة';
  }
  if (password.length < 6) {
    return 'يجب أن تكون كلمة المرور 6 أحرف على الأقل';
  }
  if (password.length > 128) {
    return 'كلمة المرور طويلة جداً';
  }
  return null;
}

export async function hashPassword(plain: string): Promise<string> {
  const salt = await bcrypt.genSalt(BCRYPT_WORK_FACTOR);
  return bcrypt.hash(plain, salt);
}

export interface PasswordVerifyOutcome {
  valid: boolean;
  needsRehash: boolean;
}

export async function verifyPasswordWithMigration(
  candidate: string,
  stored: string
): Promise<PasswordVerifyOutcome> {
  if (!candidate || !stored || stored === '!LOCKED!') {
    return { valid: false, needsRehash: false };
  }

  if (isBcryptHash(stored)) {
    const valid = await bcrypt.compare(candidate, stored);
    if (!valid) {
      return { valid: false, needsRehash: false };
    }
    const costMatch = /^\$2[aby]\$(\d{2})\$/.exec(stored);
    const rounds = costMatch ? Number(costMatch[1]) : BCRYPT_WORK_FACTOR;
    return { valid: true, needsRehash: rounds < BCRYPT_WORK_FACTOR };
  }

  // Controlled migration path for legacy plaintext records in existing databases
  const candidateBuf = Buffer.from(candidate, 'utf8');
  const storedBuf = Buffer.from(stored, 'utf8');
  if (candidateBuf.length !== storedBuf.length) {
    return { valid: false, needsRehash: false };
  }
  const legacyMatch = crypto.timingSafeEqual(candidateBuf, storedBuf);
  return { valid: legacyMatch, needsRehash: legacyMatch };
}
