#!/usr/bin/env bash
# Fail (exit 1) if the built module deviates from the stock ABI recorded in kernel/abi/.
set -euo pipefail
. "$(dirname "$0")/common.sh"
VAR=${1:-awdl}
python3 -I "$P3_ROOT/kernel/scripts/verify_ko_abi.py" "$P3_OUT/qca_cld3_wcn7750-$VAR.ko" \
  --stock-json "$P3_ROOT/kernel/abi/stock_ko_abi.json" --out "$P3_OUT/abi-report-$VAR.json"
