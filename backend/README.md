# AlMizan Accounting & Inventory Backend API

Node.js + TypeScript + Express + Prisma ORM backend matching `DatabaseSchema.txt` and `OperationsForSystem.txt`.

## Setup
1. Copy `.env.example` to `.env` and configure `DATABASE_URL` and `JWT_SECRET`.
2. Install dependencies: `npm install`
3. Generate Prisma Client & migrate: `npm run prisma:generate && npm run prisma:migrate`
4. Seed Chart of Accounts & initial data: `npm run prisma:seed`
5. Start development server: `npm run dev`
