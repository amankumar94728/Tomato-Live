import { api, button, call, confirmBox, distance, el, empty, field, link, load, money, plural, restaurants, save, session } from './common.js';
import { locate, metersBetween, pinPicker } from './map.js';
import { coverDishes, dish } from './plates.js';

const REACH = 15_000; // riders are searched for up to 15 km around the restaurant

// --- cart: one restaurant at a time, kept in this browser ---------------------

const listeners = [];
export const onCart = (f) => listeners.push(f);
let state = load('tomato.cart');
const put = (next) => { state = next; save('tomato.cart', next); listeners.forEach((f) => f()); };
export const cart = {
  get: () => state,
  lines: () => Object.values(state?.lines ?? {}),
  count: () => cart.lines().reduce((n, l) => n + l.qty, 0),
  total: () => cart.lines().reduce((n, l) => n + l.qty * l.price, 0),
  qty: (id) => state?.lines[id]?.qty ?? 0,
  clear: () => put(null),
  async change(restaurant, item, by) {
    if (state && state.restaurant.id !== restaurant.id) {
      if (!await confirmBox('Start a new cart?', `Your cart has food from ${state.restaurant.name}. An order comes from one restaurant.`, 'Start new cart')) return;
      state = null;
    }
    const lines = { ...state?.lines }, qty = Math.min(20, (lines[item.id]?.qty ?? 0) + by);
    if (qty > 0) lines[item.id] = { id: item.id, name: item.name, price: Number(item.price), qty }; else delete lines[item.id];
    // A new key for every version of the cart; retrying the same cart reuses it, so it is never ordered twice.
    put(Object.keys(lines).length ? { restaurant, lines, key: crypto.randomUUID() } : null);
  },
};

const address = () => load('tomato.address');
const here = () => address() ?? (session()?.role === 'CUSTOMER' && session().lat != null ? session() : null);

function stepper(restaurant, item) {
  const box = el('div', { className: 'stepper' });
  const draw = () => {
    const n = cart.qty(item.id);
    const change = (by) => async () => { await cart.change(restaurant, item, by); draw(); box.querySelector('button:last-child')?.focus(); };
    box.classList.toggle('on', n > 0);
    box.replaceChildren(...(n === 0 ? [button('Add', '', change(1), { ariaLabel: `Add ${item.name}` })]
      : [button('−', '', change(-1), { ariaLabel: `One less ${item.name}` }), el('b', { textContent: n }), button('+', '', change(1), { ariaLabel: `One more ${item.name}` })]));
  };
  draw();
  return box;
}

// --- storefront ----------------------------------------------------------------

export async function storefront(page) {
  const all = await restaurants(true), at = here();
  const search = el('input', { type: 'search', placeholder: 'Dish or restaurant', attrs: { 'aria-label': 'Search a dish or restaurant' } });
  const grid = el('div', { className: 'grid' }), count = el('h2', {});
  const near = all.map((r) => ({ ...r, away: at ? metersBetween(at, r) : null })).sort((a, b) => (a.away ?? 0) - (b.away ?? 0));

  const card = (r, i) => el('a', { className: 'shop', href: `#/restaurant/${r.id}` },
    el('div', { className: `cover tint${i % 4}` }, ...coverDishes(r.dishes)),
    el('h3', { textContent: r.name }),
    el('p', { textContent: r.dishes.slice(0, 3).join(', ') }),
    el('p', { className: 'facts' }, `Cooks in ${r.prep_minutes} min`, r.away != null && r.away < 100_000 ? `, ${distance(r.away)} away` : '', el('b', { textContent: `from ${money(r.from_price)}` })));
  const draw = () => {
    const q = search.value.trim().toLowerCase();
    const shown = near.filter((r) => !q || r.name.toLowerCase().includes(q) || r.dishes.some((d) => d.toLowerCase().includes(q)));
    count.textContent = q ? plural(shown.length, 'match').replace('matchs', 'matches') : 'Restaurants taking orders';
    grid.replaceChildren(...(shown.length ? shown.map(card) : [q ? empty('Nothing matches that', 'Try a dish, like dosa or pizza.')
      : empty('No restaurants yet', 'Be the first to cook here.', link('Add your restaurant', '#/signup/restaurant', 'btn primary'))]));
  };
  search.oninput = draw;
  draw();
  const form = el('form', { className: 'search' }, search, el('button', { className: 'dark', textContent: 'Find food' }));
  form.onsubmit = (e) => { e.preventDefault(); count.scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' }); };

  page.append(
    el('section', { className: 'banner' }, el('div', { className: 'wrap' },
      el('div', { className: 'pitch' }, el('h1', { textContent: 'Hot food, and you can watch it coming' }),
        el('p', { textContent: 'Order from a kitchen nearby, then follow your rider on the map until they reach your door.' }), form),
      el('div', { className: 'table', attrs: { 'aria-hidden': 'true' } }, dish('Farmhouse Pizza', 'dish a'), dish('Masala Dosa', 'dish b'), dish('Veg Biryani', 'dish c'), dish('Garden Salad', 'dish d'), dish('Filter Coffee', 'dish e')))),
    el('section', { className: 'wrap shops' }, count, grid),
    el('section', { className: 'wrap join' },
      el('a', { href: '#/signup/restaurant' }, dish('Paneer Butter Masala'), el('div', {}, el('h2', { textContent: 'You cook' }), el('p', { textContent: 'Add your restaurant and menu. We send a rider when the food is ready.' }), el('span', { textContent: 'Add your restaurant' }))),
      el('a', { href: '#/signup/rider' }, dish('Hakka Noodles'), el('div', {}, el('h2', { textContent: 'You ride' }), el('p', { textContent: 'Go online when you like. The nearest order comes to you first.' }), el('span', { textContent: 'Start riding' })))));
}

// --- one restaurant --------------------------------------------------------------

function cartPanel(gone) {
  const box = el('aside', { className: 'cart', attrs: { 'aria-label': 'Your cart' } });
  const draw = () => {
    if (gone.aborted) return;
    const lines = cart.lines();
    box.classList.toggle('has', lines.length > 0);
    box.replaceChildren(el('h2', { textContent: 'Your cart' }), ...(lines.length === 0 ? [el('p', { className: 'muted', textContent: 'Add a dish to get started.' })] : [
      el('p', { className: 'muted', textContent: `From ${cart.get().restaurant.name}` }),
      el('ul', { className: 'lines' }, ...lines.map((l) => el('li', {}, el('span', { textContent: `${l.qty} × ${l.name}` }), el('b', { textContent: money(l.qty * l.price) })))),
      el('p', { className: 'sum' }, 'Total', el('b', { textContent: money(cart.total()) })),
      link(`Check out, ${money(cart.total())}`, '#/checkout', 'btn primary wide')]));
  };
  onCart(draw);
  draw();
  return box;
}

export async function menuPage(page, { args: [id], gone }) {
  const [{ restaurant, menu }, all] = await Promise.all([api('GET', `/api/restaurants/${id}`), restaurants()]);
  if (gone.aborted) return;
  const seat = { id: restaurant.id, name: restaurant.name, lat: restaurant.lat, lng: restaurant.lng }, at = here();
  const tint = Math.max(0, all.findIndex((r) => r.id === id)) % 4, away = at ? metersBetween(at, restaurant) : null;
  page.append(el('section', { className: `menu-head tint${tint}` }, el('div', { className: 'wrap' },
    el('div', {}, link('All restaurants', '#/', 'back'), el('h1', { textContent: restaurant.name }),
      el('p', { textContent: `Cooks in about ${restaurant.prep_minutes} min${away != null && away < 100_000 ? `, ${distance(away)} away` : ''}` })),
    el('div', { className: 'pair', attrs: { 'aria-hidden': 'true' } }, ...(menu.length ? coverDishes(menu.map((m) => m.name)) : [])))),
  el('div', { className: 'wrap menu' }, el('section', {}, menu.length ? el('ul', { className: 'dishes' }, ...menu.map((m) => el('li', {},
    dish(m.name), el('div', {}, el('h3', { textContent: m.name }), el('p', { textContent: money(m.price) })), stepper(seat, m))))
    : empty('The menu is empty', 'This restaurant has not added any dishes yet.', link('See other restaurants', '#/', 'btn'))), cartPanel(gone)));
}

// --- checkout ----------------------------------------------------------------------

export function checkoutPage(page, { meta }) {
  if (cart.count() === 0) { page.append(el('div', { className: 'wrap' }, empty('Your cart is empty', 'Pick a restaurant and add a dish.', link('See restaurants', '#/', 'btn primary')))); return; }
  const { restaurant } = cart.get(), saved = here();
  // An address in another city is no use here, so start next to the restaurant instead.
  const start = saved && metersBetween(saved, restaurant) < REACH ? saved : { lat: restaurant.lat + 0.006, lng: restaurant.lng + 0.006 };
  const mapBox = el('div', { className: 'address-map' }), far = el('p', { className: 'note', attrs: { role: 'status' } });
  const label = el('input', { name: 'address', maxLength: 300, required: true, autocomplete: 'street-address', placeholder: 'Flat 4B, Lake View Road, blue gate', value: address()?.label ?? '' });
  const pay = el('button', { type: 'submit', className: 'primary wide' }), error = el('p', { className: 'note error', attrs: { role: 'alert' } });
  let picker = null;
  const check = () => {
    const m = metersBetween(picker.get(), restaurant), tooFar = m > REACH;
    far.className = tooFar ? 'note error' : 'note';
    far.textContent = tooFar ? `That is ${distance(m)} from ${restaurant.name}. Riders go up to 15 km, so pick a closer spot.` : `${distance(m)} from ${restaurant.name}`;
    pay.disabled = tooFar;
  };
  const summary = el('div', { className: 'cart has' });
  const draw = () => {
    if (!cart.count()) { location.hash = `#/restaurant/${restaurant.id}`; return; }
    pay.textContent = meta.mock_payments_enabled ? `Pay ${money(cart.total())} and order` : `Place order, ${money(cart.total())}`;
    summary.replaceChildren(el('h2', { textContent: 'Your order' }), el('p', { className: 'muted', textContent: `From ${restaurant.name}` }),
      el('ul', { className: 'lines edit' }, ...cart.lines().map((l) => { const s = stepper(restaurant, l); s.addEventListener('click', () => setTimeout(draw, 50)); return el('li', {}, el('span', {}, l.name, el('small', { textContent: money(l.qty * l.price) })), s); })),
      el('p', { className: 'sum' }, 'Total', el('b', { textContent: money(cart.total()) })), error, pay,
      el('p', { className: 'note', textContent: meta.mock_payments_enabled ? 'This is a test payment. No money moves.' : 'The restaurant starts once your payment is confirmed.' }));
  };
  const form = el('form', { className: 'wrap menu checkout' },
    el('section', {}, el('h1', { textContent: 'Where should we bring it?' }), field('Address', label), mapBox,
      el('div', { className: 'under-map' }, far, button('Use my location', 'small', async () => picker.set(await locate())))), summary);
  form.onsubmit = async (e) => {
    e.preventDefault();
    error.textContent = '';
    pay.disabled = true;
    try {
      const drop = { ...picker.get(), address: label.value.trim() }, c = cart.get();
      save('tomato.address', { lat: drop.lat, lng: drop.lng, label: drop.address });
      const body = { restaurant_id: restaurant.id, items: cart.lines().map((l) => ({ menu_item_id: l.id, qty: l.qty })), drop };
      const send = () => call('POST', '/api/orders', body, { 'Idempotency-Key': cart.get().key });
      const order = await send().catch((err) => {
        if (err.code !== 'IDEMPOTENCY_KEY_REUSED') throw err; // the address changed since an attempt that got through
        put({ ...c, key: crypto.randomUUID() });
        return send();
      });
      cart.clear();
      // If this fails the order still exists, and its page offers the payment again.
      if (meta.mock_payments_enabled) await call('POST', `/api/payments/mock/${order.id}/pay`).catch(() => {});
      location.hash = `#/order/${order.id}`;
    } catch (err) {
      error.textContent = err.message;
      pay.disabled = false;
    }
  };
  page.append(form);
  picker = pinPicker(mapBox, start, 'home', 'Deliver here', check);
  draw();
  check();
}
