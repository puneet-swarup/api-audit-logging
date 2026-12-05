DECLARE
  column_count NUMBER;
BEGIN
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'TRACE_ID';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD trace_id VARCHAR2(32)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'SPAN_ID';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD span_id VARCHAR2(16)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'PARENT_SPAN_ID';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD parent_span_id VARCHAR2(16)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_indexes WHERE table_name = 'API_AUDIT_LOG' AND index_name = 'IDX_AUDIT_TRACE';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'CREATE INDEX idx_audit_trace ON api_audit_log (trace_id)'; END IF;
END;
