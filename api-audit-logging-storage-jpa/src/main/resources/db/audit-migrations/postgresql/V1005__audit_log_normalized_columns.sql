ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS actor VARCHAR(255);
ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS action VARCHAR(255);
ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS resource TEXT;
ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS outcome VARCHAR(16);
CREATE INDEX IF NOT EXISTS idx_audit_outcome ON api_audit_log (outcome);
