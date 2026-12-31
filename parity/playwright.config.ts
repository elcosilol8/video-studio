import { defineConfig } from '@playwright/test';

// The parity job starts the web client (port 18081) with API server (port 18080),
// token "parity-token") before invoking Playwright, so no
// webServer block lives here.
export default defineConfig({
  testDir: './tests',
  timeout: 60_000,
  workers: 1,
  reporter: [['list']],
  use: {
    baseURL: 'http://127.0.0.1:18081',
    viewport: { width: 1280, height: 720 },
    trace: 'retain-on-failure',
  },
  expect: {
    timeout: 15_000,
  },
});
