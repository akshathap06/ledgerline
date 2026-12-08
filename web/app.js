// Ledgerline chaos lab: a JavaScript port of the saga (PaymentSaga.java) and ledger rules
// (LedgerService.java) so the failure modes can be explored in a browser.
'use strict';

const $ = (id) => document.getElementById(id);
const CCY_SCALE = { USD: 2, EUR: 2 };
const RATE = { 'USD>EUR': 0.92, 'EUR>USD': 1.08 };
const HOLD_TTL = 20000, QUOTE_TTL = 4000, MAX_ATTEMPTS = 12, MAX_REQUOTES = 3;
const FORWARD = ['PENDING', 'HELD', 'QUOTED', 'CAPTURED', 'COMPLETED'];
const COMPENSATE = ['VOIDING', 'REVERSING', 'FAILED', 'MANUAL_REVIEW'];
const TERMINAL = new Set(['COMPLETED', 'FAILED', 'MANUAL_REVIEW']);

class Transient extends Error {}
class Permanent extends Error { constructor(code) { super(code); this.code = code; } }

let S; // whole simulation state

function money(minor, ccy) { return (minor / 10 ** CCY_SCALE[ccy]).toFixed(CCY_SCALE[ccy]) + ' ' + ccy; }
function uid() { return Math.random().toString(36).slice(2, 10); }

function reset() {
  const accounts = new Map();
  const add = (id, name, ccy, kind, posted) => accounts.set(id, { id, name, ccy, kind, posted, opening: posted });
  ['alice', 'bob', 'chen'].forEach((n) => add(n, n, 'USD', 'wallet', 100000));
  ['dana', 'eli', 'femi'].forEach((n) => add(n, n, 'EUR', 'wallet', 100000));
  add('clearing-USD', 'fx clearing USD', 'USD', 'asset', 0);
  add('clearing-EUR', 'fx clearing EUR', 'EUR', 'asset', 0);
  // Opening balances came from an inflow account; record it so the books start balanced.
  const journal = [];
  for (const a of accounts.values()) {
    if (a.kind === 'wallet') journal.push({ payment: null, step: 'funding', postings: [
      { acct: 'inflow-' + a.ccy, debit: true, minor: a.posted, ccy: a.ccy }, { acct: a.id, debit: false, minor: a.posted, ccy: a.ccy }] });
  }
  S = {
    now: 0, running: S ? S.running : false, accounts, holds: new Map(), keys: new Map(), journal, payments: [],
    workerDownUntil: 0, fxDownUntil: 0, ledgerDownUntil: 0, crashNext: false, lossy: false, bug: false,
    quotes: new Map(), nextSubmit: 0,
    c: { submitted: 0, completed: 0, failed: 0, ledgerCalls: 0, lostReplies: 0, replays: 0, crashes: 0, retries: 0, compensations: 0 },
  };
  $('log').innerHTML = '';
  syncButtons();
}

function log(msg, cls = '') {
  const el = $('log');
  const line = document.createElement('div');
  const t = document.createElement('time');
  t.textContent = (S.now / 1000).toFixed(1) + 's';
  const m = document.createElement('span');
  m.textContent = msg;
  if (cls) m.className = cls;
  line.append(t, m);
  el.prepend(line); // newest first
  while (el.childNodes.length > 200) el.removeChild(el.lastChild);
}

// ---------------------------------------------------------------- ledger (LedgerService rules)

function activeHolds(acct) {
  let t = 0;
  for (const h of S.holds.values()) if (h.acct === acct && h.status === 'PENDING' && S.now < h.expires) t += h.minor;
  return t;
}

function applyEntry(payment, step, legs) {
  for (const l of legs) {
    const a = S.accounts.get(l.acct);
    const normalDebit = a.kind === 'asset';
    a.posted += (l.debit === normalDebit) ? l.minor : -l.minor;
  }
  S.journal.push({ payment, step, postings: legs.map((l) => ({ ...l, ccy: S.accounts.get(l.acct).ccy })) });
}

/** One ledger call: unreachable, replayed by key, executed, and possibly its reply lost. */
function ledgerCall(key, fingerprint, fn) {
  if (S.now < S.ledgerDownUntil) throw new Transient('ledger unreachable');
  S.c.ledgerCalls++;
  let result;
  const prior = key && S.keys.get(key);
  if (prior) {
    if (prior.fp !== fingerprint) throw new Permanent('idempotency_conflict');
    S.c.replays++;
    result = prior.result;
  } else {
    result = fn();
    if (key) S.keys.set(key, { fp: fingerprint, result });
  }
  if (S.lossy && Math.random() < 0.25) {
    S.c.lostReplies++;
    throw new Transient('reply lost after commit');
  }
  return result;
}

const ledger = {
  placeHold(key, p) {
    return ledgerCall(key, `hold|${p.payer}|${p.source}`, () => {
      const a = S.accounts.get(p.payer);
      if (a.posted - activeHolds(a.id) < p.source) throw new Permanent('insufficient_funds');
      const id = 'h-' + uid();
      S.holds.set(id, { id, acct: a.id, minor: p.source, status: 'PENDING', expires: S.now + HOLD_TTL, payment: p.id });
      return id;
    });
  },
  capture(key, p, dest) {
    return ledgerCall(key, `capture|${p.hold}|${dest}`, () => {
      const h = S.holds.get(p.hold);
      if (h.status !== 'PENDING') throw new Permanent('hold_not_pending');
      if (S.now >= h.expires) throw new Permanent('hold_expired');
      h.status = 'CAPTURED';
      applyEntry(p.id, 'capture', [{ acct: h.acct, debit: true, minor: h.minor }, { acct: dest, debit: false, minor: h.minor }]);
    });
  },
  post(key, p, step, legs) {
    return ledgerCall(key, `${step}|${JSON.stringify(legs)}`, () => applyEntry(p.id, step, legs));
  },
  voidHold(p) {
    return ledgerCall(null, null, () => {
      const h = S.holds.get(p.hold);
      if (h.status === 'CAPTURED') throw new Permanent('hold_not_pending');
      h.status = 'VOIDED';
    });
  },
};

const fx = {
  create(p) {
    if (S.now < S.fxDownUntil) throw new Transient('fx unavailable');
    const id = 'q-' + uid();
    const target = Math.round(p.source * RATE[`${p.sourceCcy}>${p.targetCcy}`]);
    S.quotes.set(id, { id, target, expires: S.now + QUOTE_TTL });
    return S.quotes.get(id);
  },
  check(id) {
    if (S.now < S.fxDownUntil) throw new Transient('fx unavailable');
    const q = S.quotes.get(id);
    if (!q || S.now >= q.expires) return false;
    return true;
  },
};

// ---------------------------------------------------------------- saga (PaymentSaga rules)

/** The heart of it: a stable key per payment and step. Bug mode appends a random suffix. */
function key(p, step) { return `payment:${p.id}:${step}` + (S.bug ? ':' + uid() : ''); }

function step(p) {
  const cross = p.sourceCcy !== p.targetCcy;
  switch (p.state) {
    case 'PENDING': p.hold = ledger.placeHold(key(p, 'hold'), p); return 'HELD';
    case 'HELD':
      if (!cross) { p.target = p.source; return 'QUOTED'; }
      { const q = fx.create(p); p.quote = q.id; p.target = q.target; return 'QUOTED'; }
    case 'QUOTED':
      if (!cross) { ledger.capture(key(p, 'capture'), p, p.payee); return 'COMPLETED'; }
      if (!fx.check(p.quote)) {
        if (p.requotes >= MAX_REQUOTES) throw new Permanent('quote_expired');
        p.requotes++; return 'HELD';
      }
      ledger.capture(key(p, 'capture'), p, 'clearing-' + p.sourceCcy); return 'CAPTURED';
    case 'CAPTURED':
      ledger.post(key(p, 'settle'), p, 'settle', [
        { acct: 'clearing-' + p.targetCcy, debit: true, minor: p.target }, { acct: p.payee, debit: false, minor: p.target }]);
      return 'COMPLETED';
    case 'VOIDING':
      try { ledger.voidHold(p); } catch (e) {
        if (e instanceof Permanent && e.code === 'hold_not_pending' && cross) return 'REVERSING';
        throw e;
      }
      return 'FAILED';
    case 'REVERSING':
      ledger.post(key(p, 'reverse'), p, 'reverse', [
        { acct: 'clearing-' + p.sourceCcy, debit: true, minor: p.source }, { acct: p.payer, debit: false, minor: p.source }]);
      return 'FAILED';
  }
  throw new Error('terminal');
}

function compensate(p, code) {
  S.c.compensations++;
  if (p.state === 'PENDING') return 'FAILED';
  if (p.state === 'HELD' || p.state === 'QUOTED') return 'VOIDING';
  if (p.state === 'CAPTURED') return 'REVERSING';
  return 'MANUAL_REVIEW';
}

function transition(p, next, detail, cls) {
  if (detail) log(detail, cls);
  if (next !== p.state) {
    p.state = next; p.attempts = 0; p.nextAt = S.now; p.retrying = false;
    if (TERMINAL.has(next)) {
      p.doneAt = S.now;
      if (next === 'COMPLETED') S.c.completed++; else S.c.failed++;
      log(`Payment ${p.id.slice(1)} ${NAMES[next].toLowerCase()}${p.failure ? ': ' + p.failure.replace(/_/g, ' ') : ''}`, next === 'COMPLETED' ? 'ok' : next === 'MANUAL_REVIEW' ? 'bad' : 't');
    }
  }
}

function drive(p) {
  const before = p.state;
  const memory = { ...p }; // what a crash would lose: anything not yet persisted
  let next;
  try {
    next = step(p);
  } catch (e) {
    if (e instanceof Permanent) {
      p.failure = p.failure || e.code;
      transition(p, compensate(p, e.code), `Payment ${p.id.slice(1)} refused at ${NAMES[before].toLowerCase()} (${e.code.replace(/_/g, ' ')}), compensating`, 'c');
      return;
    }
    if (e instanceof Transient) {
      p.attempts++; S.c.retries++; p.retrying = true;
      if (p.attempts >= MAX_ATTEMPTS) { p.failure = p.failure || 'retries_exhausted'; transition(p, compensate(p), null); return; }
      p.nextAt = S.now + Math.random() * Math.min(1600, 120 * 2 ** p.attempts);
      return;
    }
    throw e;
  }
  if (S.crashNext) {
    // The step's ledger write committed, then the worker died before recording it.
    S.crashNext = false; S.c.crashes++;
    Object.assign(p, memory);
    S.workerDownUntil = S.now + 2500;
    log(`Worker crashed after payment ${p.id.slice(1)}'s ${NAMES[before].toLowerCase()} step committed; a new worker resumes in 2.5s`, 'bad');
    return;
  }
  transition(p, next, null);
}

function submit() {
  const wallets = [...S.accounts.values()].filter((a) => a.kind === 'wallet');
  const payer = wallets[Math.floor(Math.random() * wallets.length)];
  let payee;
  do { payee = wallets[Math.floor(Math.random() * wallets.length)]; } while (payee === payer);
  const source = 500 + Math.floor(Math.random() * 6000);
  const p = { id: 'p' + (++S.c.submitted), payer: payer.id, payee: payee.id, source, sourceCcy: payer.ccy, targetCcy: payee.ccy,
    state: 'PENDING', attempts: 0, requotes: 0, nextAt: S.now, x: null, y: null, born: S.now };
  S.payments.push(p);
}

// ---------------------------------------------------------------- invariants

function invariants() {
  const net = {};
  for (const e of S.journal) for (const l of e.postings) net[l.ccy] = (net[l.ccy] || 0) + (l.debit ? l.minor : -l.minor);
  const balanced = Object.values(net).every((v) => v === 0);

  const effects = new Map();
  for (const e of S.journal) if (e.payment) {
    const k = e.payment + ':' + e.step;
    effects.set(k, (effects.get(k) || 0) + 1);
  }
  const doubled = [...effects.values()].filter((n) => n > 1).length;

  const byId = new Map(S.payments.map((p) => [p.id, p]));
  let stranded = 0;
  for (const h of S.holds.values()) {
    if (h.status !== 'PENDING' || S.now >= h.expires) continue;
    const p = byId.get(h.payment);
    // A hold whose reply is still in flight (p.hold not yet known) is not stranded yet.
    if (!p || TERMINAL.has(p.state) || (p.hold && p.hold !== h.id)) stranded++;
  }

  const busy = new Set();
  const expected = new Map([...S.accounts.values()].filter((a) => a.kind === 'wallet').map((a) => [a.id, a.opening]));
  for (const p of S.payments) {
    if (!TERMINAL.has(p.state)) { busy.add(p.payer); busy.add(p.payee); continue; }
    if (p.state === 'COMPLETED') {
      expected.set(p.payer, expected.get(p.payer) - p.source);
      expected.set(p.payee, expected.get(p.payee) + p.target);
    }
  }
  let mismatched = 0;
  for (const [id, want] of expected) if (!busy.has(id) && S.accounts.get(id).posted !== want) mismatched++;
  return { balanced, doubled, stranded, mismatched, expected, busy };
}


// ---------------------------------------------------------------- rendering

const NAMES = {
  PENDING: 'Submitted', HELD: 'Funds held', QUOTED: 'Rate locked', CAPTURED: 'Captured', COMPLETED: 'Paid',
  VOIDING: 'Releasing hold', REVERSING: 'Refunding', FAILED: 'Declined', MANUAL_REVIEW: 'Needs review',
};
const C = { ink: '#15171a', graphite: '#5b6270', faint: '#a3a8b2', rule: '#dfe2e7', ok: '#0e7a4f', bad: '#c8372d',
  retry: '#b7791f', usd: '#2453c9', eur: '#7a3fb3', paper: '#ffffff' };
const FONT = '"Public Sans", system-ui, sans-serif';

const canvas = $('lanes');
const ctx = canvas.getContext('2d');
const W = canvas.width, H = canvas.height;
const TOP = 96, BOTTOM = 360;
// A transit-map rail: the happy path along the top, compensation along the bottom.
const STATIONS = {
  PENDING: { x: 70, y: TOP }, HELD: { x: 420, y: TOP }, QUOTED: { x: 750, y: TOP },
  CAPTURED: { x: 1080, y: TOP }, COMPLETED: { x: 1490, y: TOP },
  MANUAL_REVIEW: { x: 70, y: BOTTOM }, VOIDING: { x: 585, y: BOTTOM },
  REVERSING: { x: 1080, y: BOTTOM }, FAILED: { x: 1490, y: BOTTOM },
};

function line(x1, y1, x2, y2, color, width, dash) {
  ctx.strokeStyle = color; ctx.lineWidth = width; ctx.setLineDash(dash || []);
  ctx.beginPath(); ctx.moveTo(x1, y1); ctx.lineTo(x2, y2); ctx.stroke(); ctx.setLineDash([]);
}

function drawRail(counts) {
  const s = STATIONS;
  line(s.PENDING.x, TOP, s.COMPLETED.x, TOP, C.ink, 4);
  line(s.VOIDING.x, BOTTOM, s.FAILED.x, BOTTOM, C.faint, 3);
  // Branches into compensation, drawn as quiet dashed links.
  for (const [from, to] of [['HELD', 'VOIDING'], ['QUOTED', 'VOIDING'], ['CAPTURED', 'REVERSING'], ['PENDING', 'FAILED']]) {
    if (from === 'PENDING') continue;
    line(s[from].x, TOP + 14, s[to].x, BOTTOM - 14, C.faint, 2, [6, 7]);
  }
  for (const [state, p] of Object.entries(s)) {
    const top = p.y === TOP;
    const strong = state === 'COMPLETED' ? C.ok : state === 'MANUAL_REVIEW' ? C.bad : top ? C.ink : C.graphite;
    ctx.fillStyle = C.paper; ctx.strokeStyle = strong; ctx.lineWidth = 4;
    ctx.beginPath(); ctx.arc(p.x, p.y, 13, 0, Math.PI * 2); ctx.fill(); ctx.stroke();
    // Name and live count read as one label: above the line on top, below it on the bottom.
    const ly = top ? p.y - 36 : p.y + 56;
    const name = NAMES[state], count = String(counts[state] || 0);
    ctx.font = `600 30px ${FONT}`;
    const nw = ctx.measureText(name).width;
    ctx.font = `400 30px ${FONT}`;
    const cw = ctx.measureText(count).width;
    const align = state === 'PENDING' || state === 'MANUAL_REVIEW' ? 'left' : state === 'COMPLETED' || state === 'FAILED' ? 'right' : 'center';
    const total = nw + 12 + cw;
    let x0 = align === 'left' ? p.x - 13 : align === 'right' ? p.x + 13 - total : p.x - total / 2;
    ctx.textAlign = 'left';
    ctx.font = `600 30px ${FONT}`;
    ctx.fillStyle = state === 'MANUAL_REVIEW' && counts[state] ? C.bad : strong;
    ctx.fillText(name, x0, ly);
    ctx.font = `400 30px ${FONT}`;
    ctx.fillStyle = C.faint;
    ctx.fillText(count, x0 + nw + 12, ly);
  }
  ctx.textAlign = 'left';
}

function render() {
  ctx.clearRect(0, 0, W, H);
  const counts = {};
  for (const p of S.payments) counts[p.state] = (counts[p.state] || 0) + 1;
  drawRail(counts);

  const slots = {};
  for (const p of S.payments) {
    if (p.doneAt !== undefined && S.now - p.doneAt > 2500) continue;
    const st = STATIONS[p.state];
    const n = slots[p.state] = (slots[p.state] || 0) + 1;
    const cols = 10, gap = 25;
    const col = (n - 1) % cols, row = Math.floor((n - 1) / cols);
    if (row > 5) continue;
    // End stations stack inward so dots never run off the canvas.
    const edge = p.state === 'PENDING' || p.state === 'MANUAL_REVIEW' ? 1 : p.state === 'COMPLETED' || p.state === 'FAILED' ? -1 : 0;
    const tx = edge === 1 ? st.x - 4 + col * gap : edge === -1 ? st.x + 4 - col * gap : st.x + (col - (cols - 1) / 2) * gap;
    const ty = st.y === TOP ? st.y + 44 + row * gap : st.y - 44 - row * gap;
    if (p.x === null) { p.x = tx; p.y = ty; }
    p.x += (tx - p.x) * 0.22; p.y += (ty - p.y) * 0.22;
    ctx.globalAlpha = p.doneAt !== undefined ? Math.max(0, 1 - (S.now - p.doneAt) / 2500) : 1;
    const color = p.retrying ? C.retry : p.sourceCcy === 'USD' ? C.usd : C.eur;
    ctx.beginPath(); ctx.arc(p.x, p.y, 8, 0, Math.PI * 2);
    if (p.sourceCcy !== p.targetCcy && !p.retrying) {
      ctx.fillStyle = C.paper; ctx.fill(); ctx.strokeStyle = color; ctx.lineWidth = 3.5; ctx.stroke();
    } else {
      ctx.fillStyle = color; ctx.fill();
    }
    ctx.globalAlpha = 1;
  }

  const inv = invariants();
  setInv('inv-balance', inv.balanced);
  setInv('inv-once', inv.doubled === 0, inv.doubled ? `${inv.doubled} step${inv.doubled > 1 ? 's' : ''} applied twice` : 'No payment captured or settled twice');
  setInv('inv-holds', inv.stranded === 0, inv.stranded ? `${inv.stranded} hold${inv.stranded > 1 ? 's' : ''} reserving funds no one will release` : 'Finished payments reserve nothing');
  setInv('inv-wallets', inv.mismatched === 0, inv.mismatched ? `${inv.mismatched} settled wallet${inv.mismatched > 1 ? 's' : ''} off` : 'Opening − sent + received, to the cent');

  const c = S.c;
  $('stats').innerHTML = [
    ['Payments submitted', c.submitted], ['Paid', c.completed], ['Declined or refunded', c.failed],
    ['Ledger calls', c.ledgerCalls], ['Replies lost', c.lostReplies], ['Safely replayed', c.replays],
    ['Worker crashes', c.crashes], ['Retries', c.retries],
  ].map(([k, v]) => `<dt>${k}</dt><dd>${v.toLocaleString()}</dd>`).join('');

  const rows = [...S.accounts.values()].map((a) => {
    const held = activeHolds(a.id);
    const want = inv.expected.get(a.id);
    const sys = a.kind !== 'wallet';
    const check = sys ? '' : inv.busy.has(a.id) ? '<span class="busy">in flight</span>'
      : want === a.posted ? '<span class="ok">✓</span>' : '<span class="bad">off</span>';
    const name = sys ? a.name.replace('fx clearing', 'FX clearing') : a.name[0].toUpperCase() + a.name.slice(1);
    return `<tr><td class="${sys ? 'sys' : ''}">${name}</td><td>${money(a.posted, a.ccy)}</td><td>${held ? money(held, a.ccy) : '—'}</td><td>${check}</td></tr>`;
  });
  $('wallets').innerHTML = '<tr><th>Account</th><th>Balance</th><th>On hold</th><th>Matches</th></tr>' + rows.join('');
}

function setInv(id, ok, detail) {
  const el = $(id);
  el.classList.toggle('bad', !ok);
  el.querySelector('.mark').textContent = ok ? '✓' : '✗';
  if (detail !== undefined) el.querySelector('small').textContent = detail;
}

// ---------------------------------------------------------------- loop and controls

let last = performance.now();
function frame(t) {
  const dt = Math.min(100, t - last); last = t;
  S.now += dt;
  if (S.running && S.now >= S.nextSubmit) { submit(); S.nextSubmit = S.now + 140 + Math.random() * 120; }
  if (S.now >= S.workerDownUntil) {
    for (const p of S.payments) {
      if (TERMINAL.has(p.state) || p.nextAt > S.now) continue;
      drive(p);
      if (S.now < S.workerDownUntil) break;
    }
  }
  if (S.payments.length > 600) S.payments = S.payments.filter((p) => !TERMINAL.has(p.state) || S.now - p.doneAt < 3000 || S.payments.length < 400);
  render();
  requestAnimationFrame(frame);
}

function syncButtons() {
  $('run').textContent = S.running ? 'Pause payments' : 'Start payments';
  $('lossy').setAttribute('aria-pressed', String(S.lossy));
  $('bug').setAttribute('aria-pressed', String(S.bug));
  $('bug').textContent = S.bug ? 'Idempotency keys broken' : 'Break idempotency keys';
}

function flash(id, ms) {
  const el = $(id);
  el.classList.add('flash');
  setTimeout(() => el.classList.remove('flash'), ms);
}

$('run').onclick = () => { S.running = !S.running; syncButtons(); };
$('lossy').onclick = () => { S.lossy = !S.lossy; log(S.lossy ? 'Network now loses 25% of ledger replies after the write commits' : 'Network healthy again', 'c'); syncButtons(); };
$('crash').onclick = () => { S.crashNext = true; flash('crash', 2500); };
$('fx').onclick = () => { S.fxDownUntil = S.now + 5000; flash('fx', 5000); log('FX service down for 5s', 'c'); };
$('ledgerDown').onclick = () => { S.ledgerDownUntil = S.now + 4000; flash('ledgerDown', 4000); log('Ledger unreachable for 4s', 'c'); };
$('bug').onclick = () => {
  S.bug = !S.bug;
  log(S.bug ? 'Keys broken: every retry now sends a fresh idempotency key' : 'Keys fixed: payment id + step again', S.bug ? 'bad' : 'ok');
  syncButtons();
};
$('reset').onclick = () => { const run = S.running; reset(); S.running = run; syncButtons(); };

reset();
if (new URLSearchParams(location.search).has('autoplay')) { S.running = true; S.lossy = true; syncButtons(); }
requestAnimationFrame(frame);
