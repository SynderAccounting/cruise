#!/usr/bin/env bash
# Fake external agent: exercises the /api/agent cycle against a running cruise.
#
# Prereqs: an ACTIVE agent in Settings -> Agents whose phases include IMPLEMENT, its token in TOKEN,
# delivery.implement-executor = external, and a task whose IMPLEMENT was started (a PENDING row exists).
#
# Usage:
#   BASE=http://localhost:8080 TOKEN=... ./scripts/dev/fake-implement-agent.sh                       # list + claim + log
#   BASE=http://localhost:8080 TOKEN=... ./scripts/dev/fake-implement-agent.sh --complete PR_URL     # ...then post a COMPLETED result
set -euo pipefail
BASE="${BASE:-http://localhost:8080}"
AUTH="Authorization: Bearer ${TOKEN:?set TOKEN}"

list=$(curl -fsS -H "$AUTH" "$BASE/api/agent/implement/available")
echo "available: $list"
id=$(echo "$list" | jq -r '.[0].executionId // empty')
[ -z "$id" ] && { echo "nothing to claim"; exit 0; }

claim=$(curl -fsS -X POST -H "$AUTH" "$BASE/api/agent/executions/$id/claim")
echo "claimed: $(echo "$claim" | jq '{executionId, kind, repos: [.repos[].repo], lease}')"
ct=$(echo "$claim" | jq -r '.lease.claimToken')
repo=$(echo "$claim" | jq -r '.repos[0].repo')

curl -fsS -X POST -H "$AUTH" -H 'Content-Type: application/json' \
  -d "{\"claimToken\":\"$ct\",\"seq\":1,\"chunk\":\"[fake-agent] pretending to work\n\"}" \
  "$BASE/api/agent/executions/$id/log" > /dev/null

if [ "${1:-}" = "--complete" ]; then
  pr="${2:?usage: --complete PR_URL}"
  # The phase document travels in the result, the way a real agent hands it back — never committed.
  body=$(jq -n --arg ct "$ct" --arg repo "$repo" --arg pr "$pr" '{
    claimToken: $ct,
    status: "COMPLETED",
    repos: [{repo: $repo, prUrl: $pr}],
    documents: [{repo: $repo, content: "# Executive Summary\n[fake-agent] nothing was implemented\n\n# Verification Results\nNone\n\n# Implementation Log\nNone\n\n# Migration/Config changes\nNone\n\n# Notes for QA\nNone\n\n# Post-Implementation Notes\nNone\n"}],
    summary: "[fake-agent] the result cycle was exercised end to end"
  }')
  answer=$(curl -fsS -X POST -H "$AUTH" -H 'Content-Type: application/json' -d "$body" \
    "$BASE/api/agent/executions/$id/result")
  echo "result posted: $answer"
else
  echo "claimed and holding — rerun with --complete <prUrl> to finish, or let the lease expire to test the sweeper"
fi
