import { STAGES, STATUS, ago, button, call, confirmBox, drawWhenChanged, el, empty, every, followOrder, itemList, link, money, restaurantName, restaurants, session, shortId } from './common.js';
import { PINS, glide, makeMap, marker } from './map.js';
import { autopilot } from './autopilot.js';
import { dish } from './plates.js';

const FINAL = ['DELIVERED', 'CANCELLED'];

export async function ordersPage(page, { gone }) {
  const list = el('div', { className: 'order-list' });
  page.append(el('div', { className: 'wrap narrow' }, el('h1', { textContent: 'Your orders' }), list));
  const draw = drawWhenChanged(list, ({ orders, names }) => (orders.length === 0 ? empty('No orders yet', 'Your orders will show up here, with live tracking.', link('See restaurants', '#/', 'btn primary'))
    : orders.map((o) => el('a', { href: `#/order/${o.id}`, className: 'order-row' }, dish(o.items[0].name),
      el('div', {}, el('h3', { textContent: names[o.restaurant_id] }), el('p', { textContent: itemList(o.items) }), el('p', { className: 'muted', textContent: ago(o.placed_at) })),
      el('div', {}, badge(o), el('b', { textContent: money(o.total) }))))));
  const stop = every(5000, async () => {
    const orders = await call('GET', '/api/orders');
    const ids = [...new Set(orders.map((o) => o.restaurant_id))], names = Object.fromEntries(await Promise.all(ids.map(async (id) => [id, await restaurantName(id)])));
    draw({ orders, names, minute: Math.floor(Date.now() / 60_000) });
  });
  gone.addEventListener('abort', stop);
}

const badge = (o) => el('span', { className: `badge ${FINAL.includes(o.status) ? o.status.toLowerCase() : 'live'}`, textContent: o.status === 'PLACED' && o.payment_status !== 'PAID' ? 'Not paid' : STATUS[o.status] });

function headline(v, restaurant) {
  const name = v.rider?.name;
  switch (v.status) {
    case 'PLACED': return v.payment_status === 'PAID' ? `Waiting for ${restaurant} to accept.` : 'Pay to send your order to the kitchen.';
    case 'ACCEPTED': return `${restaurant} is cooking your food.`;
    case 'READY': return name ? `${name} is on the way to collect your food.` : 'Your food is ready. Finding the nearest rider.';
    case 'PICKED_UP': return `${name} has your food and is coming to you.`;
    case 'DELIVERED': return 'Enjoy your meal.';
    default: return v.payment_status === 'REFUND_PENDING' ? 'Your refund is on its way.' : 'You were not charged.';
  }
}

export async function trackPage(page, { args: [id], gone, meta }) {
  const [order, all] = await Promise.all([call('GET', `/api/orders/${id}`), restaurants()]);
  const restaurant = await restaurantName(order.restaurant_id), demo = all.find((r) => r.id === order.restaurant_id)?.demo;
  if (gone.aborted) return;
  let view = null, rider = null, pilot = null, note = '';

  const mapBox = el('div', { className: 'split-map', attrs: { role: 'region', 'aria-label': 'Map of your delivery' } });
  const eta = el('strong', { className: 'eta' }), line = el('p', { className: 'headline', attrs: { 'aria-live': 'polite' } }), stages = el('ol', { className: 'stages' }), next = el('div', { className: 'next' });
  const chat = el('div', { className: 'chat', attrs: { 'aria-live': 'polite' } }), question = el('input', { maxLength: 300, placeholder: 'Ask about this order', autocomplete: 'off', attrs: { 'aria-label': 'Ask about this order' } });
  const ask = async (text) => {
    const reply = el('p', { className: 'them', textContent: 'Checking your order…' });
    chat.append(el('p', { className: 'me', textContent: text }), reply);
    try {
      const a = await call('POST', '/api/support/ask', { question: text, order_id: id });
      reply.replaceChildren(a.answer, el('small', { textContent: a.answered_by === 'claude' ? 'Written by Claude from your order data' : 'From your order data' }));
    } catch (e) { reply.textContent = e.message; }
    reply.scrollIntoView({ block: 'nearest' });
  };
  const form = el('form', { className: 'ask' }, question, el('button', { textContent: 'Send' }));
  form.onsubmit = (e) => { e.preventDefault(); const q = question.value.trim(); question.value = ''; if (q) ask(q); };

  page.className = 'split';
  page.append(el('div', { className: 'panel' },
    el('div', { className: 'hero' }, el('p', { className: 'order-line', textContent: `${restaurant}, order ${shortId(id)}` }), eta, line, stages),
    el('div', { className: 'body' }, next,
      el('h2', { textContent: 'What you ordered' }),
      el('ul', { className: 'lines' }, ...order.items.map((i) => el('li', {}, el('span', { textContent: `${i.qty} × ${i.name}` }), el('b', { textContent: money(i.qty * i.price) })))),
      el('p', { className: 'sum' }, 'Total', el('b', { textContent: money(order.total) })),
      order.drop_address ? el('p', { className: 'note', textContent: `To ${order.drop_address}` }) : null,
      el('h2', { textContent: 'Need help?' }), chat,
      el('div', { className: 'chips' }, ...['Where is my order?', 'Why is it late?'].map((q) => el('button', { type: 'button', textContent: q, onclick: () => ask(q) }))), form)), mapBox);

  const map = makeMap(mapBox, order.pickup);
  gone.addEventListener('abort', () => { pilot?.stop(); map.remove(); });
  marker(map, order.pickup, PINS.restaurant(), restaurant);
  marker(map, order.drop, PINS.home(), 'You');
  const route = L.polyline([[order.pickup.lat, order.pickup.lng], [order.drop.lat, order.drop.lng]], { color: '#c9311a', weight: 4, dashArray: '1 9' }).addTo(map);
  map.fitBounds([[order.pickup.lat, order.pickup.lng], [order.drop.lat, order.drop.lng]], { padding: [70, 70], maxZoom: 15 });

  const drawNext = drawWhenChanged(next, ({ status, payment, playing, note: text }) => {
    const parts = [];
    if (status === 'PLACED' && payment !== 'PAID' && meta.mock_payments_enabled) parts.push(button(`Pay ${money(order.total)}`, 'primary wide', () => call('POST', `/api/payments/mock/${id}/pay`)));
    if (demo && meta.eval_enabled && !FINAL.includes(status) && payment === 'PAID') {
      parts.push(el('div', { className: 'helper' }, el('b', { textContent: 'This is a demo restaurant' }),
        el('p', { textContent: playing ? text || 'Playing the kitchen and the rider. Watch the map.' : 'Nobody is in the kitchen right now. Let this page play the restaurant and a rider, sped up.' }),
        playing ? null : button('Play the delivery', 'dark', () => { pilot = autopilot(order, restaurant, () => view, (t) => { note = t; draw(); }); draw(); })));
    }
    if (['PLACED', 'ACCEPTED'].includes(status)) {
      parts.push(button('Cancel order', 'wide', async () => {
        if (await confirmBox('Cancel this order?', 'You can cancel until the food is ready.', 'Cancel order')) await call('POST', `/api/orders/${id}/status`, { status: 'CANCELLED' });
      }));
    }
    if (FINAL.includes(status)) parts.push(link('Order something else', '#/', 'btn primary wide'));
    return parts;
  });

  function draw() {
    const v = view, at = STAGES.findIndex(([s]) => s === v.status), over = FINAL.includes(v.status);
    eta.textContent = over ? STATUS[v.status] : v.eta_seconds < 60 ? 'Under 1 min' : `${v.eta_minutes} min`;
    line.textContent = headline(v, restaurant);
    stages.hidden = v.status === 'CANCELLED';
    stages.replaceChildren(...STAGES.map(([, label], i) => {
      const li = el('li', { className: i === at && !over ? 'now' : i <= at ? 'done' : '', textContent: label });
      if (i === at) li.setAttribute('aria-current', 'step');
      return li;
    }));
    drawNext({ status: v.status, payment: v.payment_status, playing: Boolean(pilot), note });
  }
  await followOrder(id, session().token, gone, (v) => {
    view = v;
    if (v.rider?.lat != null) {
      if (rider) glide(rider, v.rider); else rider = marker(map, v.rider, PINS.rider(), v.rider.name);
      const at = [v.rider.lat, v.rider.lng], home = [v.drop.lat, v.drop.lng];
      route.setLatLngs(v.status === 'READY' ? [at, [v.pickup.lat, v.pickup.lng], home] : [at, home]);
      if (!map.getBounds().contains(at)) map.fitBounds([at, home, [v.pickup.lat, v.pickup.lng]], { padding: [70, 70] });
    }
    if (FINAL.includes(v.status)) { route.remove(); rider?.remove(); }
    draw();
  });
}
