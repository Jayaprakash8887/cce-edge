#!/bin/sh
# Posts referral plans to an edge's protocol service, or retires one (plan-definition.md section 7).
#
#   scripts/post-plans.sh <plan> [plan ...]     post plans from docs/contracts/examples/plans/
#   scripts/post-plans.sh --retire <id>         retire a stored plan, before posting its next version
#
# <plan> is a file name in docs/contracts/examples/plans/, with or without .json, such as
# referral-routine-demo. Only those plans are posted: CI checks them against rules P-1 to P-12
# (PlanRulesTest), which the edge does not check again (R-10, L-14).
#
# CCE_EDGE_URL is the edge's local listener, by default http://127.0.0.1:8090. Each plan is posted
# as {"planDefinitionJson": "<the plan, as a JSON string>"}; the answer's id is printed. The matcher
# takes a posted plan up at its next cache refresh, within cce.protocol.refresh-interval-ms (60
# seconds). A new version is posted only after the previous one is retired, and only when every
# deadline of the previous one has been judged (R-11).
#
# Needs curl and jq. Exit status: 0 every plan posted or retired, 1 one was refused, 2 bad usage.
set -eu

PLANS_DIR=$(CDPATH="" cd -- "$(dirname -- "$0")/../docs/contracts/examples/plans" && pwd)
EDGE=${CCE_EDGE_URL:-http://127.0.0.1:8090}
API="$EDGE/v1/protocol/protocol-definitions"

usage() {
  echo "usage: $0 <plan> [plan ...]   |   $0 --retire <id>" >&2
  exit 2
}

# call <description> <curl arguments...>: prints the answer's id, or the refusal, and its status.
call() {
  what=$1; shift
  answer=$(mktemp)
  status=$(curl -sS -o "$answer" -w '%{http_code}' "$@") || { rm -f "$answer"; echo "FAILED  $what: edge not reachable at $EDGE" >&2; exit 1; }
  case $status in
    2??)
      echo "OK      $what: $(jq -r '.id // empty' "$answer") (status $(jq -r '.status // empty' "$answer"))"
      rm -f "$answer" ;;
    *)
      echo "REFUSED $what: HTTP $status $(jq -r '.message // .detail // .' "$answer" 2>/dev/null || cat "$answer")" >&2
      rm -f "$answer"
      exit 1 ;;
  esac
}

[ $# -gt 0 ] || usage

if [ "$1" = "--retire" ]; then
  [ $# -eq 2 ] || usage
  call "retire $2" -X POST "$API/$2/retire"
  exit 0
fi

for name in "$@"; do
  file="$PLANS_DIR/${name%.json}.json"
  [ -f "$file" ] || { echo "no plan $name in $PLANS_DIR" >&2; exit 2; }
  label="$(jq -r '"\(.url) \(.version)"' "$file")"
  jq -c '{planDefinitionJson: tojson}' "$file" \
    | call "post $label" -X POST -H 'Content-Type: application/json' --data-binary @- "$API"
done
