import { expect, test, type Page } from '@playwright/test';

// Parity against the CMP webApp client (web origin) talking to
// the separate API server origin, as in production.
// Compose Canvas exposes an accessibility tree (roles/text)
// but semantics nodes report a 0x0 bounding box in this
// Compose version, and Playwright's element clicks land on
// those phantom boxes. Interactions therefore use absolute
// canvas coordinates derived from the fixed test viewport
// (1280x720) and the known layout offsets of WebStudioApp;
// assertions use attached text + the API as source of truth.

const TOKEN = 'parity-token';
const API_BASE = 'http://127.0.0.1:18080';

const demoProject = {
  id: 'demo',
  name: 'Parity Demo',
  account: 'riqueza_mental',
  cues: [
    {
      beatId: 'definicion',
      onScreen: 'narrative/definition-card',
      onText: 'EL 92',
      stack: [],
      startFrame: 0,
      endFrame: 59,
    },
    {
      beatId: 'porque',
      onScreen: 'text/keyword-pop',
      onText: 'NO ES CAPACIDAD',
      stack: [],
      startFrame: 60,
      endFrame: 119,
    },
  ],
};

async function seedToken(page: Page): Promise<void> {
  await page.addInitScript((token) => {
    window.localStorage.setItem('studio.token', token);
    document.cookie = `studio.token=${token}; path=/`;
  }, TOKEN);
}

async function seedProject(page: Page): Promise<void> {
  const res = await page.request.put(`${API_BASE}/api/projects/${demoProject.id}`, {
    headers: {
      'Content-Type': 'application/json',
      'X-Studio-Token': TOKEN,
    },
    data: demoProject,
  });
  expect(res.status()).toBe(200);
}

function byText(page: Page, text: string) {
  return page.getByText(text, { exact: false }).first();
}

test('boots the webApp shell', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByText('Video Studio').first()).toBeAttached();
  // No token seeded: the shell opens on the complete placeholder
  // UI (sample projects badged Ejemplo), never an empty error.
  await expect(page.getByText('Proyectos').first()).toBeAttached();
  await expect(page.getByText('Ejemplo').first()).toBeAttached({
    timeout: 15_000,
  });
});

test('seeded project is served by the API the shell uses', async ({ page }) => {
  await seedToken(page);
  await seedProject(page);
  await page.goto('/');

  // The project button renders from the API list. Clicking it
  // in Canvas is blocked by the semantics-geometry limitation
  // documented in odd/tasks/skiko-paragraph-fix.md, so this
  // batch asserts the load path at the API level the shell
  // consumes; interaction checks return with that fix.
  // The adaptive shell lands on Proyectos; once connected the
  // real project replaces the sample grid. Open the destination
  // either way so the assertion holds at any width.
  await page.getByText('Proyectos').first().click({ timeout: 3_000, force: true }).catch(() => {});
  await expect(byText(page, 'Parity Demo')).toBeAttached({ timeout: 15_000 });

  const res = await page.request.get(`${API_BASE}/api/projects/demo`, {
    headers: { 'X-Studio-Token': TOKEN },
  });
  expect(res.status()).toBe(200);
  const json = (await res.json()) as { name: string; cues: unknown[] };
  expect(json.name).toBe('Parity Demo');
  expect(json.cues).toHaveLength(2);
});
