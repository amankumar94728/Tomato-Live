create table users (
  id            uuid primary key,
  role          text not null check (role in ('CUSTOMER','RESTAURANT','RIDER','ADMIN')),
  name          text not null,
  email         text unique,
  password_hash text,
  lat           double precision,
  lng           double precision,
  created_at    timestamptz not null default now()
);

create table restaurants (
  id           uuid primary key references users(id),
  name         text not null,
  lat          double precision not null,
  lng          double precision not null,
  prep_minutes int not null default 15 check (prep_minutes between 1 and 180)
);

create table menu_items (
  id            uuid primary key,
  restaurant_id uuid not null references restaurants(id),
  name          text not null,
  price         numeric(10,2) not null check (price > 0)
);
create unique index menu_items_name on menu_items (restaurant_id, lower(name));

-- Capacity lives in one row and is guarded by a CHECK, so even a bug in the
-- application cannot give a rider more orders than they can carry.
create table riders (
  id          uuid primary key references users(id),
  capacity    int not null check (capacity between 1 and 10),
  active_load int not null default 0 check (active_load >= 0),
  reserved    int not null default 0 check (reserved >= 0),
  constraint rider_within_capacity check (active_load + reserved <= capacity)
);

create table orders (
  id              uuid primary key,
  customer_id     uuid not null references users(id),
  restaurant_id   uuid not null references restaurants(id),
  rider_id        uuid references riders(id),
  status          text not null check (status in ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED')),
  payment_status  text not null check (payment_status in ('PENDING','PAID','FAILED','REFUND_PENDING')),
  total           numeric(12,2) not null check (total > 0),
  items           jsonb not null,
  pickup_lat      double precision not null,
  pickup_lng      double precision not null,
  drop_lat        double precision not null,
  drop_lng        double precision not null,
  drop_address    text,
  idempotency_key text not null,
  request_hash    text not null,
  version         int not null default 1,
  promised_at     timestamptz not null,
  placed_at       timestamptz not null default now(),
  paid_at         timestamptz,
  accepted_at     timestamptz,
  ready_at        timestamptz,
  assigned_at     timestamptz,
  picked_up_at    timestamptz,
  delivered_at    timestamptz,
  cancelled_at    timestamptz,
  unique (customer_id, idempotency_key),
  constraint moving_orders_have_a_rider check (status not in ('PICKED_UP','DELIVERED') or rider_id is not null)
);
create index orders_customer   on orders (customer_id, placed_at desc);
create index orders_restaurant on orders (restaurant_id, placed_at desc);
create index orders_rider_live on orders (rider_id) where status in ('READY','PICKED_UP');
create index orders_live       on orders (status, placed_at) where status not in ('DELIVERED','CANCELLED');

create table offers (
  id           uuid primary key,
  order_id     uuid not null references orders(id),
  rider_id     uuid not null references riders(id),
  status       text not null check (status in ('PENDING','ACCEPTED','EXPIRED','REJECTED','CANCELLED')),
  distance_m   int not null,
  batched      boolean not null default false,
  created_at   timestamptz not null default clock_timestamp(),
  expires_at   timestamptz not null,
  responded_at timestamptz
);
-- The database itself refuses a second open or accepted offer for an order.
create unique index one_open_offer_per_order     on offers (order_id) where status = 'PENDING';
create unique index one_accepted_offer_per_order on offers (order_id) where status = 'ACCEPTED';
create index offers_order         on offers (order_id);
create index offers_rider_pending on offers (rider_id) where status = 'PENDING';

-- Durable queue. Rows are claimed with FOR UPDATE SKIP LOCKED.
create table dispatch_jobs (
  order_id   uuid primary key references orders(id),
  run_at     timestamptz not null default clock_timestamp(),
  attempts   int not null default 0,
  created_at timestamptz not null default clock_timestamp()
);
create index dispatch_jobs_due on dispatch_jobs (run_at);

create table order_events (
  id         bigserial primary key,
  order_id   uuid not null references orders(id),
  type       text not null,
  actor_role text not null,
  actor_id   uuid,
  detail     text,
  created_at timestamptz not null default clock_timestamp()
);
create index order_events_order on order_events (order_id, id);

create table payment_events (
  id           text primary key,
  order_id     uuid not null references orders(id),
  type         text not null,
  amount       numeric(12,2),
  payload_hash text not null,
  outcome      text not null,
  received_at  timestamptz not null default now()
);
