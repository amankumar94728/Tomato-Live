import { ago, api, button, call, confirmBox, drawWhenChanged, el, empty, every, field, money, plural, session, shortId, toast } from './common.js';
import { dish } from './plates.js';

const COLUMNS = [['New', 'PLACED', 'Paid orders land here.'], ['Cooking', 'ACCEPTED', 'Accept an order to start cooking.'], ['Waiting for rider', 'READY', 'Cooked food waits here.'], ['On the way', 'PICKED_UP', 'Collected orders show here.']];

export function kitchenPage(page, { gone }) {
  const tiles = el('dl', { className: 'tiles' }), board = el('div', { className: 'board' }), unpaid = el('p', { className: 'note' });
  page.className = 'kitchen';
  page.append(el('header', { className: 'kitchen-head' }, el('h1', { textContent: session().name ?? 'Kitchen' }), tiles), board, unpaid);
  const move = (o, status, done) => async () => { await call('POST', `/api/orders/${o.id}/status`, { status }); toast(done); await refresh(); };
  const ticket = (o) => el('article', { className: 'ticket' },
    el('header', {}, el('b', { textContent: shortId(o.id) }), el('span', { textContent: ago(o.ready_at ?? o.accepted_at ?? o.paid_at) })),
    el('ul', {}, ...o.items.map((i) => el('li', {}, el('b', { textContent: i.qty }), i.name))),
    el('footer', {}, el('span', { textContent: money(o.total) }), ...{
      PLACED: () => [button('Decline', '', async () => { if (await confirmBox('Decline this order?', 'The customer gets their money back.', 'Decline order')) await move(o, 'CANCELLED', 'Order declined')(); }), button('Accept', 'primary', move(o, 'ACCEPTED', 'Order accepted'))],
      ACCEPTED: () => [button('Food is ready', 'primary', move(o, 'READY', 'Finding the nearest rider'))],
      READY: () => [el('em', { textContent: o.rider_id ? 'Rider is coming' : 'Finding a rider' })],
      PICKED_UP: () => [el('em', { textContent: 'With the rider' })],
    }[o.status]()));
  const draw = drawWhenChanged(board, ({ live }) => COLUMNS.map(([title, status, hint]) => {
    const mine = live.filter((o) => o.status === status).reverse(); // oldest first
    return el('section', { className: status === 'PLACED' && mine.length ? 'column hot' : 'column' }, el('h2', {}, title, el('span', { textContent: mine.length })), ...(mine.length ? mine.map(ticket) : [el('p', { className: 'muted', textContent: hint })]));
  }));
  let seen = null;
  async function refresh() {
    const orders = await call('GET', '/api/orders?limit=200');
    if (gone.aborted) return;
    const today = new Date().toDateString(), done = orders.filter((o) => o.status === 'DELIVERED' && new Date(o.delivered_at).toDateString() === today);
    const live = orders.filter((o) => !['DELIVERED', 'CANCELLED'].includes(o.status) && o.payment_status === 'PAID'), waiting = orders.filter((o) => o.status === 'PLACED' && o.payment_status !== 'PAID').length;
    tiles.replaceChildren(...[['In progress', live.length], ['Delivered today', done.length], ['Sales today', money(done.reduce((n, o) => n + Number(o.total), 0))]].map(([k, v]) => el('div', {}, el('dt', { textContent: k }), el('dd', { textContent: v }))));
    unpaid.textContent = waiting ? `${plural(waiting, 'order')} waiting for the customer to pay.` : '';
    draw({ live, minute: Math.floor(Date.now() / 60_000) });
    const fresh = live.filter((o) => o.status === 'PLACED').map((o) => o.id);
    if (seen && fresh.some((id) => !seen.has(id))) toast('New order');
    seen = new Set(fresh);
    document.title = `${fresh.length ? `(${fresh.length}) ` : ''}Kitchen | Tomato Live`;
  }
  gone.addEventListener('abort', every(3000, refresh));
}

export async function menuEditor(page, { gone }) {
  const list = el('div', {}), id = session().id;
  const name = el('input', { name: 'name', required: true, maxLength: 120, placeholder: 'Masala Dosa' }), price = el('input', { name: 'price', type: 'number', required: true, min: 1, max: 99999, step: '0.01', placeholder: '120' });
  const refresh = async () => {
    const { menu } = await api('GET', `/api/restaurants/${id}`);
    if (gone.aborted) return;
    list.replaceChildren(menu.length === 0 ? empty('Your menu is empty', 'Add your first dish. Customers see your restaurant once it has one.') : el('ul', { className: 'dishes' }, ...menu.map((m) => el('li', {}, dish(m.name),
      el('div', {}, el('h3', { textContent: m.name }), el('p', { textContent: money(m.price) })),
      el('div', { className: 'acts' }, el('button', { type: 'button', textContent: 'Change price', ariaLabel: `Change the price of ${m.name}`, onclick: () => { name.value = m.name; price.value = Number(m.price); price.focus(); price.select(); } }),
        button('Remove', '', async () => { if (await confirmBox(`Remove ${m.name}?`, 'Customers can no longer order it. Past orders stay as they are.', 'Remove dish')) { await call('DELETE', `/api/restaurants/menu/${m.id}`); await refresh(); } }, { ariaLabel: `Remove ${m.name}` }))))));
  };
  const form = el('form', { className: 'add-dish' }, field('Dish', name), field('Price in rupees', price), el('button', { className: 'primary', textContent: 'Save dish' }));
  form.onsubmit = async (e) => {
    e.preventDefault();
    try {
      await call('POST', '/api/restaurants/menu', { name: name.value.trim(), price: Number(price.value) });
      toast(`${name.value.trim()} saved`);
      form.reset();
      name.focus();
      await refresh();
    } catch (err) { toast(err.message, true); }
  };
  page.append(el('div', { className: 'wrap narrow' }, el('h1', { textContent: 'Your menu' }), form, list));
  await refresh();
}
