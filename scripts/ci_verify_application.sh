#!/usr/bin/env bash
# Independent build directories within the checkout. Join every selected build before embedding.
set -euo pipefail
case "${FULL}:${FRONTEND}" in
  true:true|false:true|false:false) ;;
  *) echo "Invalid verification scope" >&2; exit 2 ;;
esac

verify_manager() {
  # Limit Go build fan-out while Maven and Vite share the runner.
  export GOMAXPROCS=2
  set -euo pipefail
  mkdir -p build/windows-manager
  export MRR_MANAGER_TEMPLATES="$PWD/deploy/windows/templates"
  export MRR_MANAGER_TEST_MANIFEST="$PWD/build/windows-manager/test-manifest.json"
  python scripts/release_baseline.py manifest --git-commit "${SOURCE_SHA}" --build-time "${MRR_BUILD_TIME}" --output "$MRR_MANAGER_TEST_MANIFEST"
  cd deploy/windows-manager
  npm ci --ignore-scripts --no-audit --no-fund
  npm run build
  go mod download
  go mod verify
  # Independent pinned downloads. Join both before vet, tests or packaging.
  go run build.go --prepare-webview2 &
  webview_pid=$!
  go run build.go --prepare-postgres &
  postgres_pid=$!
  webview_status=0
  postgres_status=0
  wait "$webview_pid" || webview_status=$?
  wait "$postgres_pid" || postgres_status=$?
  test "$webview_status" -eq 0
  test "$postgres_status" -eq 0
  go vet ./...
  GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go vet -tags desktop,production,wv2runtime.error ./...
  go test -count=1 -race ./...
  MRR_MANAGER_RELEASE="${PRODUCT_VERSION}@${SOURCE_SHA}" go run build.go ../../build/windows-manager/MRR-Manager.exe
  python licenses.py ../../build/windows-manager/MRR-Manager-LICENSES.txt
  echo "Manager verification: ${SECONDS}s"
}

verify_backend() {
  cd backend-repo
  local verify_args=(-Pci-isolated-it -Dmrr.ci.portPrefix=543 -Dmrr.ci.forks=4)
  if [ "${FULL}" != true ]; then
    verify_args+=(-Djacoco.skip=true)
  fi
  MAVEN_OPTS="${MAVEN_OPTS:-} -XX:TieredStopAtLevel=1" bash ./mvnw -B -ntp --ignore-transitive-repositories -Drevision="${PRODUCT_VERSION}" clean verify -Dlocal.config.exclude=true "${verify_args[@]}"
  python ../scripts/check_unit_execution.py --reports target/surefire-reports
  python ../scripts/check_test_execution.py --reports target/failsafe-reports --isolated-forks --fork-count 4
  if [ "${FULL}" = true ]; then
    python ../scripts/jacoco_coverage.py --line-floor backend-unit --xml target/site/jacoco/jacoco.xml --baseline ../quality/coverage-baseline.json --fail-on-regression --github-summary "${GITHUB_STEP_SUMMARY}"
    python ../scripts/jacoco_coverage.py --line-floor backend-combined --xml target/site/jacoco-combined/jacoco.xml --baseline ../quality/coverage-baseline.json --fail-on-regression
  fi
  echo "Backend verification: ${SECONDS}s"
}

verify_frontend() {
  cd frontend-fantastic-admin
  pnpm install --frozen-lockfile
  if [ "${FULL}" = true ]; then
    pnpm test:coverage --maxWorkers=2
    python ../scripts/vitest_coverage.py --line-floor frontend --summary coverage/coverage-summary.json --baseline ../quality/frontend-coverage-baseline.json --fail-on-regression --github-summary "${RUNNER_TEMP}/frontend-coverage.md"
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
manager_status=0
if [ "$FULL" = true ]; then
  verify_manager > "${RUNNER_TEMP}/manager-build.log" 2>&1 &
  manager_pid=$!
fi
backend_status=0
frontend_status=0
wait "$backend_pid" || backend_status=$?
wait "$frontend_pid" || frontend_status=$?
if [ "$FULL" = true ]; then
  wait "$manager_pid" || manager_status=$?
  echo '::group::Manager verification'
  cat "${RUNNER_TEMP}/manager-build.log"
  echo '::endgroup::'
fi
echo '::group::Frontend verification'
cat "${RUNNER_TEMP}/frontend-build.log"
echo '::endgroup::'
if [ -f "${RUNNER_TEMP}/frontend-coverage.md" ]; then
  cat "${RUNNER_TEMP}/frontend-coverage.md" >> "$GITHUB_STEP_SUMMARY"
fi
echo "Backend exit: $backend_status, frontend exit: $frontend_status, manager exit: $manager_status"
test "$backend_status" -eq 0
test "$frontend_status" -eq 0
test "$manager_status" -eq 0
