ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS trace_id VARCHAR(32);
ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS span_id VARCHAR(16);
ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS parent_span_id VARCHAR(16);
CREATE INDEX IF NOT EXISTS idx_audit_trace ON api_audit_log (trace_id);
