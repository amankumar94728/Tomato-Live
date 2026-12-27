import { DEMO_PASSWORD, api, demoEmail, sleep } from './common.js';
import { metersBetween, stepToward } from './map.js';

const SPEED = 60;

export function autopilot(order, restaurantName, view, say) {
  let on = true, kitchen = null, rider = null, pos = null;
  const memory = `tomato.pilot.${order.id}`;
  try { ({ rider, pos } = JSON.parse(sessionStorage.getItem(memory)) ?? { rider: null, pos: null }); } catch { }
  const move = (who, status) => api('POST', `/api/orders/${order.id}/status`, who.token, { status });

  async function step(n) {
    const v = view();
    if (v.status === 'PLACED' || v.status === 'ACCEPTED') {
      kitchen ??= await api('POST', '/api/auth/login', null, { email: demoEmail(restaurantName), password: DEMO_PASSWORD });
      say(v.status === 'PLACED' ? 'The restaurant is reading your order.' : 'The kitchen is cooking.');
      await sleep(v.status === 'PLACED' ? 2500 : 4000);
      if (on && view().status === v.status) await move(kitchen, v.status === 'PLACED' ? 'ACCEPTED' : 'READY');
      return;
    }
    if (v.rider && v.rider.id !== rider?.id) { say(`${v.rider.name} is a real rider account, so this page only watches.`); return; }
    if (!rider) {
      pos = { lat: order.pickup.lat - 0.0005, lng: order.pickup.lng + 0.0004 };
      rider = (await api('POST', '/api/eval/actors', null, { riders: 1, restaurants: 0, customers: 0, near: order.pickup, rider_capacity: 3 })).riders[0];
    }
    const target = !v.rider ? null : v.status === 'READY' ? order.pickup : order.drop;
    if (target) pos = stepToward(pos, target, SPEED);
    if (target || n % 5 === 0) await api('POST', `/api/riders/${rider.id}/location`, rider.token, pos);
    try { sessionStorage.setItem(memory, JSON.stringify({ rider, pos })); } catch { }
    if (!v.rider) {
      say('Asking the nearest rider.');
      for (const o of (await api('GET', `/api/riders/${rider.id}/offers`, rider.token)).offers) {
        await api('POST', `/api/riders/${rider.id}/offers/${o.offer_id}/${o.order_id === order.id ? 'accept' : 'reject'}`, rider.token);
      }
    } else {
      say(v.status === 'READY' ? 'The rider is heading to the restaurant.' : 'The rider is bringing your food.');
      if (metersBetween(pos, target) < 5) await move(rider, v.status === 'READY' ? 'PICKED_UP' : 'DELIVERED');
    }
  }
  (async () => {
    for (let n = 0; on && !['DELIVERED', 'CANCELLED'].includes(view().status); n++) {
      try { await step(n); } catch (e) { if (on && e.status !== 409) say(e.message); }
      await sleep(1000);
    }
  })();
  return { stop: () => { on = false; } };
}
