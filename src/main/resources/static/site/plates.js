/* Dishes drawn from above, so every restaurant has a picture without uploading any. All strings here are constants. */
const plate = (food) => `<svg viewBox="0 0 120 120" aria-hidden="true"><circle cx="60" cy="62" r="56" fill="#000" opacity=".1"/><circle cx="60" cy="60" r="56" fill="#fffdf8"/><circle cx="60" cy="60" r="45" fill="#f1ece1"/>${food}</svg>`;
const bowl = (rim, fill, food) => `<svg viewBox="0 0 120 120" aria-hidden="true"><circle cx="60" cy="63" r="54" fill="#000" opacity=".1"/><circle cx="60" cy="60" r="54" fill="${rim}"/><circle cx="60" cy="60" r="45" fill="${fill}"/>${food}</svg>`;
const ring = (n, r, draw, turn = 0) => Array.from({ length: n }, (_, i) => { const a = turn + (i * 2 * Math.PI) / n; return draw((60 + r * Math.cos(a)).toFixed(1), (60 + r * Math.sin(a)).toFixed(1), Math.round((a * 180) / Math.PI)); }).join('');
const leaf = (x, y, a, c = '#3f8f4f') => `<ellipse cx="${x}" cy="${y}" rx="6.500" ry="3" fill="${c}" transform="rotate(${a + 40} ${x} ${y})"/>`;
const grain = (x, y, a, c) => `<rect x="${x - 4}" y="${y - 1.2}" width="8" height="2.600" rx="1.300" fill="${c}" transform="rotate(${a * 1.7} ${x} ${y})"/>`;
const small = (x, y, c) => `<circle cx="${x}" cy="${y}" r="12" fill="#d8d2c4"/><circle cx="${x}" cy="${y}" r="9" fill="${c}"/>`;
const cup = (c, foam) => plate(`<circle cx="60" cy="60" r="33" fill="#fff"/><rect x="88" y="54" width="22" height="12" rx="6" fill="#fff"/><circle cx="60" cy="60" r="27" fill="${c}"/>${foam}`);

const PLATES = {
  pizza: plate(`<circle cx="60" cy="60" r="43" fill="#d9964a"/><circle cx="60" cy="60" r="37" fill="#d8452a"/><circle cx="60" cy="60" r="34" fill="#f6cf6a"/>${ring(6, 21, (x, y) => `<circle cx="${x}" cy="${y}" r="7" fill="#c9311a"/>`)}${ring(5, 28, (x, y, a) => leaf(x, y, a), 0.5)}${leaf(60, 60, 0)}<path d="M60 60L60 17M60 60L97 81M60 60L23 81" stroke="#b97a35" stroke-width="1.500"/>`),
  dosa: plate(`<path d="M22 74L90 30Q101 36 98 50L36 90Q24 88 22 74Z" fill="#d98b37"/><path d="M22 74L90 30Q95 32 97 38L30 84Q24 82 22 74Z" fill="#f0b45c"/><path d="M40 68l8-5M56 58l8-5M72 47l8-5" stroke="#b96d22" stroke-width="2.500" stroke-linecap="round"/>${small(42, 36, '#f7f4e6')}${small(80, 82, '#e2632d')}`),
  idli: plate(`${ring(3, 19, (x, y) => `<circle cx="${x}" cy="${y}" r="16" fill="#fff"/><circle cx="${x}" cy="${y}" r="11" fill="#f7f3e8"/>`)}${small(60, 60, '#e2632d')}`),
  vada: plate(ring(3, 20, (x, y) => `<circle cx="${x}" cy="${y}" r="17" fill="#b96d22"/><circle cx="${x}" cy="${y}" r="13" fill="#d58a35"/><circle cx="${x}" cy="${y}" r="5" fill="#f1ece1"/>`)),
  biryani: bowl('#7a2d17', '#f2b84b', `${ring(16, 36, (x, y, a) => grain(x, y, a, '#fff3cf'))}${ring(12, 24, (x, y, a) => grain(x, y, a + 30, '#fff3cf'), 0.2)}${ring(3, 15, (x, y) => `<ellipse cx="${x}" cy="${y}" rx="10" ry="8" fill="#a4481d"/>`)}${ring(4, 29, (x, y, a) => leaf(x, y, a), 0.6)}`),
  rice: bowl('#2f6f8f', '#fbf7ea', `${ring(16, 35, (x, y, a) => grain(x, y, a, '#e6dcc0'))}${ring(12, 22, (x, y, a) => grain(x, y, a + 20, '#e6dcc0'))}${ring(5, 27, (x, y) => `<circle cx="${x}" cy="${y}" r="3.500" fill="#e2772d"/>`, 0.3)}${ring(4, 15, (x, y, a) => leaf(x, y, a))}`),
  curry: bowl('#24483a', '#d9571f', `<path d="M34 66Q48 40 66 54T88 50" stroke="#fbe3c0" stroke-width="5" fill="none" stroke-linecap="round"/>${ring(5, 21, (x, y, a) => `<rect x="${x - 7}" y="${y - 7}" width="14" height="14" rx="3" fill="#fff1d6" transform="rotate(${a} ${x} ${y})"/>`, 0.4)}${leaf(60, 60, 0)}${leaf(66, 66, 70)}`),
  naan: plate('<path d="M60 18C82 30 96 58 86 80C78 98 42 98 34 80C24 58 38 30 60 18Z" fill="#e8bd78"/><circle cx="50" cy="52" r="6" fill="#b97a35"/><circle cx="70" cy="64" r="7" fill="#b97a35"/><circle cx="54" cy="80" r="5" fill="#b97a35"/><circle cx="63" cy="38" r="4" fill="#b97a35"/>'),
  noodles: bowl('#1f3f63', '#f0c057', `${[36, 28, 20, 12].map((r, i) => `<circle cx="${60 + (i % 2) * 3}" cy="${60 - (i % 2) * 3}" r="${r}" fill="none" stroke="#c98a24" stroke-width="3"/>`).join('')}${ring(6, 26, (x, y, a) => leaf(x, y, a))}${ring(4, 18, (x, y, a) => `<rect x="${x - 7}" y="${y - 2.5}" width="14" height="5" rx="2.500" fill="#d8452a" transform="rotate(${a} ${x} ${y})"/>`, 0.7)}`),
  salad: bowl('#e9dcc3', '#6cab4f', `${ring(9, 31, (x, y, a) => `<ellipse cx="${x}" cy="${y}" rx="13" ry="8" fill="${a % 80 ? '#4f9340' : '#8cc766'}" transform="rotate(${a} ${x} ${y})"/>`)}${ring(5, 18, (x, y) => `<circle cx="${x}" cy="${y}" r="7" fill="#d8452a"/><circle cx="${x}" cy="${y}" r="4" fill="#f08a6c"/>`, 0.4)}<circle cx="60" cy="60" r="7" fill="#fff6dc"/>`),
  burger: plate(`<circle cx="60" cy="60" r="37" fill="#5f9e46"/><circle cx="60" cy="60" r="33" fill="#b9682a"/><circle cx="58" cy="57" r="27" fill="#d58a3d"/>${ring(8, 19, (x, y, a) => `<ellipse cx="${x}" cy="${y}" rx="3" ry="1.800" fill="#fff1d6" transform="rotate(${a} ${x} ${y})"/>`)}${ring(3, 8, (x, y, a) => `<ellipse cx="${x}" cy="${y}" rx="3" ry="1.800" fill="#fff1d6" transform="rotate(${a} ${x} ${y})"/>`)}`),
  coffee: cup('#6b3f22', '<path d="M60 42C74 42 74 60 60 76C46 60 46 42 60 42Z" fill="#e9cfa8"/><path d="M60 44V72" stroke="#6b3f22" stroke-width="2"/>'),
  tea: cup('#d98324', '<circle cx="60" cy="60" r="13" fill="#f8d64f"/><circle cx="60" cy="60" r="10" fill="#fdeb9a"/><path d="M60 50V70M50 60H70M53 53L67 67M67 53L53 67" stroke="#f8d64f" stroke-width="2"/>'),
  raita: bowl('#c9a063', '#fbfaf3', `${ring(7, 24, (x, y) => `<circle cx="${x}" cy="${y}" r="6" fill="#a9d18a"/><circle cx="${x}" cy="${y}" r="3" fill="#dff0cf"/>`)}${leaf(60, 58, 10)}`),
  sweet: bowl('#e9dcc3', '#e6a03c', ring(3, 17, (x, y) => `<circle cx="${x}" cy="${y}" r="15" fill="#7d3413"/><circle cx="${x - 4}" cy="${y - 4}" r="5" fill="#a9532a"/>`)),
  cake: plate(`<rect x="32" y="34" width="56" height="52" rx="6" fill="#f3e2c4"/><rect x="32" y="34" width="56" height="52" rx="6" fill="#5d3420" opacity=".88"/>${ring(4, 16, (x, y) => `<circle cx="${x}" cy="${y}" r="6" fill="#f6ead2"/>`, 0.78)}${leaf(60, 60, 0)}`),
  thali: plate(`${ring(5, 28, (x, y, a) => `<circle cx="${x}" cy="${y}" r="13" fill="#d8d2c4"/><circle cx="${x}" cy="${y}" r="10" fill="${['#d9571f', '#f2b84b', '#6cab4f', '#7d3413', '#fbfaf3'][Math.round((a + 360) / 72) % 5]}"/>`)}<circle cx="60" cy="60" r="13" fill="#fbf7ea"/>`),
};
const WORDS = [[/pizza/i, 'pizza'], [/dosa|uttapam|roll|wrap|crepe/i, 'dosa'], [/idli|momo|dumpling/i, 'idli'], [/vada|doughnut|donut|fritter/i, 'vada'], [/biryani|pulao/i, 'biryani'],
  [/noodle|chow|pasta|spaghetti|ramen/i, 'noodles'], [/burger|sandwich|\bbun\b/i, 'burger'], [/coffee|latte|cappuccino|mocha/i, 'coffee'], [/tea|chai|lemon|soda|juice/i, 'tea'],
  [/salad/i, 'salad'], [/raita|curd|lassi|yogh?urt/i, 'raita'], [/jamun|meetha|rasgulla|halwa|kheer|sweet/i, 'sweet'], [/tiramisu|cake|mousse|brownie|ice cream|dessert/i, 'cake'],
  [/naan|roti|bread|paratha|kulcha|toast/i, 'naan'], [/rice/i, 'rice'], [/curry|paneer|masala|dal|soup|manchurian|gravy|korma/i, 'curry']];

export const dishKind = (name) => WORDS.find(([re]) => re.test(name))?.[1] ?? 'thali';
export function dish(name, className = 'dish') {
  const box = document.createElement('span');
  box.className = className;
  box.innerHTML = PLATES[dishKind(name)];
  return box;
}
// What a kitchen is known for comes before its sides and drinks.
const MAINS = ['pizza', 'dosa', 'biryani', 'burger', 'noodles', 'idli', 'thali', 'curry', 'rice'];
const rank = (name) => (MAINS.indexOf(dishKind(name)) + 99) % 99;
/** Two dishes that look different from each other, for a restaurant's cover. */
export function coverDishes(all) {
  const names = [...all].sort((a, b) => rank(a) - rank(b));
  const first = names[0], other = names.find((n) => dishKind(n) !== dishKind(first));
  return [first, other].filter(Boolean).map((n) => dish(n));
}
