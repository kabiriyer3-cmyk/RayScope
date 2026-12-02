#!/usr/bin/env bash
# Posts the compile errors from build.log as a comment on the pull request when the check fails.
# Unlike ci/report.sh it opens no issue: the errors belong to the pull request they came from.
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

{
  echo "Проверка сборки не прошла для ${GITHUB_SHA:-?}"
  echo ""
  echo "${RUN_URL:-}"
  echo ""
  echo '```'
  if [ -f build.log ]; then
    grep -E "^e: |error:|ERROR|What went wrong|Could not|FAILED" build.log | head -n 100
  else
    echo "build.log not found (failed before the build step)"
  fi
  echo '```'
} > comment.md

gh pr comment "${PR_NUMBER:?PR_NUMBER not set}" --repo "${GITHUB_REPOSITORY}" --body-file comment.md
