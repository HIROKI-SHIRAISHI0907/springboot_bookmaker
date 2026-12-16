#!/usr/bin/env bash
# =============================================================================
# あまり触らない AWS リソースを、使わない間は止める・消す → 開発するときに戻す（2026-12-14）
#   alb_toggle.sh の汎用版。対象は dev_toggle_targets.json に書く（書き方は README.md）
#
# 使い方（Mac のターミナル。aws CLI のログイン済みが前提）
#   cd <bookmakers-web>/aws/devtoggle
#   bash dev_toggle.sh inventory           # 置いておくだけでお金がかかるものの一覧（読み取りのみ）
#   bash dev_toggle.sh status              # targets に書いたものの今の状態
#   CHECK=1 bash dev_toggle.sh down web    # 確認だけ（何も変えない）
#   bash dev_toggle.sh down web            # グループ web を止める・消す（戻す設定は dev_toggle_state.json）
#   bash dev_toggle.sh up web              # グループ web を戻す
#   bash dev_toggle.sh down all            # enabled なグループ全部
#
# 注意: dev_toggle_state.json は消さない（up の元になる。秘密情報は入っていない）
# =============================================================================
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
CMD="${1:-status}"
GROUP="${2:-}"
REGION="${REGION:-ap-northeast-1}" CHECK="${CHECK:-0}" python3 "${HERE}/dev_toggle.py" "${CMD}" "${GROUP}"
