// Rigenera i PDF del manuale da manuale.html (italiano) e manual-en.html (inglese) con Playwright (Chromium).
// Uso, dalla radice del repository: node docs/manuale/genera-pdf.js
const path = require('path');
const { chromium } = require('playwright');
const manuals = [
  { html: 'manuale.html', pdf: 'Photograin-manuale.pdf', footer: 'Photograin · Manuale d\'uso' },
  { html: 'manual-en.html', pdf: 'Photograin-manual-en.pdf', footer: 'Photograin · User manual' },
];
(async () => {
  const dir = __dirname;
  const browser = await chromium.launch();
  for (const m of manuals) {
    const page = await browser.newPage();
    await page.goto('file://' + path.join(dir, m.html), { waitUntil: 'networkidle' });
    await page.pdf({
      path: path.join(dir, m.pdf), format: 'A4', printBackground: true, preferCSSPageSize: true,
      displayHeaderFooter: true, headerTemplate: '<div></div>',
      footerTemplate: '<div style="font-size:8px;width:100%;text-align:center;color:#888;font-family:sans-serif">' + m.footer + ' · <span class="pageNumber"></span></div>',
    });
    await page.close();
  }
  await browser.close();
})();
