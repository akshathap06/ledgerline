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
  if (cls) line.className = cls;
  line.textContent = `${(S.now / 1000).toFixed(1).padStart(6)}s  ${msg}`;
  el.appendChild(line);
  while (el.childNodes.length > 200) el.removeChild(el.firstChild);
  el.scrollTop = el.scrollHeight;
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
      log(`${p.id} ${next.toLowerCase()}${p.failure ? ' (' + p.failure + ')' : ''}`, next === 'COMPLETED' ? 'ok' : next === 'MANUAL_REVIEW' ? 'bad' : 't');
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
      transition(p, compensate(p, e.code), `${p.id} ${before}: ${e.code} → compensating`, 'c');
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
    log(`worker crashed after ${p.id} ${before} step committed; new worker in 2.5s`, 'bad');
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

function setInv(id, ok, detail) {
  const el = $(id);
  el.classList.toggle('bad', !ok);
  el.querySelector('.dot').textContent = ok ? '✓' : '✗';
  if (detail !== undefined) el.querySelector('small').textContent = detail;
}

// ---------------------------------------------------------------- rendering

const canvas = $('lanes');
const ctx = canvas.getContext('2d');
const W = canvas.width, H = canvas.height;
const lanes = {};
FORWARD.forEach((s, i) => { lanes[s] = { x: 40 + i * 308, y: 40, w: 288, h: 280, label: s }; });
COMPENSATE.forEach((s, i) => { lanes[s] = { x: 40 + i * 385, y: 360, w: 365, h: 260, label: s.replace('_', ' ') }; });

function laneColor(s) {
  if (s === 'COMPLETED') return '#3ddc97';
  if (s === 'MANUAL_REVIEW') return '#ff5c7a';
  if (COMPENSATE.includes(s)) return '#ffb547';
  return '#5aa9ff';
}

function render() {
  ctx.clearRect(0, 0, W, H);
  const counts = {};
  for (const p of S.payments) counts[p.state] = (counts[p.state] || 0) + 1;
  ctx.font = '600 22px ui-monospace, Menlo, monospace';
  for (const [s, l] of Object.entries(lanes)) {
    ctx.strokeStyle = '#1e2533'; ctx.lineWidth = 2;
    ctx.fillStyle = '#0d1119';
    ctx.beginPath(); ctx.roundRect(l.x, l.y, l.w, l.h, 14); ctx.fill(); ctx.stroke();
    ctx.fillStyle = laneColor(s);
    ctx.fillText(l.label, l.x + 16, l.y + 34);
    ctx.fillStyle = '#7d8799';
    ctx.textAlign = 'right'; ctx.fillText(String(counts[s] || 0), l.x + l.w - 16, l.y + 34); ctx.textAlign = 'left';
  }
  ctx.fillStyle = '#33405a';
  for (let i = 0; i < FORWARD.length - 1; i++) {
    const a = lanes[FORWARD[i]];
    ctx.beginPath(); ctx.moveTo(a.x + a.w + 4, 180); ctx.lineTo(a.x + a.w + 16, 172); ctx.lineTo(a.x + a.w + 16, 188); ctx.fill();
  }

  const slots = {};
  for (const p of S.payments) {
    if (p.doneAt !== undefined && S.now - p.doneAt > 3000) continue;
    const l = lanes[p.state];
    const n = slots[p.state] = (slots[p.state] || 0) + 1;
    const cols = Math.floor((l.w - 30) / 26);
    const tx = l.x + 26 + ((n - 1) % cols) * 26;
    const ty = l.y + 66 + Math.floor((n - 1) / cols) * 26;
    if (p.x === null) { p.x = tx; p.y = ty; }
    p.x += (tx - p.x) * 0.25; p.y += (ty - p.y) * 0.25;
    const fade = p.doneAt !== undefined ? Math.max(0, 1 - (S.now - p.doneAt) / 3000) : 1;
    ctx.globalAlpha = fade;
    ctx.fillStyle = p.retrying ? '#ffb547' : p.sourceCcy === 'USD' ? '#5aa9ff' : '#b18cff';
    ctx.beginPath(); ctx.arc(p.x, p.y, 9, 0, Math.PI * 2); ctx.fill();
    if (p.sourceCcy !== p.targetCcy) { ctx.strokeStyle = '#d7dde8'; ctx.lineWidth = 2; ctx.stroke(); }
    ctx.globalAlpha = 1;
  }

  const inv = invariants();
  setInv('inv-balance', inv.balanced);
  setInv('inv-once', inv.doubled === 0, inv.doubled ? `${inv.doubled} step(s) applied more than once` : 'no payment captured or settled twice');
  setInv('inv-holds', inv.stranded === 0, inv.stranded ? `${inv.stranded} hold(s) reserving funds nobody will release` : 'finished payments reserve nothing');
  setInv('inv-wallets', inv.mismatched === 0, inv.mismatched ? `${inv.mismatched} settled wallet(s) off` : 'opening − sent + received, to the cent');

  const c = S.c;
  $('stats').innerHTML = [
    ['submitted', c.submitted], ['completed', c.completed], ['failed (refused or compensated)', c.failed],
    ['ledger calls', c.ledgerCalls], ['replies lost', c.lostReplies], ['idempotent replays', c.replays],
    ['worker crashes', c.crashes], ['retries', c.retries], ['compensations', c.compensations],
  ].map(([k, v]) => `<span>${k}<b>${v}</b></span>`).join('');

  const rows = [...S.accounts.values()].map((a) => {
    const held = activeHolds(a.id);
    const want = inv.expected.get(a.id);
    const state = a.kind !== 'wallet' ? '' : inv.busy.has(a.id) ? '<span style="color:#7d8799">in flight</span>'
      : want === a.posted ? '<span style="color:#3ddc97">✓</span>' : '<span style="color:#ff5c7a">✗ off</span>';
    return `<tr><td>${a.name}</td><td>${money(a.posted, a.ccy)}</td><td>${held ? money(held, a.ccy) : '–'}</td><td>${state}</td></tr>`;
  });
  $('wallets').innerHTML = '<tr><th>account</th><th>posted</th><th>held</th><th>check</th></tr>' + rows.join('');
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
  $('run').textContent = S.running ? '❚❚ Pause load' : '▶ Start load';
  $('lossy').classList.toggle('on', S.lossy);
  $('bug').classList.toggle('on', S.bug);
  $('bug').textContent = S.bug ? 'Idempotency keys BROKEN' : 'Break idempotency keys';
}

$('run').onclick = () => { S.running = !S.running; syncButtons(); };
$('lossy').onclick = () => { S.lossy = !S.lossy; log(S.lossy ? 'network now drops 25% of ledger replies after commit' : 'network healthy', 'c'); syncButtons(); };
$('crash').onclick = () => { S.crashNext = true; };
$('fx').onclick = () => { S.fxDownUntil = S.now + 5000; log('FX service down for 5s', 'c'); };
$('ledgerDown').onclick = () => { S.ledgerDownUntil = S.now + 4000; log('ledger unreachable for 4s', 'c'); };
$('bug').onclick = () => {
  S.bug = !S.bug;
  log(S.bug ? 'BUG ON: every retry now uses a fresh idempotency key' : 'keys fixed: payment id + step again', S.bug ? 'bad' : 'ok');
  syncButtons();
};
$('reset').onclick = () => { const run = S.running; reset(); S.running = run; syncButtons(); };

reset();
if (new URLSearchParams(location.search).has('autoplay')) { S.running = true; S.lossy = true; syncButtons(); }
requestAnimationFrame(frame);
