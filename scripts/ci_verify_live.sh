#!/usr/bin/env bash
# Run independent documentation and live checks before packaging.
set -euo pipefail
[[ $# -gt 0 && ( "$FULL" == true || "$FULL" == false ) ]] || exit 2

build_docs() {
  cd vitepress-doc
  export MRR_CHANGELOG_GITHUB=true MRR_CHANGELOG_BASE_BRANCH=main
  npm ci
  npm run docs:changelog:test
  npm run docs:build
  grep -R --fixed-strings "v${PRODUCT_VERSION}" .vitepress/dist-user >/dev/null
  grep -R --fixed-strings "v${PRODUCT_VERSION}" .vitepress/dist-internal >/dev/null
  echo "Documentation: ${SECONDS}s"
}

verify_live() {
  (
    cd frontend-fantastic-admin
    if [[ "$BROWSER_CACHE_HIT" == true ]]; then
      pnpm exec playwright install-deps chromium
      pnpm exec playwright install --only-shell chromium
    else
      pnpm exec playwright install --with-deps --only-shell chromium
    fi
  )
  "$@"
  echo "Browser setup and live checks: ${SECONDS}s"
}

if [[ "$FULL" == true ]]; then
  build_docs >"${RUNNER_TEMP}/candidate-docs.log" 2>&1 &
  docs_pid=$!
fi
unset GITHUB_TOKEN
verify_live "$@" &
live_pid=$!
live_status=0
docs_status=0
wait "$live_pid" || live_status=$?
if [[ "$FULL" == true ]]; then
  wait "$docs_pid" || docs_status=$?
  echo '::group::Candidate documentation'
  cat "${RUNNER_TEMP}/candidate-docs.log"
  echo '::endgroup::'
fi
echo "Live exit: $live_status, docs exit: $docs_status"
[[ "$live_status" == 0 && "$docs_status" == 0 ]]
