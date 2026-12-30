# Sourced by disposable PG16 fixtures. Only the marked checkout opts in automatically.
mrr_test_tmp() {
  local source_dir workspace parent
  source_dir="$(CDPATH= cd -P "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd -P)" || return 1
  workspace="${source_dir%/*}"
  mrr_socket_parent=/tmp
  if [[ "${source_dir##*/}" == Source && -f "$workspace/.mrr-local" ]]; then
    parent="$workspace/Cache/tmp"
    [[ ! -L "$workspace/Cache" ]] || return 1
  elif [[ -n "${MRR_CACHE_ROOT:-}" ]]; then
    parent="$MRR_CACHE_ROOT/tmp"
  else
    # Without a workspace retain the original TMPDIR and short socket defaults.
    return 0
  fi
  # pg_ctl parses -k as part of a shell command.
  if [[ ! "$parent" =~ ^/[A-Za-z0-9_./-]+$ || "$parent/" == */../* || ${#parent} -gt 58 ||
        ! -d "$parent" || ! -w "$parent" || -L "$parent" ]]; then
    echo 'MRR needs a writable, short PostgreSQL test directory' >&2
    return 1
  fi
  mrr_socket_parent="$parent"
  export TMPDIR="$parent"
}
mrr_test_tmp
