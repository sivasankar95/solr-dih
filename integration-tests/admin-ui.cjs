// Browser check of the Dataimport screen. Needs the demo running and Playwright installed:
//   npm install --no-save playwright && npx playwright install chromium
//   node integration-tests/admin-ui.cjs [full.png [delta.png [handlers.png]]]
const assert = require('node:assert');
const {spawn} = require('node:child_process');
const {chromium} = require('playwright');

(async () => {
  const base = `http://localhost:${process.env.SOLR_PORT || 8983}/solr`;
  const browser = await chromium.launch();
  const page = await browser.newPage({viewport: {width: 1280, height: 760}});
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));

  await page.goto(`${base}/#/shop/core-overview`);
  await page.click('#core-menu li.dataimport a');
  await page.waitForSelector('#dih-start:not([disabled])');

  assert.equal(await page.isChecked('#dih-clean'), false, 'Clean starts unchecked');
  await page.check('#dih-clean');
  await page.click('#dih-start');
  await page.waitForSelector('#dih-confirm', {state: 'visible'});
  const old = await page.textContent('#dataimport table').catch(() => '');
  await page.click('#dih-confirm button');
  await page.waitForFunction(before => {
    const o = document.querySelector('#dih-outcome');
    return o.textContent === 'completed' && document.querySelector('#dataimport table').textContent !== before;
  }, old);
  assert.match(await page.textContent('#dataimport'), /Added\/Updated: 3 documents/);
  if (process.argv[2]) { await page.screenshot({path: process.argv[2]}); }

  // A delta import starts with Clean unchecked and needs no confirmation.
  await page.selectOption('#dih-command', 'delta-import');
  assert.equal(await page.isChecked('#dih-clean'), false, 'Clean is unchecked for a delta');
  await page.click('#dih-start');
  await page.waitForFunction(() =>
    document.querySelector('#dih-outcome').textContent === 'completed' &&
    document.querySelector('#dataimport').textContent.includes('Added/Updated: 0 documents'));
  assert.match(await page.textContent('#dataimport'), /book\.cutoff/);
  assert.equal(await page.isVisible('#dih-rebuild'), false);
  if (process.argv[3]) { await page.screenshot({path: process.argv[3]}); }

  await page.click('#dih-config');
  await page.waitForFunction(() => document.querySelector('#dih-xml').textContent.includes('<entity name="book"'));
  await page.click('#dih-config');
  assert.match(await page.textContent('#dih-default'), /deletes the old documents first/);
  await page.click('#dih-reload');
  await page.waitForFunction(() => document.querySelector('#dih-problem').textContent.includes('Re-loaded'));

  // An import that Jenkins started appears here, and can be aborted here.
  const locked = spawn('docker', ['compose', '-f', `${__dirname}/../demo/compose.yaml`, 'exec', '-T', 'mysql', 'sh', '-c',
    'exec mysql -uroot -p"$MYSQL_ROOT_PASSWORD" shop -e "LOCK TABLES book WRITE; SELECT SLEEP(15)"']);
  await page.waitForTimeout(1500);
  const jenkins = spawn(`${__dirname}/../demo/jenkins/dih-import.sh`,
    ['poll', `${base}/shop/dataimport-books`, 'delta-import'], {env: {...process.env, POLL_SECONDS: '1'}});
  let said = '';
  jenkins.stderr.on('data', d => { said += d; });
  const jenkinsEnd = new Promise(done => jenkins.on('close', done));
  await page.waitForFunction(() => document.querySelector('#dih-outcome').textContent === 'running');
  await page.reload();
  await page.waitForFunction(() => document.querySelector('#dih-outcome')?.textContent === 'running');
  assert.equal(await page.isDisabled('#dih-start'), true, 'A second import cannot be started');
  await page.click('#dih-abort');
  await page.waitForFunction(() => document.querySelector('#dih-outcome').textContent === 'cancelled');
  assert.equal(await jenkinsEnd, 1);
  assert.match(said, /cancelled/);
  locked.kill();

  // The document is visible in Query without leaving the Admin UI.
  await page.click('#core-menu li.query a');
  await page.fill('#q', 'id:BOOK_42');
  await page.click('#form button[type=submit]');
  await page.waitForFunction(() => document.querySelector('#response').textContent.includes('Mira Holt'));

  // Every handler of the core is listed, and starts its own import.
  await page.goto(`${base}/#/shop/dataimport`);
  await page.waitForSelector('#dih-handlers a');
  assert.deepEqual(await page.locator('#dih-handlers a').allTextContents(),
    ['/dataimport-books', '/dataimport-branches', '/dataimport-sales']);
  await page.click('#dih-handlers a:text-is("/dataimport-sales")');
  await page.waitForSelector('#dih-handlers .active a:text-is("/dataimport-sales")');
  await page.reload();
  await page.waitForSelector('#dih-handlers .active a:text-is("/dataimport-sales")');
  await page.waitForSelector('#dih-start:not([disabled])');
  const earlier = await page.textContent('#dataimport table').catch(() => '');
  await page.check('#dih-clean');
  await page.click('#dih-start');
  await page.click('#dih-confirm button');
  await page.waitForFunction(before => document.querySelector('#dih-outcome')?.textContent === 'completed' &&
    document.querySelector('#dataimport').textContent.includes('Added/Updated: 6 documents') &&
    document.querySelector('#dataimport table').textContent !== before, earlier);
  if (process.argv[4]) { await page.screenshot({path: process.argv[4]}); }

  // The other core has the same handler but its own, empty, history.
  await page.goto(`${base}/#/shop_client/dataimport`);
  await page.waitForFunction(() => document.querySelector('#dih-outcome')?.textContent.includes('No import'));

  // Leaving the screen stops its polling.
  const seen = [];
  page.on('request', r => { if (r.url().includes('/dataimport')) { seen.push(r.url()); } });
  await page.goto(`${base}/#/shop/dataimport`);
  await page.waitForFunction(() => document.querySelector('#dih-outcome')?.textContent === 'cancelled');
  await page.click('#core-menu li.query a');
  await page.waitForSelector('#q');
  seen.length = 0;
  await page.waitForTimeout(6000);
  assert.deepEqual(seen, []);

  assert.deepEqual(errors, []);
  await browser.close();
  console.log('Admin UI checks passed');
})().catch(e => { console.error(e); process.exit(1); });
