[CmdletBinding()]
param(
    [string]$DatabaseUrl = $env:SPRING_DATASOURCE_URL,
    [string]$DatabaseUser = $env:SPRING_DATASOURCE_USERNAME,
    [ValidateRange(1, 100000)]
    [int]$BatchSize = 10000,
    [ValidateRange(0, 2147483647)]
    [int]$StartAfterId = 0,
    [ValidateRange(0, 2147483647)]
    [int]$MaxBatches = 0
)

# Retain parameter binding for scheduled callers. Never open the database or
# report a successful no-op: the former writer could create unverified masters.
throw 'Legacy backfill retired. Use mrr-db/diagnostics/scan-link-census.sql and archive-link-coverage.sql on an approved read-only replica, then review repair orders.'
