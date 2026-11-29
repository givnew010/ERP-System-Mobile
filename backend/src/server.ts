import express from 'express';
import cors from 'cors';
import dotenv from 'dotenv';
import apiRouter from './routes/api';

dotenv.config();

const app = express();
const PORT = Number(process.env.PORT || 3000);

app.use(cors());
app.use(express.json({ limit: '5mb' }));

app.get('/health', (_req, res) => {
  res.json({ status: 'ok', service: 'AlMizan Accounting API', timestamp: new Date().toISOString() });
});

app.use('/api/v1', apiRouter);

app.listen(PORT, () => {
  console.log(`AlMizan Accounting Backend API listening on http://localhost:${PORT}/api/v1`);
});
