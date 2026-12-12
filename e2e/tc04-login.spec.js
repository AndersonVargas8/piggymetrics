import { test, expect, prepareExternalServices, systemReachable } from './support/fixtures.js';
import { VALID_PASSWORD, uniqueUsername } from './support/data.js';
import { PiggyMetricsApp } from './pages/PiggyMetricsApp.js';

// TC-04 · FR-04, FR-05 · Tabla de decisión
//
// | Regla | Usuario existe | Contraseña correcta | Resultado esperado            |
// |-------|----------------|---------------------|-------------------------------|
// | R1    | sí             | sí                  | entra a su cuenta             |
// | R2    | sí             | no                  | rechazo con mensaje, sin entrar |
// | R3    | no             | (cualquiera)        | rechazo con mensaje, sin entrar |
const CREDENTIALS_ERROR = 'Something went wrong. Please, check your credentials';

test.describe('TC-04 inicio de sesión', () => {
  let account;

  // Precondición: una cuenta registrada en esta ejecución.
  test.beforeAll(async ({ browser }) => {
    const page = await browser.newPage();
    if (!(await systemReachable(page.request))) {
      await page.close();
      test.skip(true, 'INCONCLUSO: el sistema no responde (¿contenedores levantados y gateway listo?)');
    }
    await prepareExternalServices(page);
    const app = new PiggyMetricsApp(page);
    await app.open();
    account = await app.createAccount('tc04');
    await page.close();
  });

  test('R1 usuario existente y contraseña correcta: entra', async ({ app }) => {
    await app.login(account.username, account.password);

    await app.expectGreetingFor(account.username);
    expect(app.dialogs).toEqual([]);
  });

  test('R2 usuario existente y contraseña incorrecta: rechazo', async ({ app }) => {
    await app.login(account.username, 'incorrecta');

    await expect.poll(() => app.dialogs).toContain(CREDENTIALS_ERROR);
    await app.expectLoginScreen();
  });

  test('R3 usuario inexistente: rechazo', async ({ app }) => {
    await app.login(uniqueUsername('nadie'), VALID_PASSWORD);

    await expect.poll(() => app.dialogs).toContain(CREDENTIALS_ERROR);
    await app.expectLoginScreen();
  });
});
