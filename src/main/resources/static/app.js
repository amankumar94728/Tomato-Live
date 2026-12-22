const $ = (id) => document.getElementById(id);
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function api(method, path, token, body, headers = {}) {
  const res = await fetch(path, {
    method,
    headers: { ...(body ? { 'Content-Type': 'application/json' } : {}), ...(token ? { Authorization: `Bearer ${token}` } : {}), ...headers },
    body: body && JSON.stringify(body),
  });
  const data = await res.json().catch(() => null);
  if (!res.ok) throw Object.assign(new Error(data?.error?.message ?? `Request failed (${res.status})`), { status: res.status, code: data?.error?.code });
  return data;
}

function el(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children.filter((c) => c != null));
  return node;
}

// --- map --------------------------------------------------------------------

const map = L.map('map', { zoomControl: false }).setView([12.9716, 77.5946], 13);
L.control.zoom({ position: 'bottomright' }).addTo(map);
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '© OpenStreetMap contributors' }).addTo(map);
const deliveryLayer = L.layerGroup().addTo(map);
const opsLayer = L.layerGroup();

const svg = (body, size) => `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${body}</svg>`;
const ICONS = {
  house: '<path d="M4 11l8-7 8 7v9h-5v-6H9v6H4z"/>',
  pot: '<path d="M5 10h14v6a4 4 0 0 1-4 4H9a4 4 0 0 1-4-4zM2 12h3M19 12h3M4 7h16M10 4h4"/>',
  scooter: '<circle cx="6" cy="17" r="2.500"/><circle cx="18" cy="17" r="2.500"/><path d="M8.500 17H13l2.500-6H18M14 5h3l1.500 9.500M3.500 14c0-2.500 2-4 4-4H12"/>',
  card: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M3 10h18M7 15h3"/>',
};
document.querySelectorAll('[data-icon]').forEach((n) => { n.innerHTML = svg(ICONS[n.dataset.icon], 22); });

/** html must be a constant from this file. Anything from the server goes in the label, which is set as text. */
const icon = (kind, html = '') => L.divIcon({ className: '', html: `<div class="pin ${kind}">${html}</div>`, iconSize: [0, 0] });
const marker = (layer, p, ico, label) => L.marker([p.lat, p.lng], { icon: ico, alt: label })
  .bindTooltip(el('span', { textContent: label }), { direction: 'top', offset: [0, -20] }).addTo(layer);

/** Fits points into the part of the map the cards do not cover. */
function frame(points, maxZoom = 14) {
  const wide = innerWidth > 760, side = innerWidth > 1100;
  map.fitBounds(points.map((p) => [p.lat, p.lng]), { paddingTopLeft: [wide ? 450 : 50, 50], paddingBottomRight: [side ? 390 : 50, 60], maxZoom });
}

/** Slides a rider to a new position, except while the map itself is zooming. */
let zooming = false;
map.on('zoomstart', () => { zooming = true; document.querySelectorAll('.glide').forEach((n) => n.classList.remove('glide')); });
map.on('zoomend', () => { zooming = false; });
function glide(m, p) {
  if (!zooming) m.getElement()?.classList.add('glide');
  m.setLatLng([p.lat, p.lng]);
}

const metersBetween = (a, b) => map.distance([a.lat, a.lng], [b.lat, b.lng]);
function stepToward(a, b, meters) {
  const d = metersBetween(a, b);
  if (d <= meters) return { ...b };
  return { lat: a.lat + ((b.lat - a.lat) * meters) / d, lng: a.lng + ((b.lng - a.lng) * meters) / d };
}

// --- delivery demo ----------------------------------------------------------

const RIDER_NAMES = ['Asha', 'Ravi', 'Meena'];
const RIDER_SPEED = 70; // metres per second: sped up so the demo takes a minute, not twenty
let run = null; // everything about the current demo; replaced on each start

const STAGES = [['PLACED', 'Placed'], ['ACCEPTED', 'Cooking'], ['READY', 'Ready'], ['PICKED_UP', 'On the way'], ['DELIVERED', 'Delivered']];

async function start(auto) {
  $('auto').disabled = $('manual').disabled = true;
  $('start-note').textContent = 'Creating the customer, restaurant and riders…';
  try {
    // A random neighbourhood, so two people running the demo do not share riders.
    const near = { lat: 12.9716 + (Math.random() - 0.5) * 0.12, lng: 77.5946 + (Math.random() - 0.5) * 0.12 };
    const actors = await api('POST', '/api/eval/actors', null, { riders: 3, restaurants: 1, customers: 1, near, rider_capacity: 2 });
    const restaurant = actors.restaurants[0], customer = actors.customers[0];
    const riders = actors.riders.map((r, i) => {
      const angle = 1 + i * 2.1, km = 0.5 + i * 0.6;
      return { ...r, name: RIDER_NAMES[i], pos: { lat: near.lat + (km / 111) * Math.sin(angle), lng: near.lng + (km / 111) * Math.cos(angle) } };
    });
    const { menu } = await api('GET', `/api/restaurants/${restaurant.id}`);
    const order = await api('POST', '/api/orders', customer.token, {
      restaurant_id: restaurant.id, items: menu.slice(0, 2).map((m) => ({ menu_item_id: m.id, qty: 1 })), drop: { lat: customer.lat, lng: customer.lng },
    }, { 'Idempotency-Key': crypto.randomUUID() });

    run = { auto, restaurant, customer, riders, order, view: null, items: order.items.map((i) => i.name).join(', '), offer: null, busy: false, abort: new AbortController(), expired: 0 };
    drawRun();
    follow(run);
    tick(run);
  } catch (e) {
    $('start-note').textContent = e.status === 404 ? 'The demo needs test hooks. Start the server with EVAL_ENABLED=true.' : e.message;
    $('auto').disabled = $('manual').disabled = false;
  }
}

function drawRun() {
  const { restaurant, customer, riders } = run;
  deliveryLayer.clearLayers();
  run.route = L.polyline([[restaurant.lat, restaurant.lng], [customer.lat, customer.lng]], { color: '#c9311a', weight: 4, opacity: 0.9, dashArray: '1 9' }).addTo(deliveryLayer);
  marker(deliveryLayer, restaurant, icon('place', svg(ICONS.pot, 22)), 'Restaurant');
  marker(deliveryLayer, customer, icon('home', svg(ICONS.house, 22)), 'Customer');
  riders.forEach((r) => { r.marker = marker(deliveryLayer, r.pos, icon('rider', svg(ICONS.scooter, 18) + r.name), r.name); });
  frame([restaurant, customer, ...riders.map((r) => r.pos)]);
  $('start').hidden = true;
  $('live').hidden = false;
  $('activity').hidden = false;
  $('chat').replaceChildren();
  $('log').replaceChildren();
  $('live-note').textContent = '';
}

/** Reads the SSE stream with fetch, so the token stays in a header. Reconnects until the order is over. */
async function follow(r) {
  while (run === r && !['DELIVERED', 'CANCELLED'].includes(r.view?.status)) {
    try {
      const res = await fetch(`/api/orders/${r.order.id}/track`, { headers: { Authorization: `Bearer ${r.customer.token}` }, signal: r.abort.signal });
      if (!res.ok) throw new Error('stream refused');
      const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
      let buffer = '';
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        buffer += value;
        const events = buffer.split('\n\n');
        buffer = events.pop();
        for (const event of events) {
          const data = event.split('\n').filter((l) => l.startsWith('data:')).map((l) => l.slice(5)).join('\n');
          if (data && run === r) onTrack(r, JSON.parse(data), event.match(/^event:(.*)$/m)?.[1].trim());
        }
      }
    } catch {
      if (r.abort.signal.aborted) return;
    }
    await sleep(1000);
  }
}

const LOG = {
  PLACED: ['Order placed', 'Saved once, even if the request is repeated'],
  PAID: ['Payment confirmed', 'Webhook signature verified'],
  PAYMENT_FAILED: ['Payment failed'],
  ACCEPTED: ['Restaurant accepted'],
  READY: ['Food ready', 'Dispatch job queued'],
  OFFERED: ['Offer sent to the nearest free rider'],
  OFFER_EXPIRED: ['Offer timed out', 'Moving to the next rider'],
  OFFER_REJECTED: ['Rider declined', 'Moving to the next rider'],
  ASSIGNED: ['Rider assigned'],
  PICKED_UP: ['Picked up'],
  DELIVERED: ['Delivered', 'Rider is free again'],
  CANCELLED: ['Order cancelled'],
};

async function drawLog(r) {
  const { timeline } = await api('GET', `/api/orders/${r.order.id}`, r.customer.token);
  if (run !== r) return;
  $('log').replaceChildren(...timeline.map((t) => {
    const [title, note] = LOG[t.type] ?? [t.type];
    return el('li', { className: ['OFFER_EXPIRED', 'OFFER_REJECTED', 'PAYMENT_FAILED', 'CANCELLED'].includes(t.type) ? 'warn' : '' },
      el('b', { textContent: title }),
      el('time', { textContent: new Date(t.created_at).toLocaleTimeString([], { hour12: false }) }),
      t.detail || note ? el('span', { textContent: t.detail ?? note }) : null);
  }));
}

function onTrack(r, view, event) {
  r.view = view;
  if (event === 'status' || event === 'snapshot') drawLog(r).catch(() => {}); // the next status event redraws it
  const carrier = view.rider && r.riders.find((x) => x.id === view.rider.id);
  if (carrier && view.rider.lat != null) {
    glide(carrier.marker, view.rider); // drawn from the stream, not from local state
    const here = [view.rider.lat, view.rider.lng], home = [view.drop.lat, view.drop.lng];
    r.route.setLatLngs(view.status === 'READY' ? [here, [view.pickup.lat, view.pickup.lng], home] : [here, home]);
  }
  if (view.status === 'DELIVERED') r.route.remove();
  render();
}

/** Plays the three riders' phones: ping, look for offers, ride. */
async function tick(r) {
  for (let n = 0; run === r && r.view?.status !== 'DELIVERED' && r.view?.status !== 'CANCELLED'; n++) {
    try {
      const mine = r.view?.rider?.id;
      await Promise.all(r.riders.map(async (rider) => {
        const target = rider.id !== mine ? null : r.view.status === 'READY' ? r.restaurant : r.view.status === 'PICKED_UP' ? r.customer : null;
        if (target) rider.pos = stepToward(rider.pos, target, RIDER_SPEED);
        rider.arrived = target ? metersBetween(rider.pos, target) < 5 : false;
        if (target || n % 5 === 0) await api('POST', `/api/riders/${rider.id}/location`, rider.token, rider.pos);
      }));
      if (r.view?.status === 'READY' && !mine) {
        const lists = await Promise.all(r.riders.map((x) => api('GET', `/api/riders/${x.id}/offers`, x.token)));
        const i = lists.findIndex((l) => l.offers.some((o) => o.order_id === r.order.id));
        const found = i < 0 ? null : { ...lists[i].offers.find((o) => o.order_id === r.order.id), rider: r.riders[i], seen: r.offer?.seen ?? Date.now() };
        if (found?.offer_id !== r.offer?.offer_id) { if (found) found.seen = Date.now(); r.offer = found; }
      } else r.offer = null;
      if (run === r) render();
      if (r.auto && run === r) await autoplay(r);
    } catch (e) {
      if (run === r) $('live-note').textContent = e.message;
    }
    await sleep(1000);
  }
  if (run === r) { r.offer = null; render(); }
}

async function autoplay(r) {
  const next = actions(r).find((a) => a.primary);
  if (!next || r.busy) return;
  if (r.lastAuto === next.key) return;
  await sleep(1400);
  if (run !== r) return;
  r.lastAuto = next.key;
  await act(r, next);
}

const move = (r, who, status) => () => api('POST', `/api/orders/${r.order.id}/status`, who.token, { status });

/** The legal next steps, each belonging to one role. */
function actions(r) {
  const v = r.view;
  if (!v) return [];
  if (v.status === 'PLACED' && v.payment_status !== 'PAID') return [{ key: 'pay', role: 'customer', label: 'Pay', primary: true, do: () => api('POST', `/api/payments/mock/${r.order.id}/pay`, r.customer.token) }];
  if (v.status === 'PLACED') return [{ key: 'accept', role: 'restaurant', label: 'Accept order', primary: true, do: move(r, r.restaurant, 'ACCEPTED') }];
  if (v.status === 'ACCEPTED') return [{ key: 'ready', role: 'restaurant', label: 'Food is ready', primary: true, do: move(r, r.restaurant, 'READY') }];
  if (v.status === 'READY' && !v.rider && r.offer) {
    const { rider, offer_id: id } = r.offer, base = `/api/riders/${rider.id}/offers/${id}`;
    return [
      { key: `take-${id}`, role: 'rider', label: 'Accept', primary: true, do: () => api('POST', `${base}/accept`, rider.token) },
      { key: `pass-${id}`, role: 'rider', label: 'Decline', do: () => api('POST', `${base}/reject`, rider.token) },
    ];
  }
  const rider = v.rider && r.riders.find((x) => x.id === v.rider.id);
  if (rider?.arrived && v.status === 'READY') return [{ key: 'pickup', role: 'rider', label: 'Pick up', primary: true, do: move(r, rider, 'PICKED_UP') }];
  if (rider?.arrived && v.status === 'PICKED_UP') return [{ key: 'deliver', role: 'rider', label: 'Deliver', primary: true, do: move(r, rider, 'DELIVERED') }];
  return [];
}

async function act(r, action) {
  r.busy = true;
  $('live-note').textContent = '';
  render();
  try {
    await action.do();
    if (action.role === 'rider') { r.offer = null; r.riders.forEach((x) => { x.arrived = false; }); }
  } catch (e) {
    $('live-note').textContent = e.message;
  }
  r.busy = false;
  if (run === r) render();
}

function headline(r) {
  const v = r.view, name = v.rider?.name;
  if (v.status === 'PLACED') return v.payment_status === 'PAID' ? 'Paid. Waiting for the restaurant to accept.' : 'Order placed. Waiting for payment.';
  if (v.status === 'ACCEPTED') return 'The kitchen is preparing the food.';
  if (v.status === 'READY') return name ? `${name} is heading to the restaurant.` : r.offer ? `Food is ready. Asking ${r.offer.rider.name}, ${r.offer.distance_meters} m away.` : 'Food is ready. Finding the nearest rider.';
  if (v.status === 'PICKED_UP') return `${name} is on the way to the customer.`;
  return v.status === 'DELIVERED' ? 'Order complete.' : 'The order was cancelled.';
}

function render() {
  const r = run;
  if (!r?.view) return;
  const v = r.view, at = STAGES.findIndex(([s]) => s === v.status);
  $('eta').textContent = v.status === 'DELIVERED' ? 'Delivered' : v.status === 'CANCELLED' ? 'Cancelled' : v.eta_seconds < 60 ? 'Under 1 min' : `${v.eta_minutes} min`;
  $('headline').textContent = headline(r);
  $('order-line').textContent = `Order ${r.order.id.slice(0, 8)}, ₹${Number(r.order.total)}`;
  $('again').className = v.status === 'DELIVERED' ? 'wide primary first' : 'wide';
  $('stages').replaceChildren(...STAGES.map(([, label], i) => {
    const now = i === at && v.status !== 'DELIVERED';
    const li = el('li', { className: now ? 'now' : i <= at ? 'done' : '', textContent: label });
    if (now) li.setAttribute('aria-current', 'step');
    return li;
  }));

  const available = r.auto ? [] : actions(r);
  const rider = r.offer?.rider ?? r.riders.find((x) => x.id === v.rider?.id);
  const left = r.offer ? Math.max(0, Math.round((new Date(r.offer.expires_at) - Date.now()) / 1000)) : 0;
  const roles = [
    ['customer', 'house', 'Customer', v.payment_status === 'PAID' ? r.items : `${r.items}. Not paid yet`],
    ['restaurant', 'pot', 'Restaurant', at < 1 ? 'Can accept once the payment succeeds' : at < 2 ? 'Cooking' : at < 3 ? 'Food is waiting' : 'Food handed over'],
    ['rider', 'scooter', rider ? `Rider ${rider.name}` : 'Rider', r.offer ? `${left} s left to accept` : v.rider ? (v.status === 'DELIVERED' ? 'Delivered and free again' : 'Assigned') : 'Not assigned yet'],
  ];
  const focused = document.activeElement?.dataset?.key;
  $('roles').replaceChildren(...roles.map(([key, glyph, title, text]) => el('div', { className: actions(r).some((a) => a.role === key) ? 'role turn' : 'role' },
    el('div', { className: 'avatar', innerHTML: svg(ICONS[glyph], 22) }),
    el('div', {}, el('b', { textContent: title }), el('span', { textContent: text })),
    el('div', { className: 'acts' }, ...available.filter((a) => a.role === key).map((a) => {
      const b = el('button', { type: 'button', textContent: a.label, className: a.primary ? 'primary' : '', disabled: r.busy, onclick: () => act(r, a) });
      b.dataset.key = a.key;
      return b;
    })))));
  if (focused) document.querySelector(`[data-key="${CSS.escape(focused)}"]`)?.focus();

  r.riders.forEach((x) => {
    const pin = x.marker.getElement()?.querySelector('.pin');
    pin?.classList.toggle('asked', r.offer?.rider === x);
    pin?.classList.toggle('busy', v.rider?.id === x.id && v.status !== 'DELIVERED');
  });
}

$('auto').onclick = () => start(true);
$('manual').onclick = () => start(false);
$('again').onclick = () => {
  run?.abort.abort();
  run = null;
  deliveryLayer.clearLayers();
  $('live').hidden = true;
  $('activity').hidden = true;
  $('start').hidden = false;
  $('start-note').textContent = '';
  $('auto').disabled = $('manual').disabled = false;
  $('auto').focus();
};

async function ask(question) {
  const reply = el('p', { className: 'them', textContent: 'Checking the order…' });
  $('chat').append(el('p', { className: 'me', textContent: question }), reply);
  try {
    const a = await api('POST', '/api/support/ask', run.customer.token, { question, order_id: run.order.id });
    reply.replaceChildren(a.answer, el('small', { textContent: a.answered_by === 'claude' ? 'Written by Claude from order data' : 'From order data' }));
  } catch (e) {
    reply.textContent = e.message;
  }
}
$('ask').onsubmit = (e) => {
  e.preventDefault();
  const question = $('question').value.trim();
  if (question) ask(question);
  $('question').value = '';
};
document.querySelectorAll('[data-q]').forEach((b) => { b.onclick = () => ask(b.dataset.q); });

// --- operations -------------------------------------------------------------

let admin = null, opsTimer = null, fitted = false;
const REASONS = {
  RESTAURANT_SLOW_TO_ACCEPT: 'Restaurant slow to accept', KITCHEN_DELAY: 'Kitchen delay', NO_RIDER_AVAILABLE: 'No rider available', RIDER_DECLINES: 'Riders declined',
  RIDER_LATE_TO_PICKUP: 'Rider late to pickup', RIDER_OFFLINE: 'Rider offline', SLOW_TRANSIT: 'Slow trip', LONG_ROUTE: 'Longer route than planned',
};

$('login').onsubmit = async (e) => {
  e.preventDefault();
  $('login-note').textContent = '';
  try {
    const session = await api('POST', '/api/auth/login', null, Object.fromEntries(new FormData(e.target)));
    if (session.role !== 'ADMIN') throw new Error('This account is not an admin.');
    admin = session.token;
    e.target.reset();
    refreshOps();
  } catch (err) {
    $('login-note').textContent = err.message;
  }
};

async function refreshOps() {
  clearTimeout(opsTimer);
  if (!admin || $('ops').hidden) return;
  $('login').hidden = true;
  $('board').hidden = $('lists').hidden = false;
  try {
    const [s, late, riders, orders, latest] = await Promise.all(['ops/summary', 'ops/delays', 'ops/riders', 'ops/orders', 'orders?limit=12'].map((p) => api('GET', `/api/${p}`, admin)));
    drawOps(s, late, riders, orders, latest);
    $('ops-note').textContent = '';
  } catch (e) {
    if (e.status === 401) { admin = null; $('login').hidden = false; $('board').hidden = $('lists').hidden = true; return; }
    $('ops-note').textContent = `${e.message}. Trying again.`;
  }
  opsTimer = setTimeout(refreshOps, 3000);
}

const pairs = (rows) => rows.map(([k, v]) => el('div', {}, el('dt', { textContent: k }), el('dd', { textContent: v })));

const table = (heads, rows) => el('table', {}, el('thead', {}, el('tr', {}, ...heads.map((t) => el('th', { textContent: t })))),
  el('tbody', {}, ...rows.map((cells) => el('tr', {}, ...cells.map((t) => el('td', { textContent: t }))))));
const STATUS = { PLACED: 'Placed', ACCEPTED: 'Cooking', READY: 'Ready', PICKED_UP: 'On the way', DELIVERED: 'Delivered', CANCELLED: 'Cancelled' };

function drawOps(s, late, riders, orders, latest) {
  const n = (k) => s.orders_by_status[k] ?? 0;
  $('tiles').replaceChildren(...pairs([
    ['Riders online', s.riders_online],
    ['Waiting for a rider', s.surge.waiting_orders],
    ['Median assign time', s.median_assign_seconds == null ? 'No data' : `${s.median_assign_seconds.toFixed(1)} s`],
    ['Demand', { NORMAL: 'Normal', BUSY: 'Busy', SURGE: 'Surge' }[s.surge.level]],
  ]));
  const stages = ['PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED'], most = Math.max(1, ...stages.map(n));
  $('pipeline').replaceChildren(...stages.map((k) => {
    const bar = el('i');
    bar.style.width = `${(100 * n(k)) / most}%`;
    return el('div', {}, el('dt', { textContent: STATUS[k] }), bar, el('dd', { textContent: n(k) }));
  }));
  $('late').replaceChildren(late.orders.length === 0 ? el('p', { className: 'note', textContent: 'No live order is running late.' })
    : table(['Order', 'Cause', 'Late by'], late.orders.slice(0, 8).map((o) => [o.order_id.slice(0, 8), REASONS[o.reason] ?? o.reason, `${Math.max(1, Math.round(o.late_by_seconds / 60))} min`])));
  $('latest').replaceChildren(latest.length === 0 ? el('p', { className: 'note', textContent: 'No orders yet. Run a delivery, or start scripts/simulate.sh for a busy city.' })
    : table(['Order', 'Status', 'Total'], latest.map((o) => [o.id.slice(0, 8), STATUS[o.status], `₹${Number(o.total)}`])));
  const i = s.integrity;
  $('checks').replaceChildren(...[['Orders with two riders', i.orders_with_two_riders], ['Riders over capacity', i.riders_over_capacity], ['Riders with a wrong load count', i.riders_with_wrong_load]]
    .map(([k, v]) => el('li', { className: v ? 'bad' : '' }, k, el('b', { textContent: v ? `${v} found` : 'None' }))));

  opsLayer.clearLayers();
  orders.filter((o) => o.status === 'READY' && !o.rider_id).forEach((o) => marker(opsLayer, o.pickup, icon('waiting'), 'Waiting for a rider'));
  riders.forEach((r) => marker(opsLayer, r, icon(r.active_load ? 'count busy' : 'count', String(Number(r.active_load))), `${r.name}: ${r.active_load} of ${r.capacity} orders`));
  if (!fitted && riders.length) { frame(riders); fitted = true; }
}

document.querySelectorAll('[data-view]').forEach((b) => {
  b.onclick = () => {
    const ops = b.dataset.view === 'ops';
    document.querySelectorAll('[data-view]').forEach((x) => x.setAttribute('aria-pressed', x === b));
    $('ops').hidden = !ops;
    $('delivery').hidden = ops;
    (ops ? opsLayer : deliveryLayer).addTo(map);
    (ops ? deliveryLayer : opsLayer).remove();
    if (ops) { fitted = false; refreshOps(); }
  };
});
