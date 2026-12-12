import { test as base, expect } from '@playwright/test';
import { PiggyMetricsApp } from '../pages/PiggyMetricsApp.js';

/**
 * Servicio externo de tasas de cambio.
 *
 * La interfaz pide las tasas a https://api.exchangeratesapi.io desde el navegador. Esa API hoy exige
 * una API key y responde 401; sin tasas la interfaz falla al abrir cualquier cuenta (hallazgo H-05).
 *
 *   RATES=stub (por defecto) — se sustituye la API con un doble de tasas fijas, para verificar el
 *                              resto del sistema de forma repetible.
 *   RATES=live               — se usa la API real; sirve para reproducir y documentar H-05.
 */
export const RATES_MODE = process.env.RATES === 'live' ? 'live' : 'stub';

// Respuesta en el formato de la API (base RUB): 1 USD = 80 RUB, 1 EUR = 100 RUB.
const FIXED_RATES = { base: 'RUB', date: '2026-01-15', rates: { USD: 0.0125, EUR: 0.01 } };

export async function prepareExternalServices(page) {
  if (RATES_MODE === 'stub') {
    await page.route('https://api.exchangeratesapi.io/**', (route) => route.fulfill({ json: FIXED_RATES }));
  }
}

/** true si el gateway responde; se usa para marcar los casos como INCONCLUSO en lugar de fallar. */
export async function systemReachable(request) {
  return request
    .get('/', { timeout: 10_000 })
    .then((response) => response.ok())
    .catch(() => false);
}

/**
 * Fixture `app`: abre la página inicial con un navegador limpio (sin sesión previa) y entrega el Page Object.
 *
 * Si el gateway no responde, el caso se omite como INCONCLUSO (sección 4.2) en lugar de fallar.
 * Al terminar adjunta como evidencia los mensajes del sistema (alert) y los errores de JavaScript.
 */
export const test = base.extend({
  app: async ({ page, request }, use, testInfo) => {
    const reachable = await systemReachable(request);
    testInfo.skip(!reachable,`INCONCLUSO: el sistema no responde en ${testInfo.project.use.baseURL}`);

    testInfo.annotations.push({
      type: 'tasas de cambio',
      description: RATES_MODE === 'stub' ? 'doble controlado (1 USD = 80 RUB, 1 EUR = 100 RUB)' : 'API externa real',
    });
    await prepareExternalServices(page);
    const app = new PiggyMetricsApp(page);
    await app.open();
    await use(app);

    const evidence = [
      ...app.dialogs.map((m) => `alert: ${m}`),
      ...app.pageErrors.map((m) => `error de JavaScript: ${m}`),
    ];
    if (evidence.length > 0) {
      await testInfo.attach('evidencia-mensajes-y-errores.txt', { body: evidence.join('\n'), contentType: 'text/plain' });
    }
  },
});

export { expect };
