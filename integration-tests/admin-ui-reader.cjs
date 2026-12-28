// Browser check for a user who may only read. secured.py starts it.
const assert = require('node:assert');
const {chromium} = require('playwright');

(async () => {
  const base = `http://localhost:${process.env.SECURED_PORT || 8984}/solr`;
  const browser = await chromium.launch();
  const page = await browser.newPage();
  await page.goto(`${base}/#/`); // Solr sends this to its login page
  await page.waitForSelector('#username', {state: 'visible'});
  await page.fill('#username', 'reader');
  await page.fill('#password', 'SolrRocks');
  await page.click('#login button[type=submit]');
  await page.waitForFunction(() => !location.hash.includes('login'));
  await page.goto(`${base}/#/shop/dataimport`);
  await page.waitForSelector('#dih-start:not([disabled])');
  const outcome = await page.textContent('#dih-outcome');
  const answer = page.waitForResponse(r => r.request().method() === 'POST' &&
    (r.request().postData() || '').includes('full-import'));
  await page.click('#dih-start');
  assert.equal((await answer).status(), 403);
  assert.equal(await page.textContent('#dih-outcome').catch(() => outcome), outcome);
  await page.goto(`${base}/#/shop/dataimport`);
  await page.selectOption('#dih-handler', {label: '/dataimport-solr8'});
  await page.waitForSelector('#dih-fixed', {state: 'visible'});
  assert.match(await page.textContent('#dih-fixed'), /fix Clean to false/);
  assert.equal(await page.isDisabled('#dih-clean'), true);
  await browser.close();
  console.log('ok    reader: the screen cannot start an import');
  console.log('ok    the screen shows a fixed clean, for a handler with the class name from Solr 8');
})().catch(e => { console.error(e); process.exit(1); });
