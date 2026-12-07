package com.api.audit.controller;

import java.util.Map;

/**
 * What a scan of recent audit records found.
 *
 * @param recordsScanned how many records were inspected
 * @param counts total identifiers found per kind
 * @param fields field name to the kinds found in it, so an operator knows which field to fix
 * @param truncated whether the scan stopped at the configured limit with more records available
 * @author Puneet Swarup
 */
public record PiiReport(
    int recordsScanned,
    Map<String, Integer> counts,
    Map<String, Map<String, Integer>> fields,
    boolean truncated) {}
