#!/usr/bin/env bash

# Demonstrates two independent boundaries with one workload:
# sustained cache-miss traffic makes the backend HPA scale, while the single
# Gateway rejects requests above its per-client fixed-window quota.

set -u
set -o pipefail

PROGRAM_NAME=${0##*/}
NAMESPACE=omnibus
ENDPOINT=
REQUESTS=20000
ALLOWED_REQUESTS=5000
CONCURRENCY=40
WARM_SECONDS=90
SCALE_TIMEOUT=180
CONNECT_TIMEOUT=5
REQUEST_TIMEOUT=30
LOAD_DATE=$(date +%Y-%m-%d)
ALLOW_REMOTE=0
TASK_TMP=
TASK_TMP_ROOT=${TMPDIR:-/tmp}
TASK_TMP_ROOT=${TASK_TMP_ROOT%/}
[ -n "$TASK_TMP_ROOT" ] || TASK_TMP_ROOT=/tmp
WORKER_PIDS=
MONITOR_PID=

usage() {
    cat <<USAGE
Usage:
  $PROGRAM_NAME --endpoint URL [options]

Required:
  --endpoint URL        Trip Search URL without a query string, for example
                        https://api.example.test/api/trips/search

Options:
  --requests N          Total requests (default: 20000)
  --allowed N           Expected Gateway quota (default: 5000)
  --concurrency N       Parallel curl workers (default: 40)
  --warm-seconds N      Minimum pacing time for allowed traffic (default: 90)
  --scale-timeout N     Seconds to wait for two Ready backend pods (default: 180)
  --namespace NAME      Kubernetes namespace (default: omnibus)
  --date YYYY-MM-DD     Search date (default: today)
  --allow-remote        Permit traffic to a non-loopback endpoint
  --help                Show this help

The script never restarts workloads or changes cluster state. Run it only against
an environment you own and after the Gateway rate-limit window is fresh.
USAGE
}

fail() {
    printf 'Error: %s\n' "$*" >&2
    exit 1
}

require_command() {
    command -v "$1" >/dev/null 2>&1 || fail "required command not found: $1"
}

is_unsigned_integer() {
    case "$1" in
        ''|*[!0-9]*) return 1 ;;
        *) return 0 ;;
    esac
}

validate_range() {
    value=$1
    label=$2
    minimum=$3
    maximum=$4

    is_unsigned_integer "$value" || fail "$label must be an integer"
    [ "$value" -ge "$minimum" ] && [ "$value" -le "$maximum" ] \
        || fail "$label must be between $minimum and $maximum"
}

cleanup() {
    trap - EXIT INT TERM HUP

    for pid in $WORKER_PIDS $MONITOR_PID; do
        [ -n "$pid" ] || continue
        kill "$pid" >/dev/null 2>&1 || true
    done
    for pid in $WORKER_PIDS $MONITOR_PID; do
        [ -n "$pid" ] || continue
        wait "$pid" >/dev/null 2>&1 || true
    done

    if [ -n "$TASK_TMP" ]; then
        case "$TASK_TMP" in
            "$TASK_TMP_ROOT"/omnibus-hpa-demo.*)
                rm -rf -- "$TASK_TMP"
                ;;
        esac
    fi
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP

while [ "$#" -gt 0 ]; do
    case "$1" in
        --endpoint)
            [ "$#" -ge 2 ] || fail "--endpoint requires a value"
            ENDPOINT=$2
            shift 2
            ;;
        --requests)
            [ "$#" -ge 2 ] || fail "--requests requires a value"
            REQUESTS=$2
            shift 2
            ;;
        --allowed)
            [ "$#" -ge 2 ] || fail "--allowed requires a value"
            ALLOWED_REQUESTS=$2
            shift 2
            ;;
        --concurrency)
            [ "$#" -ge 2 ] || fail "--concurrency requires a value"
            CONCURRENCY=$2
            shift 2
            ;;
        --warm-seconds)
            [ "$#" -ge 2 ] || fail "--warm-seconds requires a value"
            WARM_SECONDS=$2
            shift 2
            ;;
        --scale-timeout)
            [ "$#" -ge 2 ] || fail "--scale-timeout requires a value"
            SCALE_TIMEOUT=$2
            shift 2
            ;;
        --namespace)
            [ "$#" -ge 2 ] || fail "--namespace requires a value"
            NAMESPACE=$2
            shift 2
            ;;
        --date)
            [ "$#" -ge 2 ] || fail "--date requires a value"
            LOAD_DATE=$2
            shift 2
            ;;
        --allow-remote)
            ALLOW_REMOTE=1
            shift
            ;;
        --help|-h)
            usage
            exit 0
            ;;
        *)
            fail "unknown argument: $1"
            ;;
    esac
done

[ -n "$ENDPOINT" ] || fail "--endpoint is required"
case "$ENDPOINT" in
    http://*|https://*) ;;
    *) fail "endpoint must use http:// or https://" ;;
esac
case "$ENDPOINT" in
    *'?'*|*'#'*|*'"'*|*"'"*|*'\'*)
        fail "endpoint must not contain a query, fragment, quotes, or backslashes"
        ;;
esac
case "$ENDPOINT" in
    *[[:space:]]*) fail "endpoint must not contain whitespace" ;;
esac
case "$ENDPOINT" in
    */api/trips/search) ;;
    *) fail "endpoint must end with /api/trips/search" ;;
esac

ENDPOINT_AUTHORITY=${ENDPOINT#*://}
ENDPOINT_AUTHORITY=${ENDPOINT_AUTHORITY%%/*}
case "$ENDPOINT_AUTHORITY" in
    localhost|localhost:*|127.0.0.1|127.0.0.1:*|'[::1]'|'[::1]':*) ;;
    *)
        [ "$ALLOW_REMOTE" -eq 1 ] \
            || fail "remote endpoint requires the explicit --allow-remote flag"
        ;;
esac

validate_range "$REQUESTS" "requests" 2 50000
validate_range "$ALLOWED_REQUESTS" "allowed requests" 1 49999
validate_range "$CONCURRENCY" "concurrency" 1 256
validate_range "$WARM_SECONDS" "warm seconds" 30 240
validate_range "$SCALE_TIMEOUT" "scale timeout" 30 600
[ "$ALLOWED_REQUESTS" -lt "$REQUESTS" ] \
    || fail "allowed requests must be lower than total requests"
[ "$CONCURRENCY" -le "$ALLOWED_REQUESTS" ] \
    || fail "concurrency must not exceed the allowed-request phase"

case "$NAMESPACE" in
    ''|*[!a-z0-9-]*|-*|*-) fail "namespace must be a lowercase DNS label" ;;
esac
[ "${#NAMESPACE}" -le 63 ] || fail "namespace must not exceed 63 characters"
case "$LOAD_DATE" in
    [0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]) ;;
    *) fail "date must use YYYY-MM-DD" ;;
esac

require_command curl
require_command kubectl
require_command awk
require_command mktemp
require_command cat
case "$TASK_TMP_ROOT" in
    /*) ;;
    *) fail "TMPDIR must be an absolute path" ;;
esac

TASK_TMP=$(mktemp -d "$TASK_TMP_ROOT/omnibus-hpa-demo.XXXXXX") \
    || fail "could not create a temporary directory"
case "$TASK_TMP" in
    "$TASK_TMP_ROOT"/omnibus-hpa-demo.*) ;;
    *) fail "temporary directory has an unexpected path" ;;
esac

printf 'Checking the Kubernetes metrics and replica state...\n'
kubectl get --raw "/apis/metrics.k8s.io/v1beta1/namespaces/$NAMESPACE/pods" \
    >/dev/null 2>&1 \
    || fail "metrics.k8s.io is unavailable; the HPA cannot calculate CPU utilization"
kubectl get hpa/backend -n "$NAMESPACE" >/dev/null 2>&1 \
    || fail "hpa/backend is not installed in namespace $NAMESPACE"

metrics_attempt=0
while :; do
    CURRENT_CPU=$(kubectl get hpa/backend -n "$NAMESPACE" \
        -o jsonpath='{.status.currentMetrics[0].resource.current.averageUtilization}' \
        2>/dev/null || true)
    SCALING_ACTIVE=$(kubectl get hpa/backend -n "$NAMESPACE" \
        -o jsonpath='{range .status.conditions[?(@.type=="ScalingActive")]}{.status}{end}' \
        2>/dev/null || true)
    if is_unsigned_integer "$CURRENT_CPU" && [ "$SCALING_ACTIVE" = "True" ]; then
        break
    fi
    metrics_attempt=$((metrics_attempt + 1))
    [ "$metrics_attempt" -lt 24 ] \
        || fail "HPA CPU metrics did not become active within 120 seconds"
    sleep 5
done

HPA_CONFIG=$(kubectl get hpa/backend -n "$NAMESPACE" \
    -o jsonpath='{.spec.minReplicas} {.spec.maxReplicas} {.spec.metrics[0].resource.target.averageUtilization} {.status.currentReplicas} {.status.desiredReplicas}' \
    2>/dev/null) || fail "could not inspect hpa/backend"
set -- $HPA_CONFIG
[ "$#" -eq 5 ] || fail "HPA configuration or status is incomplete"
HPA_MIN=$1
HPA_MAX=$2
HPA_CPU_TARGET=$3
HPA_CURRENT=$4
HPA_DESIRED=$5
is_unsigned_integer "$HPA_MIN" && is_unsigned_integer "$HPA_MAX" \
    && is_unsigned_integer "$HPA_CPU_TARGET" \
    || fail "HPA replica bounds or CPU target are invalid"
[ "$HPA_MIN" -eq 1 ] && [ "$HPA_MAX" -ge 2 ] \
    || fail "HPA must allow the backend to scale from one to at least two replicas"
[ "$HPA_CURRENT" = "1" ] && [ "$HPA_DESIRED" = "1" ] \
    || fail "HPA must be settled at one current and desired replica before the demonstration"
[ "$CURRENT_CPU" -lt "$HPA_CPU_TARGET" ] \
    || fail "backend CPU is already at or above the HPA target; wait for an idle sample"
printf 'Confirming a second idle CPU sample...\n'
sleep 15
SECOND_CPU=$(kubectl get hpa/backend -n "$NAMESPACE" \
    -o jsonpath='{.status.currentMetrics[0].resource.current.averageUtilization}' \
    2>/dev/null || true)
SECOND_HPA_STATE=$(kubectl get hpa/backend -n "$NAMESPACE" \
    -o jsonpath='{.status.currentReplicas} {.status.desiredReplicas}' \
    2>/dev/null || true)
set -- $SECOND_HPA_STATE
is_unsigned_integer "$SECOND_CPU" && [ "$#" -eq 2 ] \
    || fail "could not read the second HPA sample"
[ "$1" = "1" ] && [ "$2" = "1" ] && [ "$SECOND_CPU" -lt "$HPA_CPU_TARGET" ] \
    || fail "backend did not remain idle at one replica during the preflight"

GATEWAY_STATE=$(kubectl get deployment/api-gateway -n "$NAMESPACE" \
    -o jsonpath='{.metadata.generation} {.status.observedGeneration} {.spec.replicas} {.status.updatedReplicas} {.status.readyReplicas} {.status.availableReplicas}' \
    2>/dev/null) || fail "could not inspect deployment/api-gateway"
set -- $GATEWAY_STATE
[ "$#" -eq 6 ] || fail "Gateway rollout status is incomplete"
[ "$1" = "$2" ] && [ "$3" = "1" ] && [ "$4" = "1" ] \
    && [ "$5" = "1" ] && [ "$6" = "1" ] \
    || fail "Gateway must be stable with exactly one Ready replica"

GATEWAY_RATE_LIMIT_ENABLED=$(kubectl get deployment/api-gateway -n "$NAMESPACE" \
    -o jsonpath='{.spec.template.spec.containers[?(@.name=="api-gateway")].env[?(@.name=="GATEWAY_RATE_LIMIT_ENABLED")].value}' \
    2>/dev/null || true)
GATEWAY_RATE_LIMIT=${GATEWAY_RATE_LIMIT_ENABLED:-true}
[ "$GATEWAY_RATE_LIMIT" = "true" ] \
    || fail "Gateway rate limiting must be enabled for this demonstration"
GATEWAY_CONFIGURED_QUOTA=$(kubectl get deployment/api-gateway -n "$NAMESPACE" \
    -o jsonpath='{.spec.template.spec.containers[?(@.name=="api-gateway")].env[?(@.name=="GATEWAY_RATE_LIMIT_REQUESTS_PER_WINDOW")].value}' \
    2>/dev/null || true)
GATEWAY_CONFIGURED_QUOTA=${GATEWAY_CONFIGURED_QUOTA:-5000}
[ "$GATEWAY_CONFIGURED_QUOTA" = "$ALLOWED_REQUESTS" ] \
    || fail "--allowed does not match the Gateway request quota ($GATEWAY_CONFIGURED_QUOTA)"
GATEWAY_CONFIGURED_WINDOW=$(kubectl get deployment/api-gateway -n "$NAMESPACE" \
    -o jsonpath='{.spec.template.spec.containers[?(@.name=="api-gateway")].env[?(@.name=="GATEWAY_RATE_LIMIT_WINDOW")].value}' \
    2>/dev/null || true)
GATEWAY_CONFIGURED_WINDOW=${GATEWAY_CONFIGURED_WINDOW:-5m}
[ "$GATEWAY_CONFIGURED_WINDOW" = "5m" ] \
    || fail "the demonstration requires the Gateway's five-minute rate-limit window"

BACKEND_STATE=$(kubectl get deployment/backend -n "$NAMESPACE" \
    -o jsonpath='{.metadata.generation} {.status.observedGeneration} {.spec.replicas} {.status.updatedReplicas} {.status.readyReplicas} {.status.availableReplicas}' \
    2>/dev/null) || fail "could not inspect deployment/backend"
set -- $BACKEND_STATE
[ "$#" -eq 6 ] || fail "backend rollout status is incomplete"
[ "$1" = "$2" ] && [ "$3" = "1" ] && [ "$4" = "1" ] \
    && [ "$5" = "1" ] && [ "$6" = "1" ] \
    || fail "backend must be stable at one Ready replica before the demonstration"

RUN_ID="$(date +%s)-$$"
MONITOR_FILE="$TASK_TMP/hpa.tsv"

monitor_hpa() {
    while :; do
        timestamp=$(date -u +%Y-%m-%dT%H:%M:%SZ)
        current=$(kubectl get hpa/backend -n "$NAMESPACE" \
            -o jsonpath='{.status.currentReplicas}' 2>/dev/null || true)
        desired=$(kubectl get hpa/backend -n "$NAMESPACE" \
            -o jsonpath='{.status.desiredReplicas}' 2>/dev/null || true)
        ready=$(kubectl get deployment/backend -n "$NAMESPACE" \
            -o jsonpath='{.status.readyReplicas}' 2>/dev/null || true)
        cpu=$(kubectl get hpa/backend -n "$NAMESPACE" \
            -o jsonpath='{.status.currentMetrics[0].resource.current.averageUtilization}' \
            2>/dev/null || true)

        is_unsigned_integer "$current" || current=0
        is_unsigned_integer "$desired" || desired=0
        is_unsigned_integer "$ready" || ready=0
        is_unsigned_integer "$cpu" || cpu=0
        printf '%s\t%s\t%s\t%s\t%s\n' \
            "$timestamp" "$current" "$desired" "$ready" "$cpu" >>"$MONITOR_FILE"
        printf 'HPA %-20s cpu=%3s%% current=%s desired=%s ready=%s\n' \
            "$timestamp" "$cpu" "$current" "$desired" "$ready"
        sleep 10
    done
}

monitor_hpa &
MONITOR_PID=$!

run_phase() {
    phase_start=$1
    phase_end=$2
    phase_delay=$3
    phase_batch_size=$4
    phase_slug=$5
    phase_name=$6
    phase_worker=1
    WORKER_PIDS=

    printf '%s: requests %s..%s with %s workers\n' \
        "$phase_name" "$phase_start" "$phase_end" "$CONCURRENCY"

    while [ "$phase_worker" -le "$CONCURRENCY" ]; do
        (
            curl_pid=
            trap '[ -z "$curl_pid" ] || kill "$curl_pid" >/dev/null 2>&1; exit 143' TERM
            trap '[ -z "$curl_pid" ] || kill "$curl_pid" >/dev/null 2>&1; exit 130' INT
            trap '[ -z "$curl_pid" ] || kill "$curl_pid" >/dev/null 2>&1; exit 129' HUP

            request_number=$((phase_start + phase_worker - 1))
            status_file="$TASK_TMP/status.$phase_worker"
            config_file="$TASK_TMP/curl.$phase_slug.$phase_worker"
            batch_status_file="$TASK_TMP/curl-status.$phase_slug.$phase_worker"
            while [ "$request_number" -le "$phase_end" ]; do
                : >"$config_file" || exit 1
                batch_expected=0
                while [ "$request_number" -le "$phase_end" ] \
                    && [ "$batch_expected" -lt "$phase_batch_size" ]; do
                    passengers=$(( (request_number - 1) % 20 + 1 ))
                    request_url="${ENDPOINT}?date=${LOAD_DATE}&passengers=${passengers}&fromCity=hpa-${RUN_ID}-${request_number}&toCity=Prague"
                    printf 'output = "/dev/null"\nurl = "%s"\n' "$request_url" \
                        >>"$config_file" || exit 1
                    request_number=$((request_number + CONCURRENCY))
                    batch_expected=$((batch_expected + 1))
                done

                : >"$batch_status_file" || exit 1
                curl --disable \
                    --silent \
                    --show-error \
                    --connect-timeout "$CONNECT_TIMEOUT" \
                    --max-time "$REQUEST_TIMEOUT" \
                    --user-agent 'omnibus-hpa-demo/1.0' \
                    --write-out '%{http_code}\n' \
                    --config "$config_file" >"$batch_status_file" &
                curl_pid=$!
                wait "$curl_pid" || true
                curl_pid=

                batch_observed=$(awk 'END { print NR + 0 }' "$batch_status_file")
                [ "$batch_observed" -le "$batch_expected" ] || exit 1
                cat "$batch_status_file" >>"$status_file" || exit 1
                while [ "$batch_observed" -lt "$batch_expected" ]; do
                    printf '000\n' >>"$status_file" || exit 1
                    batch_observed=$((batch_observed + 1))
                done

                if [ "$request_number" -le "$phase_end" ] \
                    && [ "$phase_delay" != "0" ]; then
                    sleep "$phase_delay"
                fi
            done
        ) &
        WORKER_PIDS="$WORKER_PIDS $!"
        phase_worker=$((phase_worker + 1))
    done

    phase_failed=0
    for pid in $WORKER_PIDS; do
        wait "$pid" || phase_failed=1
    done
    WORKER_PIDS=
    [ "$phase_failed" -eq 0 ] || fail "$phase_name worker failed"
}

WARM_BATCH_SIZE=5
WARM_ROUNDS=$(( (ALLOWED_REQUESTS + CONCURRENCY - 1) / CONCURRENCY ))
WARM_BATCHES=$(( (WARM_ROUNDS + WARM_BATCH_SIZE - 1) / WARM_BATCH_SIZE ))
if [ "$WARM_BATCHES" -le 1 ]; then
    WARM_DELAY=0
else
    WARM_DELAY=$(awk \
        -v seconds="$WARM_SECONDS" \
        -v batches="$WARM_BATCHES" \
        'BEGIN { printf "%.3f", seconds / (batches - 1) }')
fi
BURST_REQUESTS=$((REQUESTS - ALLOWED_REQUESTS))
BURST_BATCH_SIZE=$(( (BURST_REQUESTS + CONCURRENCY - 1) / CONCURRENCY ))

STARTED_AT=$(date +%s)
run_phase 1 "$ALLOWED_REQUESTS" "$WARM_DELAY" "$WARM_BATCH_SIZE" \
    warm "Sustained backend load"
WARM_FINISHED_AT=$(date +%s)
run_phase $((ALLOWED_REQUESTS + 1)) "$REQUESTS" 0 "$BURST_BATCH_SIZE" \
    burst "Gateway rejection burst"
LOAD_FINISHED_AT=$(date +%s)

scaled=0
scale_deadline=$((LOAD_FINISHED_AT + SCALE_TIMEOUT))
while [ "$(date +%s)" -lt "$scale_deadline" ]; do
    set -- $(awk '
        BEGIN { maxDesired = 0; maxReady = 0 }
        $3 > maxDesired { maxDesired = $3 }
        $4 > maxReady { maxReady = $4 }
        END { print maxDesired, maxReady }
    ' "$MONITOR_FILE")
    if [ "${1:-0}" -ge 2 ] && [ "${2:-0}" -ge 2 ]; then
        scaled=1
        break
    fi
    printf 'Waiting for a second Ready backend replica...\n'
    sleep 5
done

kill "$MONITOR_PID" >/dev/null 2>&1 || true
wait "$MONITOR_PID" >/dev/null 2>&1 || true
MONITOR_PID=

set -- $(awk '
    BEGIN { maxDesired = 0; maxReady = 0; maxCpu = 0 }
    $3 > maxDesired { maxDesired = $3 }
    $4 > maxReady { maxReady = $4 }
    $5 > maxCpu { maxCpu = $5 }
    END { print maxDesired, maxReady, maxCpu }
' "$MONITOR_FILE")
MAX_DESIRED=${1:-0}
MAX_READY=${2:-0}
MAX_CPU=${3:-0}

set -- $(awk '
    BEGIN { total = 0; ok = 0; limited = 0; transport = 0; other = 0 }
    {
        total++
        if ($1 == "200") ok++
        else if ($1 == "429") limited++
        else if ($1 == "000") transport++
        else other++
    }
    END { print total, ok, limited, transport, other }
' "$TASK_TMP"/status.*)
TOTAL_OBSERVED=${1:-0}
HTTP_OK=${2:-0}
HTTP_LIMITED=${3:-0}
TRANSPORT_ERRORS=${4:-0}
OTHER_RESPONSES=${5:-0}
EXPECTED_LIMITED=$((REQUESTS - ALLOWED_REQUESTS))
WARM_ELAPSED=$((WARM_FINISHED_AT - STARTED_AT))
TOTAL_ELAPSED=$((LOAD_FINISHED_AT - STARTED_AT))

printf '\nDemonstration summary\n'
printf '  Requests observed:       %s / %s\n' "$TOTAL_OBSERVED" "$REQUESTS"
printf '  HTTP 200:                %s / %s expected\n' "$HTTP_OK" "$ALLOWED_REQUESTS"
printf '  HTTP 429:                %s / %s expected\n' "$HTTP_LIMITED" "$EXPECTED_LIMITED"
printf '  Other HTTP responses:    %s\n' "$OTHER_RESPONSES"
printf '  Transport errors (000):  %s\n' "$TRANSPORT_ERRORS"
printf '  Warm phase elapsed:      %ss\n' "$WARM_ELAPSED"
printf '  Total load elapsed:      %ss\n' "$TOTAL_ELAPSED"
printf '  Maximum HPA CPU:         %s%%\n' "$MAX_CPU"
printf '  Maximum desired replicas: %s\n' "$MAX_DESIRED"
printf '  Maximum Ready replicas:  %s\n' "$MAX_READY"

result=0
[ "$TOTAL_OBSERVED" -eq "$REQUESTS" ] || result=1
[ "$HTTP_OK" -eq "$ALLOWED_REQUESTS" ] || result=1
[ "$HTTP_LIMITED" -eq "$EXPECTED_LIMITED" ] || result=1
[ "$TRANSPORT_ERRORS" -eq 0 ] || result=1
[ "$OTHER_RESPONSES" -eq 0 ] || result=1
[ "$scaled" -eq 1 ] || result=1
[ "$MAX_DESIRED" -ge 2 ] || result=1
[ "$MAX_READY" -ge 2 ] || result=1

if [ "$WARM_ELAPSED" -ge 270 ]; then
    printf 'Warning: the warm phase approached the five-minute Gateway window.\n' >&2
    result=1
fi

if [ "$result" -eq 0 ]; then
    printf 'Result: backend autoscaling and Gateway shielding were both observed.\n'
    exit 0
fi

printf 'Result: demonstration did not satisfy every acceptance condition.\n' >&2
printf 'Check for a stale Gateway quota, cluster saturation, or missing HPA samples.\n' >&2
exit 1
