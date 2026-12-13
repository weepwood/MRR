-- Synthetic rollout control; never a Flyway migration.
CREATE TABLE app.mrr_test_w5_gate(
 singleton boolean PRIMARY KEY CHECK(singleton),
 mode text NOT NULL CHECK(mode IN ('OFF','ENFORCE')),
 profile text NOT NULL DEFAULT 'SCAN_ONLY' CHECK(profile IN ('SCAN_ONLY','EXTENDED')),
 latched boolean NOT NULL DEFAULT false,
 generation bigint NOT NULL DEFAULT 0 CHECK(generation>=0),
 CHECK(NOT latched OR mode='OFF')
);
INSERT INTO app.mrr_test_w5_gate(singleton,mode) VALUES(true,'OFF');
CREATE TABLE app.mrr_test_w5_transition(
 generation bigint PRIMARY KEY, mode text NOT NULL CHECK(mode IN ('OFF','ENFORCE')),
 latched boolean NOT NULL, reason text NOT NULL CHECK(reason IN ('APPROVED_ENABLE','MANUAL_OFF','HEALTH_UNAVAILABLE','EXECUTION_FAULT','APPROVED_RESET','APPROVED_GAP_RECOVERY'))
);
