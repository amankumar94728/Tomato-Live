import { CITY, DEMO_PASSWORD, api, button, demoEmail, el, field, link, saveSession, toast } from './common.js';
import { ICONS, locate, pinPicker, svg } from './map.js';
import { goHome } from './main.js';
import { dish } from './plates.js';

const ROLES = {
  customer: ['Order food', 'bag', 'Name', 'Create account'],
  restaurant: ['Run a restaurant', 'pot', 'Restaurant name', 'Add restaurant'],
  rider: ['Deliver orders', 'scooter', 'Name', 'Start riding'],
};

async function enter(s) {
  const me = await api('GET', '/api/me', s.token);
  saveSession({ ...s, name: me.name, lat: me.lat, lng: me.lng });
  toast(`Welcome, ${me.name}`);
  let next = null;
  try { next = sessionStorage.getItem('tomato.next'); sessionStorage.removeItem('tomato.next'); } catch { /* only a convenience */ }
  if (next && s.role === 'CUSTOMER') location.hash = next; else goHome(s.role);
}
export const signIn = (email, password) => api('POST', '/api/auth/login', null, { email, password });

const input = (name, type, autocomplete, more = {}) => el('input', { name, type, autocomplete, required: true, ...more });

export function accountPage(page, { args: [mode, wanted = 'customer'], meta }) {
  const box = el('div', { className: 'account-form' });
  page.className = 'account';
  page.append(box, el('aside', { className: 'account-art', attrs: { 'aria-hidden': 'true' } }, dish('Margherita Pizza', 'dish a'), dish('Veg Biryani', 'dish b'), dish('Garden Salad', 'dish c'), dish('Filter Coffee', 'dish d')));
  if (mode === 'login') login(box, meta); else signup(box, wanted);
}

function formWith(submitLabel, fields, send) {
  const error = el('p', { className: 'note error', attrs: { role: 'alert' } });
  const submit = el('button', { type: 'submit', className: 'primary wide', textContent: submitLabel });
  const form = el('form', {}, ...fields, error, submit);
  form.onsubmit = async (e) => {
    e.preventDefault();
    error.textContent = '';
    submit.disabled = true;
    try { await send(Object.fromEntries(new FormData(form))); } catch (err) { error.textContent = err.message; }
    submit.disabled = false;
  };
  return form;
}

function login(box, meta) {
  box.append(el('h1', { textContent: 'Sign in' }),
    formWith('Sign in', [field('Email', input('email', 'email', 'username')), field('Password', input('password', 'password', 'current-password'))],
      async (f) => enter(await signIn(f.email, f.password))),
    el('p', { className: 'switch' }, 'New here? ', link('Create an account', '#/signup')));
  if (!meta.demo_data_enabled) return;
  const demo = (label, glyph, who) => {
    const b = button('', 'demo', async () => enter(await signIn(demoEmail(who), DEMO_PASSWORD)));
    b.append(el('span', { innerHTML: svg(ICONS[glyph], 22) }), label);
    return b;
  };
  box.append(el('section', { className: 'demos' }, el('h2', { textContent: 'Just looking around?' }), el('p', { textContent: 'Open a shared demo account. No password needed.' }),
    el('div', {}, demo('Customer', 'bag', 'customer'), demo('Restaurant', 'pot', 'Dosa Junction'), demo('Rider', 'scooter', 'rider'))));
}

function signup(box, role) {
  const [, , nameLabel, submit] = ROLES[role];
  const tabs = el('div', { className: 'segments', attrs: { role: 'group', 'aria-label': 'Account type' } }, ...Object.entries(ROLES).map(([key, [label, glyph]]) => {
    const a = el('a', { href: `#/signup/${key}` }, el('span', { innerHTML: svg(ICONS[glyph], 22) }), label);
    if (key === role) a.setAttribute('aria-current', 'true');
    return a;
  }));
  const fields = [field(nameLabel, input('name', 'text', role === 'restaurant' ? 'organization' : 'name', { maxLength: 100 })),
    field('Email', input('email', 'email', 'username')),
    field('Password', input('password', 'password', 'new-password', { minLength: 8, maxLength: 72 }), 'At least 8 characters')];
  let picker = null, mapBox = null;
  if (role === 'restaurant') {
    mapBox = el('div', { className: 'mini-map' });
    fields.push(field('Usual cooking time, in minutes', input('prep_minutes', 'number', 'off', { min: 1, max: 180, value: 15 })),
      el('div', { className: 'field' }, el('span', { textContent: 'Where riders collect the food' }), mapBox, el('small', { textContent: 'Drag the pin or click the map.' }),
        button('Use my location', 'small', async () => picker.set(await locate()))));
  }
  if (role === 'rider') fields.push(field('Orders you can carry at once', el('select', { name: 'capacity' }, ...[1, 2, 3, 4].map((n) => el('option', { value: n, textContent: n, selected: n === 2 })))));
  box.append(el('h1', { textContent: 'Create your account' }), tabs, formWith(submit, fields, async (f) => {
    const body = { role: role.toUpperCase(), name: f.name.trim(), email: f.email.trim(), password: f.password };
    if (picker) Object.assign(body, picker.get(), { prep_minutes: Number(f.prep_minutes) });
    if (role === 'rider') body.capacity = Number(f.capacity);
    await enter(await api('POST', '/api/auth/register', null, body));
  }), el('p', { className: 'switch' }, 'Already have an account? ', link('Sign in', '#/login')));
  if (mapBox) picker = pinPicker(mapBox, CITY, 'restaurant', 'Your restaurant');
}
