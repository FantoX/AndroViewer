// The page works without this file. It draws the falling characters behind the headline, as they are in the app,
// and says which version the download button gets.
const rain = document.querySelector('.rain'), ink = rain.getContext('2d');
const quiet = matchMedia('(prefers-reduced-motion: reduce)');
const SIGNS = '0123456789ABCDEF<>/\\|=+*:;$#', TAIL = 16, CELL = 20, LINE = 19;
const any = () => SIGNS[Math.random() * SIGNS.length | 0], pace = () => 0.25 + Math.random() * 0.6;
let rows = 0, heads = [], signs = [], shown = true, wait = 0;

function size() {
  const { clientWidth: w, clientHeight: h } = rain, dots = Math.min(2, devicePixelRatio || 1);
  rain.width = w * dots; rain.height = h * dots; ink.setTransform(dots, 0, 0, dots, 0, 0);
  ink.font = '14px "JetBrains Mono", monospace';
  rows = Math.ceil(h / LINE);
  heads = Array.from({ length: Math.ceil(w / CELL) }, () => ({ at: Math.random() * (rows + TAIL), pace: pace() }));
  signs = Array.from({ length: heads.length * rows }, any);
  draw();
}
function draw() {
  ink.clearRect(0, 0, rain.clientWidth, rain.clientHeight);
  heads.forEach((head, i) => {
    for (let k = 0; k < TAIL; k++) {
      const row = Math.floor(head.at) - k;
      if (row < 0 || row >= rows) continue;
      ink.fillStyle = `rgba(217, 219, 223, ${(k ? 0.13 * (TAIL - k) / TAIL : 0.26) * Math.min(1, row / 6)})`;
      ink.fillText(signs[i * rows + row], i * CELL + 4, (row + 1) * LINE);
    }
  });
}
function step(now) {
  if (!shown || quiet.matches) return;
  requestAnimationFrame(step);
  if (now - wait < 90) return;
  wait = now;
  for (const head of heads) { head.at += head.pace; if (head.at - TAIL > rows) { head.at = -Math.random() * TAIL; head.pace = pace(); } }
  for (let i = signs.length / 40; i > 0; i--) signs[Math.random() * signs.length | 0] = any();
  draw();
}
new ResizeObserver(size).observe(rain);
new IntersectionObserver(([entry]) => { const before = shown; shown = entry.isIntersecting; if (shown && !before) requestAnimationFrame(step); }).observe(rain);
requestAnimationFrame(step);

// The path lights up station by station once it can be seen.
new IntersectionObserver((entries, watch) => entries.forEach(entry => { if (entry.isIntersecting) { entry.target.classList.add('is-seen'); watch.disconnect(); } }), { threshold: 0.4 }).observe(document.querySelector('.lanes'));

fetch('https://api.github.com/repos/FantoX/AndroViewer/releases/latest').then(answer => answer.ok ? answer.json() : null).then(release => {
  const apk = release && release.assets.find(asset => asset.name === 'AndroViewer.apk');
  if (apk) document.querySelector('.release').textContent = `Version ${release.tag_name.replace(/^v/, '')}, ${Math.round(apk.size / 1e6)} MB, straight from GitHub.`;
}).catch(() => {});
