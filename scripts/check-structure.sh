#!/usr/bin/env bash
# Structure gate — cheap, deterministic checks that run on every push/PR.
#
#   ./scripts/check-structure.sh
#
# Enforces CONTRIBUTING RULE 1 with a frozen baseline for legacy files:
#   - new Kotlin files must be <= 400 lines
#   - files listed in docs/quality/STRUCTURE_BASELINE.txt may never grow
# Also checks documentation links, license notices, and debug leftovers.

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

FAILURES=0
CHECKS=0

pass() { CHECKS=$((CHECKS + 1)); printf '  [PASS] %s\n' "$*"; }
fail() { CHECKS=$((CHECKS + 1)); FAILURES=$((FAILURES + 1)); printf '  [FAIL] %s\n' "$*" >&2; }
section() { printf '\n== %s ==\n' "$*"; }

# ── 1. Kotlin file size baseline ────────────────────────────────────────────

section "Kotlin file size (CONTRIBUTING RULE 1: <=400 lines)"

BASELINE="docs/quality/STRUCTURE_BASELINE.txt"
declare -A BASELINE_LINES=()
while read -r LINES PATH_REL; do
  [[ "$LINES" =~ ^[0-9]+$ ]] || continue
  [[ -n "$PATH_REL" ]] || continue
  BASELINE_LINES["$PATH_REL"]="$LINES"
done < "$BASELINE"

NEW_OFFENDERS=()
GROWN=()
SHRUNK=()
TOTAL_KT=0

while IFS= read -r -d '' FILE; do
  REL="${FILE#./}"
  LINES="$(wc -l < "$FILE" | tr -d ' ')"
  TOTAL_KT=$((TOTAL_KT + 1))
  if [[ -n "${BASELINE_LINES[$REL]+x}" ]]; then
    BASE="${BASELINE_LINES[$REL]}"
    if (( LINES > BASE )); then
      GROWN+=("$REL ($BASE -> $LINES)")
    elif (( LINES < BASE )); then
      SHRUNK+=("$REL ($BASE -> $LINES, update baseline)")
    fi
  elif (( LINES > 400 )); then
    NEW_OFFENDERS+=("$REL ($LINES lines)")
  fi
done < <(find app/src -name '*.kt' -print0 | sort -z)

pass "scanned $TOTAL_KT Kotlin files (${#BASELINE_LINES[@]} legacy baseline entries)"
if [[ ${#NEW_OFFENDERS[@]} -eq 0 ]]; then
  pass "no new Kotlin file exceeds 400 lines"
else
  for ITEM in "${NEW_OFFENDERS[@]}"; do fail "new file over limit: $ITEM"; done
fi
if [[ ${#GROWN[@]} -eq 0 ]]; then
  pass "no legacy baseline file grew"
else
  for ITEM in "${GROWN[@]}"; do fail "legacy file grew: $ITEM"; done
fi
if [[ ${#SHRUNK[@]} -gt 0 ]]; then
  for ITEM in "${SHRUNK[@]}"; do printf '  [INFO] baseline can be lowered: %s\n' "$ITEM"; done
fi

# ── 2. Documentation relative links ─────────────────────────────────────────

section "Documentation links"

BROKEN=()
LINK_COUNT=0
DOC_FILES=(README.md docs/CONTRIBUTING.md docs/TESTING.md)
while IFS= read -r -d '' DOC; do DOC_FILES+=("$DOC"); done < <(find docs/quality -name '*.md' -print0 | sort -z)

for DOC in "${DOC_FILES[@]}"; do
  [[ -f "$DOC" ]] || continue
  DOC_DIR="$(dirname "$DOC")"
  while IFS= read -r TARGET; do
    [[ -z "$TARGET" ]] && continue
    case "$TARGET" in
      http://*|https://*|mailto:*|'#'*|data:*) continue ;;
    esac
    TARGET="${TARGET%%#*}"
    TARGET="${TARGET%%\?*}"
    [[ -z "$TARGET" ]] && continue
    LINK_COUNT=$((LINK_COUNT + 1))
    [[ -e "$DOC_DIR/$TARGET" ]] || BROKEN+=("$DOC -> $TARGET")
  done < <(grep -oE '\]\([^)]+\)' "$DOC" | sed -E 's/^\]\(//; s/\)$//' || true)
done

pass "checked $LINK_COUNT relative documentation links"
if [[ ${#BROKEN[@]} -eq 0 ]]; then
  pass "no broken relative links"
else
  for ITEM in "${BROKEN[@]}"; do fail "broken link: $ITEM"; done
fi

# ── 3. Licensing & secret hygiene ───────────────────────────────────────────

section "Licensing and secret hygiene"

for REQUIRED in LICENSE THIRD_PARTY_NOTICES.md; do
  [[ -f "$REQUIRED" ]] && pass "present: $REQUIRED" || fail "missing: $REQUIRED"
done

TRACKED_SECRETS="$(git ls-files | grep -E '\.jks$|\.keystore$|^local\.properties$' || true)"
if [[ -z "$TRACKED_SECRETS" ]]; then
  pass "no keystore or local.properties tracked in git"
else
  fail "tracked secret material: $(echo "$TRACKED_SECRETS" | tr '\n' ' ')"
fi

# ── 4. Source hygiene ───────────────────────────────────────────────────────

section "Source hygiene"

DIRECT_LOG="$(grep -rlE 'android\.util\.Log\.|\bprintln\(' app/src/main --include='*.kt' || true)"
if [[ -z "$DIRECT_LOG" ]]; then
  pass "no direct Log./println() calls in app/src/main (Timber only)"
else
  fail "direct logging found in: $(echo "$DIRECT_LOG" | tr '\n' ' ')"
fi

TODO_MARKERS="$(grep -rnE '//[[:space:]]*(TODO|FIXME)' app/src/main --include='*.kt' || true)"
if [[ -z "$TODO_MARKERS" ]]; then
  pass "no TODO/FIXME comments in app/src/main"
else
  fail "TODO/FIXME comments in app/src/main: $(echo "$TODO_MARKERS" | tr '\n' '; ')"
fi

# ── Summary ──────────────────────────────────────────────────────────────────

printf '\nResult: %d checks, %d failure(s)\n' "$CHECKS" "$FAILURES"
if [[ "$FAILURES" -gt 0 ]]; then
  printf 'Structure gate FAILED.\n' >&2
  exit 1
fi
printf 'Structure gate PASSED.\n'
