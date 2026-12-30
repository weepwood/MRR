-- Keep the existing date and index semantics. EXCEPTION opens a subtransaction
-- and is illegal inside a parallel query, even when every input is valid.
CREATE OR REPLACE FUNCTION app.try_parse_date(p_value text)
RETURNS date
LANGUAGE plpgsql
-- Avoid overpricing a validated date. A lower estimate can still favor the
-- expression index over a whole-table parse for broad date aggregations.
IMMUTABLE STRICT PARALLEL SAFE COST 50
AS $$
DECLARE
    value text := btrim(p_value);
    parts text[];
    y integer;
    m integer;
    d integer;
BEGIN
    -- Fixed-width imports are common. Only cast validated ASCII digits.
    IF length(value) = 10 AND
       translate(value, '0123456789-/', '0000000000--') COLLATE "C" = '0000-00-00' THEN
        y := left(value, 4)::integer;
        m := substr(value, 6, 2)::integer;
        d := right(value, 2)::integer;
    ELSE
        parts := regexp_match(value COLLATE "C", '^([0-9]{4})[-/]([0-9]{1,2})[-/]([0-9]{1,2})$');
        IF parts IS NULL THEN RETURN NULL; END IF;
        y := parts[1]::integer;
        m := parts[2]::integer;
        d := parts[3]::integer;
    END IF;
    IF y = 0 OR m NOT BETWEEN 1 AND 12 OR d NOT BETWEEN 1 AND 31 THEN
        RETURN NULL;
    END IF;
    IF d > 28 THEN
        IF m = 2 AND (d > 29 OR y % 4 <> 0 OR (y % 100 = 0 AND y % 400 <> 0)) THEN
            RETURN NULL;
        END IF;
        IF d = 31 AND m IN (4, 6, 9, 11) THEN RETURN NULL; END IF;
    END IF;
    RETURN make_date(y, m, d);
END;
$$;
