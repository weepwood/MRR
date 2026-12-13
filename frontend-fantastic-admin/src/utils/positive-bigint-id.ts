const MAX_BIGINT_ID = '9223372036854775807'

/** Validates a positive PostgreSQL bigint identifier without coercing JSON numbers. */
export function isPositiveBigintId(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9]\d{0,18}$/.test(value)
    && (value.length < MAX_BIGINT_ID.length || value <= MAX_BIGINT_ID)
}
