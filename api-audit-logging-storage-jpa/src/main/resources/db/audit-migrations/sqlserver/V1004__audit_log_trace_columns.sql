IF COL_LENGTH('api_audit_log', 'trace_id') IS NULL
    ALTER TABLE api_audit_log ADD trace_id NVARCHAR(32) NULL;
IF COL_LENGTH('api_audit_log', 'span_id') IS NULL
    ALTER TABLE api_audit_log ADD span_id NVARCHAR(16) NULL;
IF COL_LENGTH('api_audit_log', 'parent_span_id') IS NULL
    ALTER TABLE api_audit_log ADD parent_span_id NVARCHAR(16) NULL;
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'idx_audit_trace' AND object_id = OBJECT_ID('api_audit_log'))
    CREATE INDEX idx_audit_trace ON api_audit_log (trace_id);
