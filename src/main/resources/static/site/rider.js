import { CITY, button, call, distance, drawWhenChanged, el, every, itemList, money, restaurantName, restaurants, session, shortId, toast } from './common.js';
import { PINS, locate, makeMap, marker, glide, metersBetween, stepToward } from './map.js';

export async function riderPage(page, { gone, meta }) {
  const me = session(), base = `/api/riders/${me.id}`;
  const [state, all] = await Promise.all([call('GET', base), restaurants()]);
  if (gone.aborted) return;
  let pos = state.lat != null ? { lat: state.lat, lng: state.lng } : me.lat != null ? { lat: me.lat, lng: me.lng } : all[0] ?? CITY;
  let online = false, simulate = Boolean(meta.eval_enabled), jobs = [], offers = [], pinged = 0, stops = [], stopKey = '';

  const mapBox = el('div', { className: 'split-map', attrs: { role: 'region', 'aria-label': 'Map of your stops' } });
  const title = el('strong', { className: 'eta word' }), text = el('p', { className: 'headline', attrs: { 'aria-live': 'polite' } });
  const work = el('div', {}), toggle = button('', 'light wide', async () => { online = !online; if (online && !simulate) pos = await locate().catch((e) => { online = false; throw e; }); pinged = 0; draw(); if (online) await tick(); });
  const how = el('fieldset', { className: 'how' }, el('legend', { textContent: 'Your position' }));
  for (const [value, label] of [[false, 'Use this device\'s location'], [true, 'Practice: ride by itself, or click the map']]) {
    const input = el('input', { type: 'radio', name: 'how', checked: simulate === value });
    input.onchange = async () => { simulate = value; pinged = 0; if (!value && online) try { pos = await locate(); } catch (e) { toast(e.message, true); } };
    how.append(el('label', {}, input, label));
  }
  page.className = 'split';
  page.append(el('div', { className: 'panel' }, el('div', { className: 'hero' }, el('p', { className: 'order-line', textContent: me.name ?? 'Rider' }), title, text, toggle), el('div', { className: 'body' }, work, meta.eval_enabled ? how : null)), mapBox);

  const map = makeMap(mapBox, pos);
  const self = marker(map, pos, PINS.rider(), 'You'), layer = L.layerGroup().addTo(map);
  map.on('click', (e) => { if (simulate) { pos = { lat: e.latlng.lat, lng: e.latlng.wrap().lng }; pinged = 0; glide(self, pos); } });

  const nextStop = () => {
    const pick = jobs.filter((j) => j.status === 'READY'), list = pick.length ? pick : jobs, spot = (j) => (j.status === 'READY' ? j.pickup : j.drop);
    const job = [...list].sort((a, b) => metersBetween(pos, spot(a)) - metersBetween(pos, spot(b)))[0];
    return job && { job, at: spot(job) };
  };
  const setStatus = (j, status, done) => async () => { await call('POST', `/api/orders/${j.id}/status`, { status }); toast(done); await refresh(); };
  const answer = (o, what) => async () => {
    try { await call('POST', `${base}/offers/${o.offer_id}/${what}`); if (what === 'accept') toast('Order accepted'); } finally { await refresh(); }
  };

  const drawWork = drawWhenChanged(work, ({ offers: open, jobs: mine }) => [
    ...open.map((o) => el('article', { className: 'offer' }, el('div', { className: 'count' }, el('i', {}), el('b', { attrs: { 'data-until': o.expires_at } })),
      el('div', {}, el('h2', { textContent: o.restaurant }), el('p', { textContent: `${distance(o.distance_meters)} to the restaurant, then ${distance(metersBetween(o.pickup, o.drop))} to the customer${o.batched ? '. Fits the order you already have' : ''}` })),
      el('footer', {}, button('Decline', '', answer(o, 'reject')), button('Accept order', 'primary', answer(o, 'accept'))))),
    ...mine.map((j) => el('article', { className: 'job' }, el('header', {}, el('b', { textContent: j.status === 'READY' ? `Collect from ${j.restaurant}` : `Deliver to ${j.drop_address || 'the customer'}` }), el('span', { textContent: shortId(j.id) })),
      el('p', { textContent: `${itemList(j.items)}, ${money(j.total)}` }),
      j.status === 'READY' ? button('I have the food', 'primary wide', setStatus(j, 'PICKED_UP', 'Picked up')) : button('Delivered', 'primary wide', setStatus(j, 'DELIVERED', 'Delivered. Nice ride.')))),
  ]);
  const countdown = () => work.querySelectorAll('[data-until]').forEach((n) => {
    const left = Math.max(0, (new Date(n.dataset.until) - Date.now()) / 1000);
    n.textContent = Math.ceil(left);
    n.previousSibling.style.setProperty('--left', left / (meta.offer_ttl_seconds || 30));
  });

  function draw() {
    const stop = nextStop();
    title.textContent = offers.length ? 'New order' : stop ? (stop.job.status === 'READY' ? 'Collect' : 'Deliver') : online ? 'Online' : 'Offline';
    text.textContent = offers.length ? 'Accept before the time runs out.' : stop ? `${distance(metersBetween(pos, stop.at))} to go.` : online ? 'Stay on this page. The next order nearby comes to you.' : 'Go online to get orders.';
    toggle.textContent = online ? 'Go offline' : 'Go online';
    drawWork({ offers, jobs });
    countdown();
    const key = [...offers.map((o) => o.offer_id), ...jobs.map((j) => j.id + j.status)].join();
    if (key === stopKey) return;
    stopKey = key;
    layer.clearLayers();
    stops = [...offers.flatMap((o) => [[o.pickup, 'restaurant', o.restaurant], [o.drop, 'home', 'Customer']]),
      ...jobs.flatMap((j) => [...(j.status === 'READY' ? [[j.pickup, 'restaurant', j.restaurant]] : []), [j.drop, 'home', 'Customer']])];
    stops.forEach(([p, kind, label]) => marker(layer, p, PINS[kind](), label));
    if (stops.length) map.fitBounds([[pos.lat, pos.lng], ...stops.map(([p]) => [p.lat, p.lng])], { padding: [70, 70], maxZoom: 15 });
  }

  async function refresh() {
    const [list, mine] = await Promise.all([call('GET', `${base}/offers`), call('GET', '/api/orders?limit=20')]);
    if (gone.aborted) return;
    jobs = await Promise.all(mine.filter((o) => ['READY', 'PICKED_UP'].includes(o.status)).map(async (o) => ({ ...o, restaurant: await restaurantName(o.restaurant_id) })));
    const fresh = await Promise.all(list.offers.map(async (o) => {
      const known = offers.find((x) => x.offer_id === o.offer_id);
      return known ?? { ...o, restaurant: await call('GET', `/api/orders/${o.order_id}`).then((x) => restaurantName(x.restaurant_id), () => 'New order') };
    }));
    if (fresh.length > offers.length) navigator.vibrate?.(200);
    offers = fresh;
    draw();
  }

  let ticking = null;
  /** The timer and the online button share one run, so a position is never sent twice at once. */
  const tick = () => (ticking ??= step().finally(() => { ticking = null; }));
  async function step() {
    if (gone.aborted) return;
    let lost = null;
    if (online) {
      const stop = nextStop();
      if (simulate && stop) pos = stepToward(pos, stop.at, 60);
      if (Date.now() - pinged > (simulate && stop ? 900 : 4900)) {
        if (!simulate) pos = await locate().catch((e) => { lost = e; return pos; });
        // Without a fix nothing is sent: an old position must not pass for a live one.
        if (!lost) await call('POST', `${base}/location`, pos);
        pinged = Date.now();
      }
      glide(self, pos);
    }
    await refresh();
    if (lost) throw lost;
  }
  draw();
  gone.addEventListener('abort', () => map.remove());
  gone.addEventListener('abort', every(1000, tick));
}
