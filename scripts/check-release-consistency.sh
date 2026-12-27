#!/usr/bin/env bash
# Release consistency gate — run locally or in CI before tagging a release.
#
#   ./scripts/check-release-consistency.sh          # checks current version + HEAD tag (if any)
#   ./scripts/check-release-consistency.sh v1.1.8   # also verifies the tag matches versionName
#
# Enforces a single source of truth across build config, changelog, CI SDK
# packages, README badge, evidence matrix and release blockers.

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

FAILURES=0
CHECKS=0

pass() { CHECKS=$((CHECKS + 1)); printf '  [PASS] %s\n' "$*"; }
fail() { CHECKS=$((CHECKS + 1)); FAILURES=$((FAILURES + 1)); printf '  [FAIL] %s\n' "$*" >&2; }
section() { printf '\n== %s ==\n' "$*"; }

require_file() {
  if [[ -f "$1" ]]; then pass "file exists: $1"; else fail "missing file: $1"; fi
}

# ── 1. Single source of truth: build config ─────────────────────────────────

section "Build configuration"

BUILD_GRADLE="app/build.gradle.kts"
VERSION_CODE="$(awk -F'= ' '/^[[:space:]]*versionCode[[:space:]]*=/ {gsub(/[^0-9]/, "", $2); print $2; exit}' "$BUILD_GRADLE")"
VERSION_NAME="$(awk -F'"' '/^[[:space:]]*versionName[[:space:]]*=/ {print $2; exit}' "$BUILD_GRADLE")"
COMPILE_SDK="$(awk -F'= ' '/^[[:space:]]*compileSdk[[:space:]]*=/ {gsub(/[^0-9]/, "", $2); print $2; exit}' "$BUILD_GRADLE")"
NDK_VERSION="$(awk -F'"' '/^[[:space:]]*ndkVersion[[:space:]]*=/ {print $2; exit}' "$BUILD_GRADLE")"
CMAKE_VERSION="$(awk -F'"' '/^[[:space:]]*version[[:space:]]*=/ {print $2; exit}' "$BUILD_GRADLE" | head -1)"

[[ -n "$VERSION_CODE" && -n "$VERSION_NAME" ]] \
  && pass "versionCode=$VERSION_CODE versionName=$VERSION_NAME" \
  || fail "cannot read versionCode / versionName from $BUILD_GRADLE"

[[ "$VERSION_NAME" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]] \
  && pass "versionName is semver" \
  || fail "versionName '$VERSION_NAME' is not semver"

[[ -n "$COMPILE_SDK" && -n "$NDK_VERSION" && -n "$CMAKE_VERSION" ]] \
  && pass "compileSdk=$COMPILE_SDK ndk=$NDK_VERSION cmake=$CMAKE_VERSION" \
  || fail "cannot read compileSdk / ndkVersion / cmake version from $BUILD_GRADLE"

# ── 2. Changelog & tag ──────────────────────────────────────────────────────

section "Changelog and tag"

CHANGELOG="CHANGELOG.md"
if grep -Fq "## [${VERSION_NAME}]" "$CHANGELOG"; then
  pass "CHANGELOG has section [${VERSION_NAME}]"
else
  fail "CHANGELOG.md is missing section ## [${VERSION_NAME}]"
fi

if grep -q '^## \[Unreleased\]' "$CHANGELOG"; then
  pass "CHANGELOG has [Unreleased] section"
else
  fail "CHANGELOG.md is missing ## [Unreleased] section"
fi

TAG_ARG="${1:-}"
HEAD_TAGS="$(git tag --points-at HEAD 2>/dev/null || true)"
if [[ -n "$TAG_ARG" ]]; then
  [[ "$TAG_ARG" == "v${VERSION_NAME}" ]] \
    && pass "explicit tag $TAG_ARG matches versionName" \
    || fail "explicit tag $TAG_ARG does not match v${VERSION_NAME}"
elif [[ -n "$HEAD_TAGS" ]]; then
  if printf '%s\n' "$HEAD_TAGS" | grep -Fxq "v${VERSION_NAME}"; then
    pass "HEAD tag v${VERSION_NAME} matches versionName"
  else
    fail "HEAD has tag(s) [$(echo "$HEAD_TAGS" | tr '\n' ' ')] but versionName expects v${VERSION_NAME}"
  fi
else
  pass "HEAD is untagged (pre-release development)"
fi

# ── 3. CI / release SDK packages match build config ─────────────────────────

section "Workflow SDK package consistency"

for WF in .github/workflows/ci.yml .github/workflows/release.yml; do
  require_file "$WF"
  [[ -f "$WF" ]] || continue
  for PKG in "platforms;android-${COMPILE_SDK}.0" "ndk;${NDK_VERSION}" "cmake;${CMAKE_VERSION}"; do
    if grep -Fq "$PKG" "$WF"; then
      pass "$WF pins $PKG"
    else
      fail "$WF does not pin $PKG"
    fi
  done
done

# ── 4. README badges and toolchain catalog ──────────────────────────────────

section "README badges and version catalog"

CATALOG="gradle/libs.versions.toml"
KOTLIN_VERSION="$(awk -F'"' '/^kotlin[[:space:]]*=/ {print $2; exit}' "$CATALOG")"
AGP_VERSION="$(awk -F'"' '/^agp[[:space:]]*=/ {print $2; exit}' "$CATALOG")"
WRAPPER="gradle/wrapper/gradle-wrapper.properties"
GRADLE_VERSION="$(awk -F'gradle-' '/^distributionUrl=/ {split($2, a, "-"); print a[1]; exit}' "$WRAPPER")"

KOTLIN_BADGE_VERSION="${KOTLIN_VERSION%.*}"
if [[ -n "$KOTLIN_VERSION" ]] && (grep -Fq "Kotlin-${KOTLIN_VERSION}" README.md || grep -Fq "Kotlin-${KOTLIN_BADGE_VERSION}" README.md); then
  pass "README Kotlin badge matches catalog ($KOTLIN_VERSION / badge $KOTLIN_BADGE_VERSION)"
else
  fail "README Kotlin badge does not match catalog ($KOTLIN_VERSION)"
fi

[[ -n "$AGP_VERSION" && -n "$GRADLE_VERSION" ]] \
  && pass "toolchain: Gradle $GRADLE_VERSION / AGP $AGP_VERSION / Kotlin $KOTLIN_VERSION" \
  || fail "cannot resolve Gradle / AGP / Kotlin versions"

REMOTE_URL="$(git remote get-url origin 2>/dev/null || true)"
if [[ "$REMOTE_URL" =~ github\.com[:/]([^/]+)/([^/.]+)(\.git)?$ ]]; then
  OWNER="${BASH_REMATCH[1]}"
  REPO="${BASH_REMATCH[2]}"
  if grep -Fq "github/v/release/${OWNER}/${REPO}" README.md; then
    pass "README release badge points to ${OWNER}/${REPO}"
  else
    fail "README release badge does not point to ${OWNER}/${REPO}"
  fi
else
  fail "cannot parse GitHub origin remote: $REMOTE_URL"
fi

# ── 5. Evidence & open points ───────────────────────────────────────────────

section "Evidence matrix and open points"

EVIDENCE="docs/quality/EVIDENCE-MATRIX.md"
OPEN_POINTS="docs/quality/OPEN-POINTS.md"
BASELINE="docs/quality/STRUCTURE_BASELINE.txt"
for F in "$EVIDENCE" "$OPEN_POINTS" "$BASELINE"; do require_file "$F"; done

SHALLOW_CLONE="false"
if [[ "$(git rev-parse --is-shallow-repository 2>/dev/null || echo false)" == "true" ]]; then
  SHALLOW_CLONE="true"
fi

if [[ -f "$EVIDENCE" ]]; then
  SHAS="$(grep -oE '`[0-9a-f]{7}`|`[0-9a-f]{40}`' "$EVIDENCE" | tr -d '`' | sort -u || true)"
  if [[ -z "$SHAS" ]]; then
    fail "no commit references found in $EVIDENCE"
  else
    BAD=0
    UNRESOLVED=0
    while IFS= read -r SHA; do
      [[ -z "$SHA" ]] && continue
      if ! git cat-file -e "${SHA}^{commit}" 2>/dev/null; then
        if [[ "$SHALLOW_CLONE" == "true" ]]; then
          UNRESOLVED=$((UNRESOLVED + 1))
        else
          fail "evidence references unknown commit: $SHA"
          BAD=$((BAD + 1))
        fi
      fi
    done <<< "$SHAS"
    [[ "$BAD" -eq 0 ]] && pass "all evidence commit references exist in git history"
    [[ "$UNRESOLVED" -gt 0 ]] && printf '  [INFO] %d commit ref(s) not in shallow history; CI checkout uses fetch-depth: 0\n' "$UNRESOLVED"
  fi
  grep -Fq 'NOT RUN' "$EVIDENCE" \
    && pass "evidence matrix records NOT RUN items" \
    || fail "evidence matrix has no NOT RUN section"
fi

if [[ -f "$OPEN_POINTS" ]]; then
  # Everything between "## 发布阻断项" and the next "## " heading
  BLOCKERS="$(awk '/^## 发布阻断项/{flag=1; next} /^## /{flag=0} flag' "$OPEN_POINTS")"
  if printf '%s\n' "$BLOCKERS" | grep -E '状态[:：][[:space:]]*open' >/dev/null; then
    fail "release blockers section contains an open item"
  else
    pass "no open release blockers"
  fi
  BAD_STATUS="$(grep -oE '状态[:：][[:space:]]*[A-Za-z]+' "$OPEN_POINTS" \
    | sed -E 's/.*[:：][[:space:]]*//' | grep -vE '^(open|mitigated|closed)$' || true)"
  if [[ -z "$BAD_STATUS" ]]; then
    pass "all open-point statuses are valid"
  else
    fail "invalid open-point status(es): $(echo "$BAD_STATUS" | tr '\n' ' ')"
  fi
fi

if [[ -f "$BASELINE" ]]; then
  MISSING=0
  while read -r LINES PATH_REL; do
    [[ "$LINES" =~ ^[0-9]+$ ]] || continue
    [[ -n "$PATH_REL" ]] || continue
    [[ -f "$PATH_REL" ]] || { fail "stale structure baseline entry: $PATH_REL"; MISSING=$((MISSING + 1)); }
  done < "$BASELINE"
  [[ "$MISSING" -eq 0 ]] && pass "structure baseline entries all exist"
fi

# ── Summary ──────────────────────────────────────────────────────────────────

printf '\nResult: %d checks, %d failure(s)\n' "$CHECKS" "$FAILURES"
if [[ "$FAILURES" -gt 0 ]]; then
  printf 'Release consistency gate FAILED.\n' >&2
  exit 1
fi
printf 'Release consistency gate PASSED.\n'
