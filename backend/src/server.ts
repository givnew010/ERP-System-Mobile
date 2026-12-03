import dotenv from 'dotenv';
import { createApp } from './app';
import { resolveJwtSecret } from './middleware/auth';
import { prisma } from './services/accountingService';

dotenv.config();

// Fail closed in production if JWT_SECRET is missing or weak
resolveJwtSecret();

const app = createApp();
const PORT = Number(process.env.PORT || 3000);

const server = app.listen(PORT, () => {
  console.log(`AlMizan Accounting Backend API listening on port ${PORT}`);
});

server.requestTimeout = 30_000;
server.headersTimeout = 35_000;

async function shutdown(signal: string) {
  console.log(`[server] Received ${signal}, shutting down gracefully...`);
  server.close(async () => {
    await prisma.$disconnect().catch(() => {});
    process.exit(0);
  });
  setTimeout(() => {
    process.exit(1);
  }, 10_000).unref();
}

process.on('SIGINT', () => void shutdown('SIGINT'));
process.on('SIGTERM', () => void shutdown('SIGTERM'));
