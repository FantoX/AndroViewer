// The demonstration on top of the page: a phone and a PC that share one state. It plays by itself until
// the visitor takes over. The gestures and what they turn into are those of the app.
const stage = document.querySelector('.stage');
const phoneGlass = stage.querySelector('.phone .glass'), pcGlass = stage.querySelector('.monitor .glass');
const did = stage.querySelector('.did'), does = stage.querySelector('.does');
const calm = matchMedia('(prefers-reduced-motion: reduce)');
const W = 960, H = 600, PW = 360, PH = 780;
const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
const make = (html) => { const t = document.createElement('template'); t.innerHTML = html.trim(); return t.content.firstChild; };
const inside = (x, y, r) => x >= r[0] && y >= r[1] && x < r[0] + r[2] && y < r[1] + r[3];

// ---- The PC's desktop, drawn on the PC and in the app ----

const NOTE_LINES = ['Things to do from the sofa', '', '- start the backup', '- send Asha the drawings', '- turn the music down', ''];
const desk = { x: 610, y: 420, note: { open: false, x: 230, y: 90, w: 470, h: 330, text: '' }, photo: { open: false, x: 420, y: 150, w: 420, h: 320 }, top: 'note', menu: null };
const icons = { note: [26, 26, 92, 92], photo: [26, 134, 92, 92] };
const deskHtml = `
  <div class="desk">
    <i class="hill"></i>
    <span class="icon" style="--x:26;--y:26"><svg viewBox="0 0 24 24"><path d="M6 3h9l4 4v14H6zM9 11h7M9 15h7"/></svg>Notes</span>
    <span class="icon" style="--x:26;--y:134"><svg viewBox="0 0 24 24"><path d="M4 5h16v14H4zM4 16l5-5 4 4 3-3 4 4"/></svg>Photos</span>
    <div class="win photo"><b>Photos<u></u></b><i class="view"></i></div>
    <div class="win note"><b>Notes<u></u></b><pre></pre></div>
    <div class="menu"><span>View</span><span>Refresh</span><span>New folder</span></div>
    <div class="bar"><s></s><em class="for-note"></em><em class="for-photo"></em><time>9:41</time></div>
    <svg class="arrow" viewBox="0 0 24 24"><path d="M5 2v17l4.4-4 2.7 6.2 3-1.3-2.7-6H18.500z"/></svg>
  </div>`;
const desks = [phoneGlass.querySelector('.picture'), pcGlass.querySelector('.own')].map(to => to.appendChild(make(deskHtml)));

function drawDesk() {
  for (const d of desks) {
    d.style.setProperty('--px', desk.x); d.style.setProperty('--py', desk.y);
    for (const name of ['note', 'photo']) {
      const w = desk[name], el = d.querySelector('.win.' + name);
      el.classList.toggle('is-open', w.open); el.style.zIndex = desk.top === name ? 2 : 1;
      el.style.setProperty('--x', w.x); el.style.setProperty('--y', w.y); el.style.setProperty('--w', w.w); el.style.setProperty('--h', w.h);
      d.querySelector('.for-' + name).classList.toggle('is-open', w.open);
    }
    d.querySelector('pre').textContent = NOTE_LINES.join('\n') + desk.note.text + '\u258f';
    const m = d.querySelector('.menu'); m.classList.toggle('is-open', !!desk.menu);
    if (desk.menu) { m.style.setProperty('--x', desk.menu[0]); m.style.setProperty('--y', desk.menu[1]); }
  }
}
const over = () => (desk.top === 'note' ? ['note', 'photo'] : ['photo', 'note']).find(n => desk[n].open && inside(desk.x, desk.y, [desk[n].x, desk[n].y, desk[n].w, desk[n].h]));
function pressDesk(twice) {
  desk.menu = null;
  const name = over();
  if (name) {
    const w = desk[name]; desk.top = name;
    if (inside(desk.x, desk.y, [w.x + w.w - 40, w.y, 40, 36])) w.open = false;
  } else if (twice) for (const n in icons) if (inside(desk.x, desk.y, icons[n])) { desk[n].open = true; desk.top = n; }
  drawDesk();
}
const pc = {
  move(dx, dy, how = 'slide') { desk.x = clamp(desk.x + dx, 0, W - 4); desk.y = clamp(desk.y + dy, 0, H - 4); drawDesk(); say(how, `pointer ${Math.round(desk.x)}, ${Math.round(desk.y)}`); },
  click() { pressDesk(false); say('tap', 'left click'); },
  double() { pressDesk(true); say('tap twice', 'double-click'); },
  right(how) { desk.menu = [Math.min(desk.x, W - 180), Math.min(desk.y, H - 200)]; drawDesk(); say(how, 'right click'); },
  type(c) { desk.note.text += c; drawDesk(); say('keyboard  ' + (c === ' ' ? 'space' : c), 'types  ' + (c === ' ' ? 'space' : c)); }
};

// ---- The phone's own screen, drawn on the phone and in the window of the other PC ----

const mails = ['Asha', 'Library', 'Train tickets', 'Meera', 'Bank', 'Cinema', 'Weather', 'Grandma', 'Garage', 'Asha', 'School', 'Post office', 'Water bill', 'Football'];
const home = { app: '', scroll: 0, text: '' };
const tiles = { mail: [36, 210, 128, 128], song: [196, 210, 128, 128], note: [36, 380, 128, 128], photo: [196, 380, 128, 128] };
const homeHtml = `
  <div class="home">
    <div class="tiles"><p>9:41</p>
      <span style="--x:36;--y:210"><svg viewBox="0 0 24 24"><path d="M3 6h18v12H3zM3 7l9 7 9-7"/></svg>Mail</span>
      <span style="--x:196;--y:210"><svg viewBox="0 0 24 24"><path d="M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0ZM20 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z"/></svg>Music</span>
      <span style="--x:36;--y:380"><svg viewBox="0 0 24 24"><path d="M6 3h9l4 4v14H6zM9 11h7M9 15h7"/></svg>Notes</span>
      <span style="--x:196;--y:380"><svg viewBox="0 0 24 24"><path d="M4 5h16v14H4zM4 16l5-5 4 4 3-3 4 4"/></svg>Photos</span></div>
    <div class="app mail"><b>Mail</b><ul>${mails.map((n, i) => `<li><i></i><strong>${n}</strong><span style="--w:${50 + i * 37 % 45}%"></span></li>`).join('')}</ul></div>
    <div class="app song"><b>Music</b><i class="view"></i><p>Evening walk</p></div>
    <div class="app note"><b>Notes</b><pre></pre></div>
    <div class="app photo"><b>Photos</b><i class="view"></i><i class="view two"></i></div>
    <i class="tab"></i>
  </div>`;
const homes = [phoneGlass.querySelector('.own'), pcGlass.querySelector('.remote')].map(to => to.appendChild(make(homeHtml)));
const mouse = { x: 700, y: 330 };
// Where the phone's picture is on the other PC. The style sheet uses the same numbers.
const FRAME = [368, 52, 224, 485];
const pcArrow = pcGlass.querySelector('.viewer .arrow');

function drawHome() {
  for (const h of homes) {
    h.dataset.app = home.app;
    h.querySelector('ul').style.setProperty('--scroll', home.scroll);
    h.querySelector('.note pre').textContent = home.text + '\u258f';
  }
  pcArrow.style.setProperty('--px', mouse.x); pcArrow.style.setProperty('--py', mouse.y);
}
const onPhone = () => [(mouse.x - FRAME[0]) / FRAME[2] * PW, (mouse.y - FRAME[1]) / FRAME[3] * PH];
function ring(x, y) {
  const r = make(`<i class="ring" style="left:${x / PW * 100}%;top:${y / PH * 100}%"></i>`);
  phoneGlass.querySelector('.own').append(r);
  setTimeout(() => r.remove(), 600);
}
const phone = {
  move(x, y) { mouse.x = clamp(x, 0, W - 4); mouse.y = clamp(y, 0, H - 4); drawHome(); },
  click() {
    const [x, y] = onPhone(); if (!inside(x, y, [0, 0, PW, PH])) return;
    ring(x, y);
    if (!home.app) for (const n in tiles) if (inside(x, y, tiles[n])) { home.app = n; home.scroll = 0; }
    drawHome(); say('left click', 'tap');
  },
  back() { home.app = ''; drawHome(); say('right click', 'Back'); },
  wheel(d) { if (home.app !== 'mail') return false; const to = clamp(home.scroll + d, 0, 520); if (to === home.scroll) return false; home.scroll = to; drawHome(); say('wheel', 'scroll'); return true; },
  type(c) { home.text += c; drawHome(); say('keyboard  ' + (c === ' ' ? 'space' : c), 'types  ' + (c === ' ' ? 'space' : c)); }
};

// ---- What goes over the wire ----

let lastDot = 0;
function say(from, to) {
  did.textContent = from; does.textContent = to;
  const now = performance.now();
  if (calm.matches || now - lastDot < 90) return;
  lastDot = now;
  const wire = stage.querySelector(way === 'pc' ? '.wire.to-pc' : '.wire.to-phone'), dot = document.createElement('i');
  wire.append(dot);
  const along = matchMedia('(max-width: 760px)').matches ? ['top', '100%'] : ['left', '100%'];
  dot.animate(way === 'pc' && along[0] === 'left' || way === 'phone' && along[0] === 'top' ? [{ [along[0]]: 0 }, { [along[0]]: along[1] }] : [{ [along[0]]: along[1] }, { [along[0]]: 0 }], { duration: 520, easing: 'cubic-bezier(.3,0,.6,1)' }).onfinish = () => dot.remove();
}

let way = 'pc', run = 0, taken = false, seen = false;
function turn(to) {
  way = to; stage.dataset.way = to;
  stage.querySelectorAll('.ways button').forEach(b => b.setAttribute('aria-pressed', b.dataset.way === to));
  did.textContent = does.textContent = '';
  if (to === 'pc') { desk.note.open = desk.photo.open = false; desk.note.text = ''; desk.note.x = 230; desk.note.y = 90; desk.menu = null; desk.x = 610; desk.y = 420; drawDesk(); }
  else { home.app = home.text = ''; home.scroll = 0; mouse.x = 700; mouse.y = 330; drawHome(); }
}

// ---- Playing by itself ----

class Stop extends Error {}
const frame = () => new Promise(requestAnimationFrame);
/** Waits, or calls step with 0 to 1 meanwhile. Stands still while the stage is out of sight. */
async function over_(ms, mine, step) {
  let gone = 0, last = performance.now();
  while (gone < ms) {
    const now = await frame(); if (mine !== run) throw new Stop();
    if (seen) gone += Math.min(50, now - last);
    last = now; if (step) step(Math.min(1, gone / ms));
  }
}
const ease = t => t < .5 ? 2 * t * t : 1 - 2 * (1 - t) * (1 - t);
const fingers = [...phoneGlass.querySelectorAll('.finger')];
function touch(x, y, n = 1) { fingers.forEach((f, i) => { f.classList.toggle('is-down', i < n); f.style.left = x + i * 9 + '%'; f.style.top = y - i * 6 + '%'; }); }
const lift = () => touch(50, 60, 0);

async function slideTo(x, y, mine) {
  const x0 = desk.x, y0 = desk.y, dx = x - x0, dy = y - y0, fx = 44 - dx / 40, fy = 56 - dy / 24; let at = 0;
  await over_(700, mine, t => { const e = ease(t); touch(fx + dx / 20 * e, fy + dy / 12 * e); pc.move(dx * (e - at), dy * (e - at)); at = e; });
  lift(); await over_(260, mine);
}
async function tap(mine, act, n = 1) { touch(46, 58, n); await over_(110, mine); lift(); act(); await over_(120, mine); }
async function playPc(mine) {
  await over_(700, mine);
  await slideTo(72, 70, mine);
  await tap(mine, () => pc.click()); await tap(mine, () => pc.double()); await over_(700, mine);
  await slideTo(420, 260, mine); await tap(mine, () => pc.click());
  for (const c of '- water the plants') { pc.type(c); await over_(85, mine); }
  await over_(500, mine);
  await slideTo(470, 108, mine);
  touch(46, 58); await over_(300, mine);                       // hold, then slide
  { const x0 = desk.x, n0 = desk.note.x; let at = 0; await over_(800, mine, t => { const e = ease(t); touch(46 + 9 * e, 58); pc.move(190 * (e - at), 50 * (e - at), 'hold and slide'); desk.note.x = n0 + desk.x - x0; desk.note.y = 90 + 50 * e; drawDesk(); at = e; }); }
  lift(); await over_(400, mine);
  await slideTo(250, 470, mine);
  await tap(mine, () => pc.right('tap with two fingers'), 2); await over_(1300, mine);
  await tap(mine, () => pc.click()); await over_(900, mine);
}
async function moveTo(px, py, mine, ms = 700) {               // to a place on the phone's screen
  const x0 = mouse.x, y0 = mouse.y, x = FRAME[0] + px / PW * FRAME[2], y = FRAME[1] + py / PH * FRAME[3];
  await over_(ms, mine, t => phone.move(x0 + (x - x0) * ease(t), y0 + (y - y0) * ease(t))); await over_(200, mine);
}
async function playPhone(mine) {
  await over_(900, mine);
  await moveTo(100, 270, mine); phone.click(); await over_(900, mine);
  await moveTo(190, 430, mine, 500);
  for (let i = 0; i < 26; i++) { phone.wheel(18); await over_(45, mine); }
  await over_(700, mine); phone.back(); await over_(900, mine);
  await moveTo(100, 440, mine); phone.click(); await over_(700, mine);
  for (const c of 'back at eight') { phone.type(c); await over_(95, mine); }
  await over_(900, mine); phone.back(); await over_(900, mine);
}
async function play(from) {
  const mine = ++run; taken = false; lift();
  try { for (let next = from; ; next = next === 'pc' ? 'phone' : 'pc') { if (way !== next) turn(next); await (next === 'pc' ? playPc : playPhone)(mine); } } catch (e) { if (!(e instanceof Stop)) throw e; }
}

// ---- The start, as the app shows it ----

async function boot() {
  const mine = ++run, out = phoneGlass.querySelector('.boot pre'), steps = [['Starting kernel....', 900], ['Loading modules....', 800], ['Connecting to UltraViewer server...', 700]];
  const bar = t => '[' + '\u2588'.repeat(Math.round(14 * t)) + '\u2591'.repeat(14 - Math.round(14 * t)) + ']' + String(Math.round(t * 100)).padStart(4) + '%';
  stage.classList.add('is-starting');
  let done = 'androviewer@FantoX:~$ ';
  try {
    await over_(700, mine, t => { out.textContent = done + './start'.slice(0, Math.round(t * 7)) + '\u2588'; });
    done += './start\n\n';
    for (const [text, ms] of steps) { await over_(ms, mine, t => { out.textContent = done + text + '\n' + bar(ease(t)); }); done += text + '\n' + bar(1) + '\n\n'; }
    out.textContent = done + 'Connected. \u2588';
    await over_(600, mine);
  } catch (e) { if (!(e instanceof Stop)) throw e; }
  stage.classList.remove('is-starting');
  if (mine === run) play('pc');
}

// ---- The visitor's own hands ----

let back;
const take = () => { if (!taken) { taken = true; run++; stage.classList.remove('is-starting'); lift(); } clearTimeout(back); if (!calm.matches) back = setTimeout(() => play(way), 7000); };
const surface = phoneGlass.querySelector('.touchpad');
let hold, down = null, lastTap = 0, last = null;
const spot = e => { const r = surface.getBoundingClientRect(); return [(e.clientX - r.left) / r.width * 100, (e.clientY - r.top) / r.height * 100, W / r.width]; };
surface.addEventListener('pointerdown', e => {
  if (e.button) return;
  take(); surface.setPointerCapture(e.pointerId);
  const [x, y] = spot(e); touch(x, y);
  down = { x: e.clientX, y: e.clientY, moved: false, held: false, again: performance.now() - lastTap < 350 }; last = e;
  hold = setTimeout(() => { if (down && !down.moved) { down.held = true; pc.right('hold'); } }, 450);
});
surface.addEventListener('pointermove', e => {
  // A mouse needs no button: moving it over the phone is the finger that slides.
  if (!down && e.pointerType !== 'mouse') return;
  if (!last) { last = e; return; }
  const [x, y, k] = spot(e), dx = (e.clientX - last.clientX) * k * 1.25, dy = (e.clientY - last.clientY) * k * 1.25;
  if (down && !down.moved && Math.hypot(e.clientX - down.x, e.clientY - down.y) < 7) return;
  if (!dx && !dy) return;
  take(); touch(x, y); last = e;
  if (down && !down.moved) { down.moved = true; clearTimeout(hold); if (down.held) desk.menu = null; if (down.held || down.again || e.pointerType === 'mouse') { const n = over(); if (n && desk.y < desk[n].y + 36) down.drags = n; } }
  const x0 = desk.x, y0 = desk.y;
  pc.move(dx, dy, down && down.drags ? 'hold and slide' : 'slide');
  if (down && down.drags) { const w = desk[down.drags]; desk.top = down.drags; w.x = clamp(w.x + desk.x - x0, -200, W - 80); w.y = clamp(w.y + desk.y - y0, 0, H - 80); drawDesk(); }
});
const up = e => { clearTimeout(hold); lift(); if (down && !down.moved && !down.held && e.type === 'pointerup') { const now = performance.now(); if (now - lastTap < 350) { pc.double(); lastTap = 0; } else { pc.click(); lastTap = now; } } down = null; if (e.pointerType !== 'mouse') last = null; };
surface.addEventListener('pointerup', up); surface.addEventListener('pointercancel', up);
surface.addEventListener('pointerleave', () => { if (!down) { last = null; lift(); } });
surface.addEventListener('contextmenu', e => { e.preventDefault(); if (e.pointerType === 'touch') return; take(); clearTimeout(hold); down = null; pc.right('hold'); });

const viewer = pcGlass.querySelector('.viewer');
const place = e => { const r = pcGlass.getBoundingClientRect(); phone.move((e.clientX - r.left) / r.width * W, (e.clientY - r.top) / r.height * H); };
viewer.addEventListener('pointermove', e => { take(); place(e); });
viewer.addEventListener('click', e => { take(); place(e); phone.click(); });
viewer.addEventListener('contextmenu', e => { e.preventDefault(); take(); place(e); phone.back(); });
viewer.addEventListener('wheel', e => { const [x, y] = onPhone(); if (inside(x, y, [0, 0, PW, PH]) && phone.wheel(Math.sign(e.deltaY) * 60)) { e.preventDefault(); take(); } }, { passive: false });

stage.querySelectorAll('.ways button').forEach(b => b.addEventListener('click', () => { stage.classList.remove('is-starting'); if (calm.matches) { run++; turn(b.dataset.way); } else { clearTimeout(back); turn(b.dataset.way); play(b.dataset.way); } }));
new IntersectionObserver(([e]) => { seen = e.isIntersecting; }, { threshold: 0.2 }).observe(stage);

turn('pc');
if (calm.matches) { stage.classList.remove('is-starting'); desk.note.open = true; desk.x = 420; desk.y = 260; drawDesk(); say('slide', 'pointer 420, 260'); } else boot();
