import { button, call, el, link, meta, saveSession, session, toast } from './common.js';
import { accountPage } from './account.js';
import { cart, checkoutPage, menuPage, onCart, storefront } from './shop.js';
import { ordersPage, trackPage } from './orders.js';
import { kitchenPage, menuEditor } from './kitchen.js';
import { riderPage } from './rider.js';

const HOME = { CUSTOMER: '#/', RESTAURANT: '#/kitchen', RIDER: '#/ride' };
export const goHome = (role) => { if (role === 'ADMIN') location.href = 'console.html#ops'; else location.hash = HOME[role]; };

/** [pattern, page, role that may see it, title] */
const ROUTES = [
  [/^\/$/, storefront, null, 'Order food'],
  [/^\/restaurant\/([\w-]+)$/, menuPage, null, 'Menu'],
  [/^\/checkout$/, checkoutPage, 'CUSTOMER', 'Checkout'],
  [/^\/orders$/, ordersPage, 'CUSTOMER', 'Your orders'],
  [/^\/order\/([\w-]+)$/, trackPage, 'CUSTOMER', 'Track your order'],
  [/^\/kitchen$/, kitchenPage, 'RESTAURANT', 'Kitchen'],
  [/^\/kitchen\/menu$/, menuEditor, 'RESTAURANT', 'Your menu'],
  [/^\/ride$/, riderPage, 'RIDER', 'Ride'],
  [/^\/(login)$/, accountPage, null, 'Sign in'],
  [/^\/(signup)(?:\/(customer|restaurant|rider))?$/, accountPage, null, 'Create account'],
];

const page = document.getElementById('page');
let leave = null, turn = 0;

function drawNav() {
  const role = session()?.role, here = location.hash.slice(1) || '/';
  const links = {
    CUSTOMER: [['Restaurants', '/'], ['Orders', '/orders']], RESTAURANT: [['Orders', '/kitchen'], ['Menu', '/kitchen/menu']], RIDER: [['Ride', '/ride']], ADMIN: [['Restaurants', '/']],
  }[role] ?? [['Restaurants', '/']];
  const items = links.map(([label, path]) => {
    const a = link(label, `#${path}`);
    if (path === here) a.setAttribute('aria-current', 'page');
    return a;
  });
  if (role === 'ADMIN') items.push(link('Operations', 'console.html#ops'));
  const count = cart.count();
  if ((!role || role === 'CUSTOMER') && count) items.push(el('a', { href: '#/checkout', className: 'cart-link', attrs: { 'aria-label': `Cart, ${count} items` } }, 'Cart', el('b', { textContent: count })));
  items.push(role ? button('Sign out', 'quiet', () => { saveSession(null); toast('Signed out'); if (location.hash === '#/' || !location.hash) route(); else location.hash = '#/'; })
    : link('Sign in', '#/login', 'solid'));
  document.getElementById('nav').replaceChildren(...items);
}

async function route() {
  const mine = ++turn, path = location.hash.slice(1) || '/';
  leave?.();
  leave = null;
  const found = ROUTES.map((r) => [r, path.match(r[0])]).find(([, m]) => m);
  if (!found) { location.replace('#/'); return; }
  const [[, view, role, title], match] = found, me = session();
  if (role && me?.role !== role) {
    if (me) { toast(`That page is for a ${role.toLowerCase()} account.`, true); goHome(me.role); return; }
    try { sessionStorage.setItem('tomato.next', location.hash); } catch { /* only a convenience */ }
    location.replace('#/login');
    return;
  }
  document.title = `${title} | Tomato Live`;
  drawNav();
  page.className = '';
  page.replaceChildren();
  document.getElementById('foot').hidden = ['/ride', '/kitchen'].includes(path) || path.startsWith('/order/');
  scrollTo(0, 0);
  try {
    // A view gets a signal that fires when the visitor moves on.
    const gone = new AbortController();
    leave = () => gone.abort();
    await view(page, { args: match.slice(1), gone: gone.signal, meta: await meta() });
  } catch (e) {
    if (mine !== turn) return;
    page.replaceChildren(el('div', { className: 'wrap empty' }, el('h1', { textContent: 'This page did not load' }), el('p', { textContent: e.message }), button('Try again', 'primary', route)));
  }
}

onCart(drawNav);
addEventListener('hashchange', () => { route(); page.focus({ preventScroll: true }); });
route();
// A token from before a restart may no longer belong to anyone.
if (session() && session().role !== 'ADMIN') call('GET', '/api/me').catch((e) => { if (e.status === 404) { saveSession(null); location.hash = '#/login'; } });
