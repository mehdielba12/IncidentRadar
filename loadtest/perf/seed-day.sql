-- One day of realistic traffic, ending :day days before now (psql -v day=0 for the last 24 hours).
--
-- 10 services, 46 requests/s in total (~4 million rows a day). Every request carries a request id, as
-- client-spring sends it. Calls nest like a real shop:
--   gateway (10/s) → commandes (5/s) → catalogue (5/s) and paiements (2/s)
--   panier (8/s) → stock (4/s)
--   recherche, comptes, notifications, livraison: no calls
-- A caller's request always encloses the requests it makes (starts before, ends after). 0.5 % of the
-- requests fail at random; on day 1, during 20 minutes 6 hours before its end, 40 % of the catalogue
-- calls fail and so do their callers (commandes, gateway): the incident replay and post-mortem use it.

\set ON_ERROR_STOP on

CREATE TEMP TABLE spec (name TEXT, per_second INT, prefix TEXT, start_ms INT, min_ms INT, max_ms INT, route TEXT);
INSERT INTO spec VALUES
    ('gateway',       10, 'g', 0,  70, 90, '/orders'),
    ('commandes',      5, 'g', 10, 45, 55, '/api/orders'),
    ('catalogue',      5, 'g', 20, 10, 30, '/api/products'),
    ('paiements',      2, 'g', 20,  5, 25, '/api/payments'),
    ('panier',         8, 'p', 0,  40, 60, '/api/cart'),
    ('stock',          4, 'p', 10, 10, 20, '/api/stock/{id}'),
    ('recherche',      6, 'r', 0,  20, 120, '/api/search'),
    ('comptes',        3, 'c', 0,  15, 40, '/api/accounts/{id}'),
    ('notifications',  2, 'n', 0,   5, 15, '/api/notifications'),
    ('livraison',      1, 'l', 0,  30, 80, '/api/deliveries/{id}');

-- With -v gap=1 instead: from the last stored request until now, so the data stays "live" before a measure.
\if :{?gap}
CREATE TEMP TABLE day_bounds AS
SELECT date_trunc('second', max(ts)) + interval '1 second' AS start_at, date_trunc('second', now()) AS end_at
FROM request_metrics;
\set day -1
\else
CREATE TEMP TABLE day_bounds AS
SELECT date_trunc('second', now()) - make_interval(days => :day + 1) AS start_at,
       date_trunc('second', now()) - make_interval(days => :day) AS end_at;
\endif

INSERT INTO request_metrics (service_id, event_id, ts, route, http_status, duration_ms, request_id)
SELECT s.id,
       gen_random_uuid(),
       t + make_interval(secs => (i * 90 + sp.start_ms + d) / 1000.0),
       sp.route,
       CASE
           WHEN sp.prefix = 'g' AND sp.name <> 'paiements' AND i < 5 AND failing.chain AND abs(hashtext(rid.req)) % 10 < 4
               THEN 500
           WHEN random() < 0.005 THEN 500
           ELSE 200
       END,
       d,
       rid.req
FROM day_bounds b
CROSS JOIN generate_series(b.start_at, b.end_at - interval '1 second', interval '1 second') AS t
CROSS JOIN spec sp
JOIN services s ON s.name = sp.name
CROSS JOIN LATERAL generate_series(0, sp.per_second - 1) AS i
CROSS JOIN LATERAL (SELECT sp.prefix || '-' || extract(epoch FROM t)::BIGINT || '-' || i AS req) AS rid
CROSS JOIN LATERAL (SELECT sp.min_ms + floor(random() * (sp.max_ms - sp.min_ms + 1))::INT AS d) AS dur
CROSS JOIN LATERAL (
    SELECT :day = 1 AND t >= b.end_at - interval '6 hours' AND t < b.end_at - interval '5 hours 40 minutes' AS chain
) AS failing;

-- Error logs for the failed requests (with their request id), and some INFO noise.
INSERT INTO log_events (service_id, event_id, ts, level, message, request_id)
SELECT m.service_id, gen_random_uuid(), m.ts, 'ERROR',
       CASE s.name WHEN 'catalogue' THEN 'Database timeout on products' ELSE 'Upstream call failed' END,
       m.request_id
FROM services s
CROSS JOIN day_bounds b
JOIN request_metrics m ON m.service_id = s.id AND m.ts >= b.start_at AND m.ts < b.end_at -- (service_id, ts) index
WHERE m.http_status >= 500;

INSERT INTO log_events (service_id, event_id, ts, level, message, request_id)
SELECT s.id, gen_random_uuid(), t, 'INFO', 'Cache refreshed for ' || s.name, NULL
FROM day_bounds b
CROSS JOIN generate_series(b.start_at, b.end_at - interval '1 second', interval '5 seconds') AS t
JOIN services s ON s.name IN ('catalogue', 'recherche');

-- A heartbeat every 15 s per service.
INSERT INTO heartbeats (service_id, event_id, ts)
SELECT s.id, gen_random_uuid(), t
FROM day_bounds b
CROSS JOIN generate_series(b.start_at, b.end_at - interval '1 second', interval '15 seconds') AS t
CROSS JOIN services s
WHERE s.name IN (SELECT name FROM spec);
