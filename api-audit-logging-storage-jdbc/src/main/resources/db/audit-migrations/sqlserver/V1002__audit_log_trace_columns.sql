IF COL_LENGTH('dbo.api_audit_log', 'trace_id') IS NULL
    ALTER TABLE dbo.api_audit_log ADD trace_id NVARCHAR(32) NULL;
IF COL_LENGTH('dbo.api_audit_log', 'span_id') IS NULL
    ALTER TABLE dbo.api_audit_log ADD span_id NVARCHAR(16) NULL;
