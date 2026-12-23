-- cce-edge: copied into the edge's own migrations (C-4). The lines down to the end of this
-- header are the only addition; everything after them is the source, unchanged.
-- Source: cce-matcher-service ccde136afcc2b0d667d3f2d7fe7a693e6d3b21c6 src/main/resources/db/migration/V5__sla_due_order_index.sql
-- cce-edge: CREATE INDEX CONCURRENTLY cannot run inside a transaction, and waits for every open
-- transaction to end. So the edge runs Flyway with mixed = true, as the matcher does, and also with
-- postgresql.transactional.lock = false: otherwise Flyway's own lock holds a transaction open and
-- this migration waits for it forever.
-- cce-edge: end of header

-- ==============================================================================
-- CCE Matcher Service — order-friendly index for the Step SLA Service's fetch
-- ==============================================================================
-- Flyway Migration: V5
-- Database: PostgreSQL 16
--
-- The Step SLA Service's fetch now joins step_instance into the same query it uses to select due
-- step_sla_state_transition rows (fixing a race where two replicas could each claim a different row of
-- the same step and judge it concurrently — see that service's SlaTransitionFetchRepository). The join
-- makes the existing idx_sslt_due index (on next_attempt_at) less useful: the query orders by
-- process_by, so without an index on that column Postgres reads and sorts the whole unprocessed backlog
-- before applying the batch limit, and now also joins every one of those rows to step_instance before
-- sorting — a cost that grows with backlog size and, on a large step_instance table, can mean touching
-- more of it than fits in cache.
--
-- This index lets Postgres walk process_by in order directly, stopping after one batch instead of
-- scanning and sorting the backlog. It is unrelated to the correctness fix above — it corrects a
-- pre-existing performance characteristic of the fetch query, present regardless of the join — but the
-- two ship together because the join makes the query more sensitive to it, not less.
--
-- CREATE INDEX CONCURRENTLY is used deliberately: on a production-sized step_sla_state_transition table,
-- a plain CREATE INDEX takes a lock that blocks writes (Matcher's own inserts) for the build's duration.
-- CONCURRENTLY avoids that at the cost of a longer build and needing to run outside a transaction, which
-- is why this migration is marked non-transactional below.

CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_sslt_due_order
    ON step_sla_state_transition (process_by)
    WHERE is_processed = FALSE;
