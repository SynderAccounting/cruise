#!/usr/bin/env bash
# Source text check: the tree is written in English, and comments describe the code as it is, not the plans it came from.
#
#   scripts/check-source-text.sh
#
# Fails when a tracked text file holds a Cyrillic character, when source or documentation names a planning artefact an
# outside reader cannot see (a spec section, an appendix, a stage or a release of a plan) or one of the portal's own
# versions, or when a comment names a change set or main code a migration by its number. The changelog's statements
# and the golden prompt files are not checked. Reads the index, so stage a change before checking it. Needs git built
# with PCRE (git grep -P).
set -euo pipefail

cd "$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"

failed=0

report() {
  local what=$1
  shift
  local hits
  hits=$(git grep --cached -n -I "$@" || true)
  if [ -n "$hits" ]; then
    echo "$what:"
    echo "$hits" | head -40
    echo
    failed=1
  fi
}

SOURCES=(cruise-service/src cruise-service/scripts cruise-service/Dockerfile cruise-service/build.gradle cruise-ui/src
  cruise-cli/src cruise-cli/test cruise-cli/README.md scripts docker README.md SECURITY.md .github)
NOT_CHECKED=(':!cruise-service/src/main/resources/db/changelog' ':!*/golden/*' ':!scripts/check-source-text.sh')

report "Cyrillic text (the tree is English only)" -P '[\x{0400}-\x{04FF}]' -- .
# A plan's release is a bare number ("release 9", "release 5b").
report "References to plans (spec sections, appendices, stages, releases)" -P \
  'spec §|Appendix [A-Z][.0-9]|\b[Ss]tage [0-9]|\b[Rr]elease [0-9]+[a-z]?\b(?![.0-9])' -- "${SOURCES[@]}" "${NOT_CHECKED[@]}"
# The portal's own versions are history ("before release 1.48.0", "since 1.27.4", "v1.53.11"): say what is so, not since when.
report "The portal's versions (say what the code does, not since when)" -P \
  '(?i)\b(?:release|releases|version|since|before|after|until|up to|older than|newer than|from)\s+v?1\.[0-9]+(?:\.[0-9]+)?(?![.0-9])|(?<![\w./@-])v1\.[0-9]+\.[0-9]+' \
  -- "${SOURCES[@]}" "${NOT_CHECKED[@]}"
# A comment, a doc line or a change log note says what the data is; a change set's own id belongs to its element alone.
report "Change sets named in comments (say what the data is, not which change set made it)" -P \
  '^\s*(?:/\*|\*|//|#|<!--|--?\s).*\b(?:(?:org|settings|aidelivery)[-/]0[0-9]{2}|baseline-v[0-9]+-0[0-9]{2})' \
  -- "${SOURCES[@]}" ':!*/golden/*' ':!scripts/check-source-text.sh'
report "Migration numbers in main code (name what the data is, not the change set)" -E \
  '\b(settings|org|aidelivery|baseline)/0[0-9]{2}\b' -- cruise-service/src/main/kotlin cruise-ui/src cruise-cli/src

if [ "$failed" -ne 0 ]; then
  echo "Reword the lines above."
  exit 1
fi
echo "Source text: ok"
