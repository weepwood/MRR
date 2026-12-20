#!/usr/bin/env bash
# Only the two independent builds run concurrently. Embedding needs both.
set -euo pipefail
case "${FULL}:${FRONTEND}" in
  true:true|false:true|false:false) ;;
  *) echo "Invalid verification scope" >&2; exit 2 ;;
esac

verify_backend() {
  cd backend-repo
  local verify_args=(-Pci-isolated-it -Dmrr.ci.portPrefix=543)
  if [ "${FULL}" != true ]; then
    verify_args+=(-Djacoco.skip=true)
  fi
  bash ./mvnw -B -ntp -Drevision="${PRODUCT_VERSION}" clean verify -Dlocal.config.exclude=true "${verify_args[@]}"
  python ../scripts/check_test_execution.py --reports target/failsafe-reports --isolated-forks
  if [ "${FULL}" = true ]; then
    python ../scripts/jacoco_coverage.py --xml target/site/jacoco/jacoco.xml --baseline ../quality/coverage-baseline.json --fail-on-regression --github-summary "${GITHUB_STEP_SUMMARY}"
    python ../scripts/jacoco_coverage.py --xml target/site/jacoco-combined/jacoco.xml --baseline ../quality/coverage-baseline.json --fail-on-regression
  fi
  echo "Backend verification: ${SECONDS}s"
}

verify_frontend() {
  cd frontend-fantastic-admin
  pnpm install --frozen-lockfile
  if [ "${FULL}" = true ]; then
    pnpm test:coverage --maxWorkers=2
    python ../scripts/vitest_coverage.py --summary coverage/coverage-summary.json --baseline ../quality/frontend-coverage-baseline.json --fail-on-regression --github-summary "${RUNNER_TEMP}/frontend-coverage.md"
  else
    pnpm test:run --maxWorkers=2
  fi
  # The production command includes vue-tsc -b.
  pnpm build
  pnpm test:compat:chrome86
  echo "Frontend verification: ${SECONDS}s"
}

if [ "$FRONTEND" = false ]; then
  verify_backend
  exit 0
fi
verify_frontend > "${RUNNER_TEMP}/frontend-build.log" 2>&1 &
frontend_pid=$!
verify_backend &
backend_pid=$!
backend_status=0
frontend_status=0
wait "$backend_pid" || backend_status=$?
wait "$frontend_pid" || frontend_status=$?
echo '::group::Frontend verification'
cat "${RUNNER_TEMP}/frontend-build.log"
echo '::endgroup::'
if [ -f "${RUNNER_TEMP}/frontend-coverage.md" ]; then
  cat "${RUNNER_TEMP}/frontend-coverage.md" >> "$GITHUB_STEP_SUMMARY"
fi
echo "Backend exit: $backend_status, frontend exit: $frontend_status"
test "$backend_status" -eq 0 && test "$frontend_status" -eq 0
