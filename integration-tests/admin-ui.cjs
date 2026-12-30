// Browser check of the Dataimport screen. Needs the demo running and Playwright installed:
//   npm install --no-save playwright && npx playwright install chromium
//   node integration-tests/admin-ui.cjs [full.png [delta.png [sales.png [other-core.png]]]]
const assert = require('node:assert');
const {spawn} = require('node:child_process');
const {chromium} = require('playwright');

(async () => {
  const base = `http://localhost:${process.env.SOLR_PORT || 8983}/solr`;
  const browser = await chromium.launch();
  const page = await browser.newPage({viewport: {width: 1280, height: 760}, deviceScaleFactor: 2});
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));

  const outcome = o => page.waitForSelector(`#dih-state[data-outcome=${o}]`);
  // Does something that starts an import, and waits for the end of that import.
  const ends = async (o, start) => {
    const old = await page.getAttribute('#dih-state', 'data-run');
    await start();
    await page.waitForFunction(([before, wanted]) => {
      const box = document.querySelector('#dih-state');
      return box.dataset.run !== before && box.dataset.outcome === wanted;
    }, [old, o]);
  };

  await page.goto(`${base}/#/shop/core-overview`);
  await page.click('#core-menu li.dataimport a');
  await page.waitForSelector('#dih-start:not([disabled])');

  assert.equal(await page.isChecked('#dih-clean'), false, 'Clean starts unchecked');
  await page.check('#dih-clean');
  await page.click('#dih-start');
  await page.waitForSelector('#dih-confirm', {state: 'visible'});
  await page.uncheck('#dih-clean');
  await page.waitForSelector('#dih-confirm', {state: 'hidden'});
  await page.fill('#dih-custom', 'clean=true');
  await page.click('#dih-start');
  await page.waitForSelector('#dih-confirm', {state: 'visible'});
  await page.fill('#dih-custom', '');
  await page.check('#dih-clean');
  await page.click('#dih-start');
  await ends('completed', () => page.click('#dih-confirm button'));
  assert.match(await page.textContent('#dih-state'), /Added\/Updated: 3 documents/);
  await page.waitForFunction(() => document.querySelector('#dih-xml').textContent.includes('<entity name="book"'));
  if (process.argv[2]) { await page.screenshot({path: process.argv[2]}); }

  // Debug shows documents and starts no import.
  const run = await page.getAttribute('#dih-state', 'data-run');
  await page.check('#dih-debug');
  await page.fill('#dih-rows', '1');
  await page.click('#dih-start');
  await page.waitForFunction(() => document.querySelector('#dih-debug-output').textContent.includes('BOOK_42'));
  assert.equal((await page.textContent('#dih-debug-output')).includes('BOOK_43'), false, 'Rows limits the preview');
  await page.click('#dih-refresh');
  await page.waitForSelector('#dih-start:not([disabled])');
  assert.equal(await page.getAttribute('#dih-state', 'data-run'), run);
  await page.uncheck('#dih-debug');
  await page.fill('#dih-rows', '');

  // A delta import starts with Clean unchecked and needs no confirmation.
  await page.selectOption('#dih-command', 'delta-import');
  assert.equal(await page.isChecked('#dih-clean'), false, 'Clean is unchecked for a delta');
  await ends('completed', () => page.click('#dih-start'));
  assert.match(await page.textContent('#dih-state'), /Added\/Updated: 0 documents/);
  assert.equal(await page.isVisible('#dih-raw pre'), false);
  await page.click('#dih-raw h2 a');
  assert.match(await page.textContent('#dih-raw pre'), /book\.cutoff/);
  assert.equal(await page.isVisible('#dih-rebuild'), false);
  if (process.argv[3]) { await page.screenshot({path: process.argv[3]}); }

  await page.click('#dih-config h2 a');
  await page.waitForSelector('#dih-xml', {state: 'hidden'});
  assert.match(await page.getAttribute('label:has(#dih-clean)', 'title'), /without a clean setting deletes them/);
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
  await outcome('running');
  await page.reload();
  await outcome('running');
  assert.equal(await page.isDisabled('#dih-start'), true, 'A second import cannot be started');
  await page.click('#dih-abort');
  await outcome('cancelled');
  assert.equal(await jenkinsEnd, 1);
  assert.match(said, /cancelled/);
  locked.kill();

  // The document is visible in Query without leaving the Admin UI.
  await page.click('#core-menu li.query a');
  await page.fill('#q', 'id:BOOK_42');
  await page.click('#form button[type=submit]');
  await page.waitForFunction(() => document.querySelector('#response').textContent.includes('Mira Holt'));

  // Each core lists the handlers in its own solrconfig.xml, and no others.
  const listed = async core => {
    await page.goto(`${base}/#/${core}/dataimport`);
    await page.waitForFunction(c => document.querySelector('#dih-handlers')?.getAttribute('aria-label').endsWith(` ${c}`) &&
      (document.querySelector('#dih-handlers a') || document.querySelector('#dih-none:not(.ng-hide)')), core);
    return page.locator('#dih-handlers a').allTextContents();
  };
  assert.deepEqual(await listed('shop_client'), []);
  assert.deepEqual(await listed('shop_verify'), ['/dataimport-books']);
  await outcome('none'); // the same name as in shop, but its own history
  assert.deepEqual(await listed('directory'), ['/people', '/regions']);
  await page.click('#dih-handlers a:text-is("/regions")');
  await page.waitForFunction(() => document.querySelector('#dih-xml')?.textContent.includes('<entity name="region"'));
  assert.equal(new URL(page.url()).hash, '#/directory/dataimport//regions');
  await ends('completed', () => page.click('#dih-start'));
  assert.match(await page.textContent('#dih-state'), /Added\/Updated: 2 documents/);
  if (process.argv[5]) { await page.screenshot({path: process.argv[5]}); }

  // Every handler starts its own import, and its address survives a reload.
  assert.deepEqual(await listed('shop'), ['/dataimport-books', '/dataimport-branches', '/dataimport-sales']);
  await page.click('#dih-handlers a:text-is("/dataimport-sales")');
  await page.waitForSelector('#dih-handlers .active a:text-is("/dataimport-sales")');
  await page.reload();
  await page.waitForSelector('#dih-handlers .active a:text-is("/dataimport-sales")');
  await page.waitForSelector('#dih-start:not([disabled])');
  await page.check('#dih-clean');
  await page.click('#dih-start');
  await ends('completed', () => page.click('#dih-confirm button'));
  assert.match(await page.textContent('#dih-state'), /Added\/Updated: 6 documents/);
  if (process.argv[4]) { await page.screenshot({path: process.argv[4]}); }

  // Without Auto-Refresh the screen asks only when told to, also after a reload.
  const seen = [];
  page.on('request', r => { if (r.url().includes('/dataimport')) { seen.push(r.url()); } });
  await page.uncheck('#dih-auto input');
  await page.reload();
  await outcome('completed');
  assert.equal(await page.isChecked('#dih-auto input'), false);
  await page.waitForTimeout(500);
  seen.length = 0;
  await page.waitForTimeout(6000);
  assert.deepEqual(seen, []);
  await page.check('#dih-auto input');

  // Leaving the screen stops its polling.
  await page.goto(`${base}/#/shop/dataimport`);
  await outcome('cancelled');
  await page.click('#core-menu li.query a');
  await page.waitForSelector('#q');
  seen.length = 0;
  await page.waitForTimeout(6000);
  assert.deepEqual(seen, []);

  assert.deepEqual(errors, []);
  await browser.close();
  console.log('Admin UI checks passed');
})().catch(e => { console.error(e); process.exit(1); });
