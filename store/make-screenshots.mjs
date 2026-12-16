// Renders the App Store screenshots from store/app-store/screenshots.html with headless Chrome/Edge:
//   iPhone 6.9"  1320x2868 → store/app-store/screenshots/
//   iPad 13"     2064x2752 → store/app-store/screenshots-ipad/
//   and the same in Arabic → screenshots-ar/ and screenshots-ipad-ar/
//
//   node store/make-screenshots.mjs        (all four sets)
//   node store/make-screenshots.mjs ar     (only Arabic; "en" for only English)
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const root = dirname(fileURLToPath(import.meta.url));
const page = join(root, 'app-store', 'screenshots.html');

const chrome = [
  process.env.CHROME,
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
].find(p => p && existsSync(p));
if (!chrome) throw new Error('Chrome/Edge not found: set CHROME=/path/to/chrome');

const names = ['home', 'film', 'skip', 'series', 'live-tv', 'split-screen', 'downloads', 'account'];
const sets = [
  { dir: 'screenshots', query: '', size: '440,956', scale: 3 },               // 1320x2868
  { dir: 'screenshots-ipad', query: '&ipad=1', size: '1032,1376', scale: 2 }, // 2064x2752
  { dir: 'screenshots-ar', query: '&ar=1', size: '440,956', scale: 3, ar: true },
  { dir: 'screenshots-ipad-ar', query: '&ipad=1&ar=1', size: '1032,1376', scale: 2, ar: true },
];
const only = process.argv[2];
for (const set of sets.filter(s => !only || (only === 'ar') === !!s.ar)) {
  const out = join(root, 'app-store', set.dir);
  mkdirSync(out, { recursive: true });
  names.forEach((name, i) => {
    const file = join(out, `${String(i + 1).padStart(2, '0')}-${name}.png`);
    const url = `${pathToFileURL(page).href}?s=${i + 1}${set.query}`;
    execFileSync(chrome, [
      '--headless=new', '--disable-gpu', '--hide-scrollbars', '--allow-file-access-from-files',
      `--force-device-scale-factor=${set.scale}`, `--window-size=${set.size}`, '--virtual-time-budget=4000',
      `--screenshot=${file}`, url,
    ], { stdio: 'ignore' });
    console.log('wrote', file);
  });
}
