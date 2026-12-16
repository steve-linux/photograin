// Rigenera Photograin-manuale.pdf da manuale.html con Playwright (Chromium).
// Uso, dalla radice del repository: node docs/manuale/genera-pdf.js
const path = require('path');
const { chromium } = require('playwright');
(async () => {
  const dir = __dirname;
  const browser = await chromium.launch();
  const page = await browser.newPage();
  await page.goto('file://' + path.join(dir, 'manuale.html'), { waitUntil: 'networkidle' });
  await page.pdf({
    path: path.join(dir, 'Photograin-manuale.pdf'), format: 'A4', printBackground: true, preferCSSPageSize: true,
    displayHeaderFooter: true, headerTemplate: '<div></div>',
    footerTemplate: '<div style="font-size:8px;width:100%;text-align:center;color:#888;font-family:sans-serif">Photograin · Manuale d\'uso · <span class="pageNumber"></span></div>',
  });
  await browser.close();
})();
