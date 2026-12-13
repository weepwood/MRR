-- Synthetic-only, independently collected PostgreSQL permission rejection evidence.
CREATE TABLE app.mrr_test_w4_bypass_event(
 session_id text NOT NULL CHECK(session_id ~ '^[0-9a-f]+[.][0-9a-f]+$'),
 backend_pid integer NOT NULL CHECK(backend_pid>0),
 login_role text NOT NULL CHECK(login_role IN ('mrr_w4_direct','mrr_w4_legacy','mrr_w4_scheduler')),
 ordinal integer NOT NULL CHECK(ordinal>0),
 sqlstate text NOT NULL CHECK(sqlstate='42501'),
 PRIMARY KEY(session_id,ordinal)
);
