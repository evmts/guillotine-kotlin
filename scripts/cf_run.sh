#!/usr/bin/env bash
# Run Kotlin / Android-ART-optimized EVM build, DEX verification, EEST, and benchmarks on Cloudflare (cfbox).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CFBOX="$HOME/.vibe-orch/bin/cfbox"

NEED_EEST="${NEED_EEST:-0}"
NEED_BENCH="${NEED_BENCH:-0}"
if (( $# )); then
  CMD="$*"
else
  CMD='./scripts/test.sh && ./scripts/build_dex.sh'
  if [[ "$NEED_EEST" == 1 || "$NEED_BENCH" == 1 ]]; then CMD+=' && ./scripts/build_cli.sh'; fi
  if [[ "$NEED_EEST" == 1 ]]; then CMD+=' && ./guillotine-kotlin-eest --all-tiers'; fi
  if [[ "$NEED_BENCH" == 1 ]]; then CMD+=' && python3 scripts/trace_check.py && python3 scripts/parity.py'; fi
fi

KT_URL=$("$CFBOX" sign --hours 24 cache/guillotine-kotlin-toolchain.tzst)
EEST_URL=$("$CFBOX" sign --hours 24 cache/guillotine-eest-v21.0.3.tzst)
GUIL_URL=$("$CFBOX" sign --hours 24 cache/evm2-turbo-guillotine-bins.tzst)
W45_URL=$("$CFBOX" sign --hours 24 cache/evm2-turbo-workloads-45.tzst)

# CF_ADD names one git-ignored path to upload as well, e.g. a baseline source tree for an A/B run.
ADD=()
if [[ -n "${CF_ADD:-}" ]]; then ADD=(--add "$CF_ADD"); fi

exec "$CFBOX" run --cpu 4 --r2 ${ADD[@]+"${ADD[@]}"} \
  --env "KT_URL=$KT_URL" \
  --env "EEST_URL=$EEST_URL" \
  --env "GUIL_URL=$GUIL_URL" \
  --env "W45_URL=$W45_URL" \
  --env "NEED_EEST=$NEED_EEST" \
  --env "NEED_BENCH=$NEED_BENCH" \
  --env "CMD=$CMD" \
  "$REPO_ROOT" -- bash -euo pipefail -c '
export DEBIAN_FRONTEND=noninteractive
if ! command -v zstd >/dev/null 2>&1 || ! command -v java >/dev/null 2>&1; then
  apt-get update -qq && apt-get install -y -qq zstd openjdk-17-jdk-headless python3 > /dev/null
fi
mkdir -p /opt /tmp/bins /tmp/workloads /tmp/eest
PIDS=()
(
  code=$(curl -sS -w "%{http_code}" "$KT_URL" -o /tmp/kotlin.tzst)
  case "$code" in
    200) tar --zstd --warning=no-unknown-keyword -xf /tmp/kotlin.tzst -C / ;;
    404) bash /work/scripts/bootstrap_android.sh ;;
    *) echo "Kotlin toolchain download failed (HTTP $code)" >&2; exit 1 ;;
  esac
) &
PIDS+=($!)
if [[ "$NEED_EEST" == "1" ]]; then
  (
    code=$(curl -sS -w "%{http_code}" "$EEST_URL" -o /tmp/eest.tzst)
    case "$code" in
      200) tar --zstd --warning=no-unknown-keyword -xf /tmp/eest.tzst -C /tmp/eest ;;
      404)
        curl -fsSL https://github.com/ethereum/execution-specs/releases/download/tests%40v21.0.3/fixtures.tar.gz -o /tmp/fixtures.tar.gz
        echo "46bd48fb71a23da084218fe856fe442ab0c8d00c85c1c1aead0d2a965804fd24  /tmp/fixtures.tar.gz" | sha256sum -c -
        tar -xzf /tmp/fixtures.tar.gz -C /tmp/eest fixtures/state_tests
        ;;
      *) echo "EEST fixture download failed (HTTP $code)" >&2; exit 1 ;;
    esac
  ) &
  PIDS+=($!)
fi
if [[ "$NEED_BENCH" == "1" ]]; then
  curl -fsS "$GUIL_URL" | zstd -dcq | tar --warning=no-unknown-keyword -xf - -C /tmp/bins &
  PIDS+=($!)
  curl -fsS "$W45_URL" | zstd -dcq | tar --warning=no-unknown-keyword -xf - -C /tmp &
  PIDS+=($!)
fi
for p in "${PIDS[@]}"; do wait "$p"; done

export ANDROID_HOME=/opt/android-kotlin/android-sdk
export PATH="/opt/android-kotlin/kotlinc/bin:$ANDROID_HOME/build-tools/35.0.0:$PATH"
export EEST_DIR=/tmp/eest/fixtures/state_tests
cd /work
eval "$CMD"
'
