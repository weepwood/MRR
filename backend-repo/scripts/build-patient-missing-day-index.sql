-- Optional PG16 candidate only. Not run by Flyway or the application.
-- Review on an authorized copy, compare the missing-ID plan and check disk, WAL and lock budgets.
-- Never replace or drop the existing idx_patient_missing_date. Stop on a name conflict.
\set ON_ERROR_STOP on
SET lock_timeout = '5s';
SET statement_timeout = '2h';
CREATE INDEX CONCURRENTLY idx_patient_missing_day ON app.mr_patient
    (coalesce(ruyuan, app.try_parse_date(split_part(replace(btrim(admissiontime), 'T', ' '), ' ', 1))) DESC NULLS LAST, id DESC)
    WHERE nullif(btrim(idcard), '') IS NULL;
