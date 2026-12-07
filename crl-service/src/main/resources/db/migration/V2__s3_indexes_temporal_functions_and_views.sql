-- Serves position/security joins in the sector CS01 and top-JTD views.
CREATE INDEX position_security_asof_idx ON position (security_id, as_of);
-- Serves as-of quote retrieval by date, then security.
CREATE INDEX cds_quote_asof_security_idx ON cds_quote (as_of, security_id);
-- Serves date-window scans across all FRED rating series.
CREATE INDEX spread_history_date_series_idx ON spread_history (date, series_id);

-- The exclusion constraint's GiST index serves this two-dimensional as-of lookup:
-- security id plus valid-date and recorded-time containment.
CREATE FUNCTION security_as_of(p_security_id TEXT, p_valid_at DATE, p_known_at TIMESTAMPTZ)
RETURNS TABLE (security_id TEXT, issuer_id TEXT, name TEXT, rating TEXT, sector TEXT,
               valid_from DATE, valid_to DATE, recorded_from TIMESTAMPTZ, recorded_to TIMESTAMPTZ)
LANGUAGE SQL STABLE AS $$
    SELECT s.security_id, s.issuer_id, s.name, s.rating, s.sector,
           s.valid_from, s.valid_to, s.recorded_from, s.recorded_to
    FROM security s
    WHERE s.security_id = p_security_id
      AND daterange(s.valid_from, s.valid_to, '[)') @> p_valid_at
      AND tstzrange(s.recorded_from, s.recorded_to, '[)') @> p_known_at
$$;

-- Pass the complete corrected valid-time timeline. Business fields are never
-- updated in place: old system-time versions close and corrected rows are inserted.
CREATE FUNCTION replace_security_timeline(p_security_id TEXT, p_versions JSONB)
RETURNS VOID LANGUAGE plpgsql AS $$
BEGIN
    IF p_versions IS NULL OR jsonb_typeof(p_versions) IS DISTINCT FROM 'array'
       OR jsonb_array_length(p_versions) = 0 THEN
        RAISE EXCEPTION 'p_versions must be a non-empty JSON array';
    END IF;
    UPDATE security SET recorded_to = now()
    WHERE security.security_id = p_security_id AND recorded_to = 'infinity'::timestamptz;
    INSERT INTO security (security_id, issuer_id, name, rating, sector, valid_from, valid_to, recorded_from, recorded_to)
    SELECT p_security_id, v.issuer_id, v.name, v.rating, v.sector,
           v.valid_from, v.valid_to, now(), 'infinity'::timestamptz
    FROM jsonb_to_recordset(p_versions) AS v(
        issuer_id TEXT, name TEXT, rating TEXT, sector TEXT, valid_from DATE, valid_to DATE);
END
$$;

-- These views resolve the security version valid at the position date and known now.
CREATE VIEW cs01_by_sector_bucket AS
SELECT rr.run_id, s.sector,
       CASE WHEN s.rating IN ('AAA', 'AA') THEN 'AA'
            WHEN s.rating = 'A' THEN 'A'
            WHEN s.rating = 'BBB' THEN 'BBB'
            WHEN s.rating = 'BB' THEN 'BB'
            WHEN s.rating = 'B' THEN 'B'
            ELSE 'CCC' END AS rating_bucket,
       rr.bucket AS tenor_bucket, SUM(rr.value) AS cs01
FROM risk_result rr
JOIN run r ON rr.run_id = r.run_id AND rr.attempt = r.attempt
JOIN position p ON rr.position_id = p.position_id
JOIN security s ON s.security_id = p.security_id
    AND daterange(s.valid_from, s.valid_to, '[)') @> p.as_of
    AND tstzrange(s.recorded_from, s.recorded_to, '[)') @> now()
WHERE r.status = 'SUCCEEDED' AND rr.measure = 'CS01'
GROUP BY rr.run_id, s.sector,
         CASE WHEN s.rating IN ('AAA', 'AA') THEN 'AA'
              WHEN s.rating = 'A' THEN 'A'
              WHEN s.rating = 'BBB' THEN 'BBB'
              WHEN s.rating = 'BB' THEN 'BB'
              WHEN s.rating = 'B' THEN 'B'
              ELSE 'CCC' END,
         rr.bucket;

CREATE VIEW top_10_jtd AS
SELECT run_id, position_id, book, sector, rating, jtd
FROM (
    SELECT rr.run_id, rr.position_id, p.book, s.sector, s.rating, rr.value AS jtd,
           row_number() OVER (PARTITION BY rr.run_id ORDER BY rr.value DESC) AS rank_in_run
    FROM risk_result rr
    JOIN run r ON rr.run_id = r.run_id AND rr.attempt = r.attempt
    JOIN position p ON rr.position_id = p.position_id
    JOIN security s ON s.security_id = p.security_id
        AND daterange(s.valid_from, s.valid_to, '[)') @> p.as_of
        AND tstzrange(s.recorded_from, s.recorded_to, '[)') @> now()
    WHERE r.status = 'SUCCEEDED' AND rr.measure = 'JTD' AND rr.bucket = 'ALL'
) ranked
WHERE rank_in_run <= 10;

CREATE VIEW var_contribution_by_bucket AS
SELECT rr.run_id, rr.bucket, SUM(rr.value) AS contribution
FROM risk_result rr
JOIN run r ON rr.run_id = r.run_id AND rr.attempt = r.attempt
WHERE r.status = 'SUCCEEDED' AND rr.measure = 'VAR_CONTRIBUTION'
GROUP BY rr.run_id, rr.bucket;
