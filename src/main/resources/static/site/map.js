/* Leaflet (global L) helpers shared by the website and the console. */
import { el } from './common.js';

export const svg = (body, size) => `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${body}</svg>`;
export const ICONS = {
  house: '<path d="M4 11l8-7 8 7v9h-5v-6H9v6H4z"/>',
  pot: '<path d="M5 10h14v6a4 4 0 0 1-4 4H9a4 4 0 0 1-4-4zM2 12h3M19 12h3M4 7h16M10 4h4"/>',
  scooter: '<circle cx="6" cy="17" r="2.500"/><circle cx="18" cy="17" r="2.500"/><path d="M8.500 17H13l2.500-6H18M14 5h3l1.500 9.500M3.500 14c0-2.500 2-4 4-4H12"/>',
  card: '<rect x="3" y="5" width="18" height="14" rx="2"/><path d="M3 10h18M7 15h3"/>',
  bag: '<path d="M5 8h14l-1 12H6zM9 8V7a3 3 0 0 1 6 0v1"/>',
};

export function addTiles(map) {
  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '© OpenStreetMap contributors' }).addTo(map);
}

export function makeMap(node, center, zoom = 14) {
  const map = L.map(node, { zoomControl: false }).setView([center.lat, center.lng], zoom);
  L.control.zoom({ position: 'bottomright' }).addTo(map);
  addTiles(map);
  return map;
}

/** html must be a constant from this file. Anything from the server goes in the label, which is set as text. */
export const icon = (kind, html = '') => L.divIcon({ className: '', html: `<div class="pin ${kind}">${html}</div>`, iconSize: [0, 0] });
export const PINS = {
  restaurant: () => icon('place', svg(ICONS.pot, 22)),
  home: () => icon('home', svg(ICONS.house, 22)),
  rider: () => icon('rider busy round', svg(ICONS.scooter, 20)),
};
export const marker = (layer, p, ico, label, options = {}) => L.marker([p.lat, p.lng], { icon: ico, alt: label, ...options })
  .bindTooltip(el('span', { textContent: label }), { direction: 'top', offset: [0, -20] }).addTo(layer);

/** Slides a marker to a new position. A zoom needs the jump, so the slide is dropped while one runs. */
export function glide(m, p) {
  const map = m._map;
  if (map && !map.tomatoGlide) {
    map.tomatoGlide = true;
    map.on('zoomstart', () => map.getContainer().querySelectorAll('.glide').forEach((n) => n.classList.remove('glide')));
  }
  if (map && !map._animatingZoom) m.getElement()?.classList.add('glide');
  m.setLatLng([p.lat, p.lng]);
}

export function metersBetween(a, b) {
  const rad = Math.PI / 180, h = Math.sin(((b.lat - a.lat) * rad) / 2) ** 2 + Math.cos(a.lat * rad) * Math.cos(b.lat * rad) * Math.sin(((b.lng - a.lng) * rad) / 2) ** 2;
  return 12_742_000 * Math.asin(Math.sqrt(h));
}
export function stepToward(a, b, meters) {
  const d = metersBetween(a, b);
  if (d <= meters) return { lat: b.lat, lng: b.lng };
  return { lat: a.lat + ((b.lat - a.lat) * meters) / d, lng: a.lng + ((b.lng - a.lng) * meters) / d };
}

export const locate = () => new Promise((resolve, reject) => {
  if (!navigator.geolocation) return reject(new Error('This browser cannot share your location. Use the map instead.'));
  navigator.geolocation.getCurrentPosition((p) => resolve({ lat: p.coords.latitude, lng: p.coords.longitude }),
    () => reject(new Error('Your location is not available. Allow it in the browser, or use the map.')), { enableHighAccuracy: true, timeout: 10_000, maximumAge: 4000 });
});

/** A small map with one movable pin. Returns { get, map }. */
export function pinPicker(node, start, kind, label, onMove = () => {}) {
  let at = { lat: start.lat, lng: start.lng };
  const map = makeMap(node, at, 14);
  const pin = marker(map, at, PINS[kind](), label, { draggable: true });
  const set = (p, center) => { at = { lat: p.lat, lng: p.lng }; pin.setLatLng([p.lat, p.lng]); if (center) map.setView([p.lat, p.lng]); onMove(at); };
  map.on('click', (e) => set(e.latlng.wrap()));
  pin.on('dragend', () => set(pin.getLatLng().wrap()));
  return { get: () => at, set: (p) => set(p, true), map };
}
