ALTER TABLE risk_result ADD COLUMN unit TEXT;

UPDATE risk_result
SET unit = CASE measure
    WHEN 'VAR_99' THEN '${bookCurrency}'
    WHEN 'VAR_99_SENS' THEN '${bookCurrency}'
    WHEN 'ES_975' THEN '${bookCurrency}'
    WHEN 'ES_975_SENS' THEN '${bookCurrency}'
    WHEN 'ES_99' THEN '${bookCurrency}'
    WHEN 'BACKTEST_VAR' THEN '${bookCurrency}'
    WHEN 'SCENARIO_LOSS' THEN '${bookCurrency}'
    WHEN 'VAR_CONTRIBUTION' THEN '${bookCurrency}'
    WHEN 'PNL_GAP_MAX' THEN '${bookCurrency}'
    WHEN 'PNL_GAP_RMS' THEN '${bookCurrency}'
    WHEN 'STRESS_PNL' THEN '${bookCurrency}'
    WHEN 'STRESS_PNL_BY_BUCKET' THEN '${bookCurrency}'
    WHEN 'BACKTEST_EXCEPTIONS' THEN 'count'
    WHEN 'FLOOR_HITS' THEN 'count'
    WHEN 'KUPIEC_LR' THEN 'statistic'
    WHEN 'KUPIEC_PVALUE' THEN 'probability'
    WHEN 'MAX_HAZARD' THEN 'per_year'
    WHEN 'TRAFFIC_LIGHT' THEN 'code'
    ELSE NULL
END;

ALTER TABLE risk_result ALTER COLUMN unit SET NOT NULL;
