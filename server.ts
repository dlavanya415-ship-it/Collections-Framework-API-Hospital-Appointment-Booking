import { execFile } from 'node:child_process';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { promisify } from 'node:util';
import express from 'express';
import { createServer as createViteServer } from 'vite';

const execFileAsync = promisify(execFile);

const PORT = 3000;
const ROOT_DIR = process.cwd();
const JAR_PATH = path.resolve(ROOT_DIR, 'target', 'hospital-booking-engine.jar');
const CONFIG_PATH = path.resolve(ROOT_DIR, 'config', 'booking-config.yml');

async function runJavaJar(args: string[], timeoutMs = 45000): Promise<{ stdout: string; stderr: string }> {
  return execFileAsync('java', ['-Xmx1024m', '-jar', JAR_PATH, ...args], {
    cwd: ROOT_DIR,
    timeout: timeoutMs,
    maxBuffer: 8 * 1024 * 1024,
  });
}

async function startServer() {
  const app = express();
  app.use(express.json({ limit: '1mb' }));

  app.get('/api/health', async (_req, res) => {
    try {
      await fs.access(JAR_PATH);
      res.json({ ok: true, jarReady: true });
    } catch {
      res.json({ ok: true, jarReady: false });
    }
  });

  app.get('/api/config', async (_req, res) => {
    try {
      const yamlContent = await fs.readFile(CONFIG_PATH, 'utf8');
      const { stdout } = await runJavaJar(['validate-config', '--config', CONFIG_PATH, '--json']);
      const validation = JSON.parse(stdout.trim());
      res.json({ yamlContent, validation });
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : 'Failed to load configuration';
      res.status(500).json({ error: message });
    }
  });

  app.post('/api/config/validate', async (req, res) => {
    const yamlContent = typeof req.body?.yamlContent === 'string' ? req.body.yamlContent : '';
    const tempFile = path.join(os.tmpdir(), `booking-config-check-${Date.now()}-${Math.random().toString(36).slice(2)}.yml`);
    try {
      await fs.writeFile(tempFile, yamlContent, 'utf8');
      try {
        const { stdout } = await runJavaJar(['validate-config', '--config', tempFile, '--json']);
        res.json(JSON.parse(stdout.trim()));
      } catch (execErr: unknown) {
        const stderrOrStdout =
          (execErr as { stdout?: string; stderr?: string })?.stdout?.trim() ||
          (execErr as { stderr?: string })?.stderr?.trim() ||
          '';
        try {
          res.json(JSON.parse(stderrOrStdout));
        } catch {
          res.json({ valid: false, errorCode: 'ERR_CONFIG_VALIDATION', field: 'yaml', message: stderrOrStdout || 'Invalid YAML' });
        }
      }
    } finally {
      await fs.unlink(tempFile).catch(() => {});
    }
  });

  app.get('/api/demo', async (_req, res) => {
    try {
      const { stdout } = await runJavaJar(['demo', '--config', CONFIG_PATH, '--json']);
      res.json(JSON.parse(stdout.trim()));
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : 'Failed to run Java demo';
      res.status(500).json({ error: message });
    }
  });

  app.get('/api/observability', async (_req, res) => {
    try {
      const [healthRun, analyticsRun] = await Promise.all([
        runJavaJar(['health', '--config', CONFIG_PATH, '--json']),
        runJavaJar(['analytics', '--config', CONFIG_PATH, '--json']),
      ]);
      res.json({
        health: JSON.parse(healthRun.stdout.trim()),
        analytics: JSON.parse(analyticsRun.stdout.trim()),
      });
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : 'Failed to load observability metrics';
      res.status(500).json({ error: message });
    }
  });

  app.post('/api/benchmark', async (req, res) => {
    const rawSize = Number(req.body?.size ?? 100000);
    const rawIterations = Number(req.body?.iterations ?? 10000);
    const size = Number.isFinite(rawSize) ? Math.min(250000, Math.max(100, Math.floor(rawSize))) : 100000;
    const iterations = Number.isFinite(rawIterations) ? Math.min(50000, Math.max(100, Math.floor(rawIterations))) : 10000;

    try {
      const { stdout } = await runJavaJar(
        ['benchmark', '--config', CONFIG_PATH, '--size', String(size), '--iterations', String(iterations), '--json'],
        60000
      );
      res.json(JSON.parse(stdout.trim()));
    } catch (err: unknown) {
      const message = err instanceof Error ? err.message : 'Benchmark execution failed';
      res.status(500).json({ error: message });
    }
  });

  app.post('/api/tests', async (_req, res) => {
    try {
      const { stdout, stderr } = await execFileAsync('mvn', ['-B', 'test'], {
        cwd: ROOT_DIR,
        timeout: 90000,
        maxBuffer: 8 * 1024 * 1024,
      });
      const combined = `${stdout}\n${stderr}`;
      const summaryMatch = combined.match(/Tests run:\s*(\d+),\s*Failures:\s*(\d+),\s*Errors:\s*(\d+),\s*Skipped:\s*(\d+)/g);
      const finalSummary = summaryMatch ? summaryMatch[summaryMatch.length - 1] : '';
      res.json({
        passed: !combined.includes('BUILD FAILURE'),
        summary: finalSummary || 'BUILD SUCCESS',
        output: stdout.trim(),
      });
    } catch (err: unknown) {
      const e = err as { stdout?: string; stderr?: string; message?: string };
      res.status(500).json({
        passed: false,
        summary: 'Test execution failed',
        output: e.stdout || e.stderr || e.message || 'Unknown error',
      });
    }
  });

  if (process.env.NODE_ENV !== 'production') {
    const vite = await createViteServer({
      server: { middlewareMode: true },
      appType: 'spa',
    });
    app.use(vite.middlewares);
  } else {
    app.use(express.static(path.resolve(ROOT_DIR, 'dist')));
    app.get('*', (_req, res) => {
      res.sendFile(path.resolve(ROOT_DIR, 'dist', 'index.html'));
    });
  }

  app.listen(PORT, '0.0.0.0', () => {
    console.log(`Meridian Clinical Booking Engine listening on http://0.0.0.0:${PORT}`);
  });
}

startServer();
