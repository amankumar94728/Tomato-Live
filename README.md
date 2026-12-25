# Tomato Live

Order dispatch and live tracking backend for a food delivery city: 50,000 orders a day, the nearest free rider within seconds, and customers watching the rider move with a live ETA.

Java 17, Spring Boot, PostgreSQL, Redis. One deployable, clear modules.

![The storefront](docs/storefront.png)

![Following an order live](docs/tracking.png)

![Operations view during a simulation](docs/operations.png)

## Run it

No Docker or database needed. This starts embedded PostgreSQL and Redis and throws the data away on exit:

```sh
./scripts/dev.sh
```

| | |
|---|---|
| Website | http://localhost:8080 |
| Live demo and operations | http://localhost:8080/console.html |
| API docs | http://localhost:8080/docs |
| Admin | `admin@tomato.local` / `admin-password` |

With Docker: `docker compose up --build`.

```sh
./mvnw test                                       # integration tests on real Postgres and Redis
./scripts/simulate.sh                             # 200 orders, 100 moving riders, against localhost
./scripts/simulate.sh --url https://your-app --orders 300 --seconds 120
```

The simulator judges the server only by its HTTP answers, and tries to steal every offer with a second rider. It exits with status 1 on any double assignment, over-capacity rider or failed request.

## The website

Plain HTML, CSS and JavaScript modules in `src/main/resources/static`, served by the same app. It uses only the public API, and there is no build step.

| Account | What it can do |
|---|---|
| Customer | Search, cart, checkout with a map pin, live tracking, support chat, order history |
| Restaurant | Kitchen board from new to collected, menu editor, sales of the day |
| Rider | Go online, 30 second offers, pick up and deliver, by GPS or in practice mode |
| Admin | Operations dashboard |

With `DEMO_DATA_ENABLED=true` there are six sample restaurants, and the sign-in page opens a shared demo customer, restaurant or rider with one click. Orders at a sample restaurant can be played to the end with "Play the delivery", which acts as the kitchen and a rider through the same API.

## How it fits together

```
 customer / restaurant / rider apps                         payment provider
        |  HTTP                     ^ SSE                          | signed webhook
        v                           |                              v
 +-------------+   +----------------------+   +----------+   +-----------+
 |  Order API  |   |  Realtime gateway    |   | Rider    |   | Payments  |
 |  state      |   |  one stream per      |   | location |   | verify,   |
 |  machine    |   |  viewer, ETA         |   | ingest   |   | dedupe    |
 +------+------+   +----------^-----------+   +----+-----+   +-----+-----+
        |                     | pub/sub            | GEOADD        |
        | same transaction    +-------- Redis <----+               |
        v                                 | nearest riders         |
 +-----------------------------+   +------v----------+             |
 | PostgreSQL                  |<--| Dispatch worker |             |
 | orders, offers, riders,     |   | claims jobs with|             |
 | dispatch_jobs (the queue)   |-->| SKIP LOCKED     |             |
 +-----------------------------+<--+-----------------+-------------+
```

| Package | Job |
|---|---|
| `order` | Orders, state machine, idempotent creation |
| `payment` | Webhook verification and processing, mock provider |
| `rider` | Location pings, nearest-rider search, offline detection |
| `dispatch` | Queue, worker, offers, batching, surge |
| `tracking` | SSE gateway, ETA |
| `support` | Assistant, its tools, grounding check, delay classification |
| `ops` | Admin dashboard API |
| `eval` | Test hooks, sample data |
| `simulator` | Load simulator |

PostgreSQL is the source of truth. Redis holds only what can be rebuilt within seconds: live positions, rate-limit counters and pub/sub.

## Design questions

### How is double assignment prevented?

Four layers, each enough to stop the obvious race on its own:

1. **One worker per order.** A job is claimed with `SELECT ... FOR UPDATE SKIP LOCKED`, so parallel workers on any number of instances never handle the same order together.
2. **One lock per order.** Accept, decline, expiry, cancel and status changes all lock the order row first. Whoever comes second sees the result of the first.
3. **Slots are reserved when an offer is made**, with `UPDATE riders SET reserved = reserved + 1 WHERE active_load + reserved < capacity`. An accept only turns a reservation into load, so it cannot exceed capacity.
4. **The database refuses anyway.** Partial unique indexes allow one pending and one accepted offer per order. A `CHECK` constraint keeps `active_load + reserved <= capacity`.

Locks are always taken order first, then a single rider, which rules out deadlocks. An expiry and the next offer run in separate transactions for the same reason.

### What if a rider accepts after the timeout?

They get `409 OFFER_EXPIRED` and nothing changes. The check runs while holding the order lock and uses the database clock, so it does not depend on whether the worker has processed the expiry yet, or on clocks agreeing between servers. Accept and expiry at the same instant are serialised by the lock. Accepting the same offer twice returns the same success, so a retry on a bad connection is safe.

After a timeout the worker frees the slot and offers the order to the nearest rider who has not been asked. Riders who passed are asked again only when nobody else is left, after a 15 second pause.

### How do location writes scale?

A ping is one Lua script and one Redis round trip: `GEOADD`, `ZADD` last seen, `SET` last position, `PUBLISH`. PostgreSQL is never touched, and the JWT is verified without a lookup. Entries are overwritten in place, so memory grows with riders, not with pings. 3,000 riders pinging every 5 seconds is 600 writes a second, a small load for one Redis node. To grow further, split the keys by city.

Riders silent for 60 seconds are filtered out at search time, so nobody waits for cleanup, and a sweeper removes them every 5 seconds.

### Why a queue in PostgreSQL?

Marking an order READY and queueing its dispatch happen in one transaction, so an order cannot be ready but forgotten. If a worker dies, its lock disappears with the connection and another worker picks the job up. At 50,000 orders a day the peak is a few jobs a second.

## API

The full reference is at `/docs`. Errors always look like this:

```json
{"error": {"code": "ILLEGAL_TRANSITION", "message": "An order cannot go from PLACED to READY", "details": [], "request_id": "09d2b8de"}}
```

### Order lifecycle

| Move | Who | Condition |
|---|---|---|
| PLACED to ACCEPTED | restaurant | payment succeeded |
| ACCEPTED to READY | restaurant | |
| READY to PICKED_UP | assigned rider | |
| PICKED_UP to DELIVERED | assigned rider | |
| to CANCELLED | customer, restaurant | before READY |
| to CANCELLED | admin | before PICKED_UP |

An admin may make any legal move. Cancelling a paid order marks it `REFUND_PENDING`. Accepting an offer sets `rider_id`; the status stays READY until pickup.

`POST /api/orders` needs an `Idempotency-Key`. The first call returns 201, repeats return 200 with the same order, and the same key with a different body returns 422.

```json
{"restaurant_id": "...", "items": [{"name": "Masala Dosa", "qty": 2}], "drop": {"lat": 12.98, "lng": 77.60}}
```

Prices come from the restaurant's menu. Only while `EVAL_ENABLED` is on, items that are not on the menu are accepted at the sent price (or 100 when none is sent), because automated tests cannot know the menu.

### Live tracking

`GET /api/orders/:id/track` is a Server-Sent Events stream with `snapshot`, `status`, `location` and `eta` events. Every event carries the full state, so clients never merge partial updates. Send the token as a bearer header, or as `?access_token=` for browsers' `EventSource`.

```
event:location
data:{"order_id":"...","status":"PICKED_UP","rider":{"name":"Asha","lat":12.97,"lng":77.59,"online":true},"eta_seconds":412,"eta_minutes":7,"late":false,"rider_id":"...","latitude":12.97,"longitude":77.59,"eta":7}
```

`rider_id`, `latitude`, `longitude` and `eta` (minutes) repeat the nested values for clients that prefer a flat payload.

Pings travel through Redis pub/sub, so the rider and the customer may be connected to different instances. A refresh every 10 seconds keeps the ETA moving and repairs any missed message.

The ETA adds the kitchen time left, the rider's trip to the restaurant and the trip to the customer, including other stops on a batched route. It uses straight-line distance times 1.3 at 22 km/h, not a routing engine.

### Payments

`X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`

Forged, tampered or older than 5 minutes: 401. A repeated event id: 200 with `duplicate: true` and no effect, so the provider stops retrying. The same id with a different payload: 409. An amount that differs from the order total: 422.

### Support assistant

`POST /api/support/ask` with `{"question": "Why is it late?", "order_id": "..."}`. Claude chooses from three read-only tools bound to the caller, so no wording of a question can reach another customer's order. An invented status is prevented in three ways:

- `status`, `eta_minutes` and `delay_reason` in the reply come from the database, never from generated text.
- Text that claims a wrong status or an unknown time, or that was written without a lookup, is thrown away.
- In that case, and without an API key or during an outage, fixed templates answer from the same tools.

`answered_by` says which path was used. Delay reasons are classified by rules, comparing each stage with its time budget, so ops can check them (`GET /api/ops/delays`).

### Extra features

- **Batching.** A rider waiting at a restaurant is preferred for a second order from it when both drops are within 2 km of each other.
- **Surge awareness.** Waiting orders are compared with free rider slots nearby. In a surge the search radius doubles and batching is preferred more strongly.
- **Rate limiting.** Per user, or per IP when signed out, shared by all instances through Redis. Answers 429 with `Retry-After`.

## Deploy

`render.yaml` describes the app, PostgreSQL and Redis for Render: choose New, Blueprint, then this repository. Any host that runs a Dockerfile works.

| Variable | |
|---|---|
| `DATABASE_URL` | `postgres://...`, or use `JDBC_URL`, `DB_USER`, `DB_PASSWORD` |
| `REDIS_URL` | Redis 6.2 or newer |
| `JWT_SECRET` | Required, at least 32 characters |
| `WEBHOOK_SECRET` | Required. `whsec_aiopen_r2_test` for the evaluation |
| `EVAL_ENABLED` | `true` opens `/api/eval/actors`. Leave off in production |
| `MOCK_PAYMENTS_ENABLED` | `true` lets customers pay with the mock provider |
| `DEMO_DATA_ENABLED` | `true` adds sample restaurants and demo accounts with a public password. Never an admin |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Creates the admin at startup |
| `ANTHROPIC_API_KEY` | Optional. Turns on Claude for support answers |
| `ANTHROPIC_MODEL` | Default `claude-opus-5-6` |

The app does not start without `JWT_SECRET` and `WEBHOOK_SECRET`.

## Known limits

- If a rider goes silent after accepting, the order is flagged `RIDER_OFFLINE` for ops but not reassigned.
- Refunds are marked, not executed: there is no real payment provider behind the mock.
- Rider apps poll for offers; there is no push channel to riders.
