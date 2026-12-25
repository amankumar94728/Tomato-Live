export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export async function api(method, path, token, body, headers = {}) {
  const res = await fetch(path, {
    method,
    headers: { ...(body ? { 'Content-Type': 'application/json' } : {}), ...(token ? { Authorization: `Bearer ${token}` } : {}), ...headers },
    body: body && JSON.stringify(body),
  });
  const data = await res.json().catch(() => null);
  if (!res.ok) {
    const e = data?.error, detail = e?.details?.map((d) => `${d.field.replaceAll('_', ' ')} ${d.message ?? ''}`.trim()).join(', ');
    throw Object.assign(new Error((detail || e?.message) ?? `Request failed (${res.status})`), { status: res.status, code: e?.code });
  }
  return data;
}

/** Builds a DOM node. Text always goes in as text, never as HTML; `attrs` sets attributes. */
export function el(tag, { attrs = {}, ...props } = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, v);
  node.append(...children.flat().filter((c) => c != null && c !== false));
  return node;
}

// --- browser storage (may be blocked, then the page simply forgets) ----------

export const load = (key) => { try { return JSON.parse(localStorage.getItem(key)); } catch { return null; } };
export const save = (key, value) => { try { value == null ? localStorage.removeItem(key) : localStorage.setItem(key, JSON.stringify(value)); } catch { /* private window */ } };

let current = load('tomato.session');
export const session = () => current;
export const saveSession = (s) => { current = s; save('tomato.session', s); };

/** An API call as the signed-in account. An expired session leads back to sign-in. */
export async function call(method, path, body, headers) {
  try {
    return await api(method, path, current?.token, body, headers);
  } catch (e) {
    if (e.status === 401 && current) { saveSession(null); location.hash = '#/login'; }
    throw e;
  }
}

/** Reads the tracking stream with fetch, so the token stays in a header. Reconnects until the order is over. */
export async function followOrder(id, token, signal, onEvent) {
  let over = false;
  while (!over && !signal.aborted) {
    try {
      const res = await fetch(`/api/orders/${id}/track`, { headers: { Authorization: `Bearer ${token}` }, signal });
      if ([401, 403, 404].includes(res.status)) return;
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
          if (!data || signal.aborted) continue;
          const view = JSON.parse(data);
          over = ['DELIVERED', 'CANCELLED'].includes(view.status);
          // A drawing mistake must not look like a lost connection.
          try { onEvent(view, event.match(/^event:(.*)$/m)?.[1].trim()); } catch (e) { console.error(e); }
        }
      }
    } catch {
      if (signal.aborted) return;
    }
    if (!over) await sleep(1000);
  }
}

// --- wording ----------------------------------------------------------------

export const money = (n) => `₹${Number(n).toLocaleString('en-IN', { maximumFractionDigits: 2 })}`;
export const STAGES = [['PLACED', 'Placed'], ['ACCEPTED', 'Cooking'], ['READY', 'Ready'], ['PICKED_UP', 'On the way'], ['DELIVERED', 'Delivered']];
export const STATUS = { ...Object.fromEntries(STAGES), CANCELLED: 'Cancelled' };
export const shortId = (id) => id.slice(0, 8);
export const itemList = (items) => items.map((i) => `${i.qty} × ${i.name}`).join(', ');
export const distance = (m) => (m < 950 ? `${Math.max(50, Math.round(m / 50) * 50)} m` : `${(m / 1000).toFixed(1)} km`);
export const plural = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;
export function ago(iso) {
  const min = Math.floor((Date.now() - new Date(iso)) / 60_000);
  return min < 1 ? 'Just now' : min < 60 ? `${min} min ago` : new Date(iso).toLocaleString([], { day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' });
}

// --- small UI pieces --------------------------------------------------------

export function toast(text, bad = false) {
  const box = document.getElementById('toast');
  box.textContent = text;
  box.className = bad ? 'show bad' : 'show';
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { box.className = ''; }, 4500);
}

/** A button that runs an async action once at a time and reports failure. */
export function button(label, className, action, props = {}) {
  const b = el('button', { type: 'button', className, textContent: label, ...props });
  b.onclick = async () => {
    b.disabled = true;
    try { await action(b); } catch (e) { toast(e.message, true); } finally { b.disabled = false; }
  };
  return b;
}

export function confirmBox(title, text, yes) {
  return new Promise((resolve) => {
    const box = el('dialog', { className: 'dialog' }, el('h2', { textContent: title }), el('p', { textContent: text }),
      el('form', { method: 'dialog' }, el('button', { value: '', textContent: 'Go back' }), el('button', { value: 'yes', className: 'primary', textContent: yes })));
    box.onclose = () => { resolve(box.returnValue === 'yes'); box.remove(); };
    document.body.append(box);
    box.showModal();
  });
}

export const field = (label, input, hint) => el('label', { className: 'field' }, el('span', { textContent: label }), input, hint ? el('small', { textContent: hint }) : null);
export const empty = (title, text, action) => el('div', { className: 'empty' }, el('h2', { textContent: title }), el('p', { textContent: text }), action);
export const link = (label, href, className = '') => el('a', { href, className, textContent: label });

/** Runs `task` now and every `ms`, never overlapping, until the returned function is called. */
export function every(ms, task) {
  let on = true;
  (async () => {
    for (let failing = false; on; await sleep(ms)) {
      try { await task(); failing = false; } catch (e) { if (on && !failing) toast(e.message, true); failing = true; }
    }
  })();
  return () => { on = false; };
}

/** Redraws a node only when its data changed, so focus and hover survive polling. */
export function drawWhenChanged(node, draw) {
  let last;
  return (data) => {
    const key = JSON.stringify(data);
    if (key === last) return;
    last = key;
    node.replaceChildren(...[draw(data)].flat().filter(Boolean));
  };
}

let restaurantsCache;
export function restaurants(fresh = false) {
  if (!restaurantsCache || fresh) {
    restaurantsCache = api('GET', '/api/restaurants');
    restaurantsCache.catch(() => { restaurantsCache = null; });
  }
  return restaurantsCache;
}
const names = new Map();
export function restaurantName(id) {
  if (!names.has(id)) names.set(id, api('GET', `/api/restaurants/${id}`).then((r) => r.restaurant.name, () => { names.delete(id); return 'Restaurant'; }));
  return names.get(id);
}
let metaCache;
export const meta = () => (metaCache ??= api('GET', '/api/meta').catch(() => { metaCache = null; return {}; }));

export const DEMO_PASSWORD = 'tomato-demo';
export const demoEmail = (name) => `${name.toLowerCase().replaceAll(' ', '-')}@demo.tomato.local`;
export const CITY = { lat: 12.3052, lng: 76.6552 };
