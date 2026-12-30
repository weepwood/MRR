# Sourced by the disposable PG16 fixtures. pg_ctl parses -k as part of a shell command.
mrr_test_tmp() {
  local workspace parent
  workspace="$(cd -P "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd -P)" || return 1
  if [[ -f "$workspace/.mrr-local" && -d "$workspace/Source" ]]; then
    parent="$workspace/Cache/tmp"
    [[ ! -L "$workspace/Cache" ]] || return 1
  elif [[ -n "${MRR_CACHE_ROOT:-}" ]]; then
    parent="$MRR_CACHE_ROOT/tmp"
  else
    parent="${TMPDIR:-/tmp}"
    # Keep traditional short socket paths on hosts with long per-user temp paths.
    if [[ ! "$parent" =~ ^/[A-Za-z0-9_./-]+$ || ${#parent} -gt 58 ]]; then parent=/tmp; fi
  fi
  if [[ ! "$parent" =~ ^/[A-Za-z0-9_./-]+$ || "$parent/" == */../* || ${#parent} -gt 58 ||
        ! -d "$parent" || ! -w "$parent" || -L "$parent" && "$parent" != /tmp ]]; then
    echo 'MRR needs a writable, short PostgreSQL test directory' >&2
    return 1
  fi
  export TMPDIR="$parent"
}
mrr_test_tmp
