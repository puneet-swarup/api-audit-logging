-- MySQL 8 does not support IF NOT EXISTS on ADD COLUMN; Flyway runs a versioned
-- migration exactly once, so the guard is unnecessary here.
ALTER TABLE api_audit_log ADD COLUMN trace_id VARCHAR(32);
ALTER TABLE api_audit_log ADD COLUMN span_id VARCHAR(16);
ALTER TABLE api_audit_log ADD COLUMN parent_span_id VARCHAR(16);
CREATE INDEX idx_audit_trace ON api_audit_log (trace_id);
