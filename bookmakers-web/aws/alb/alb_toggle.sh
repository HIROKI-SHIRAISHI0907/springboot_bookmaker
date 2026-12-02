#!/usr/bin/env bash
# =============================================================================
# ALB を開発するときだけ作る（2026-12-02）。ALB（月 約 $17.5）＋ ALB のパブリック IPv4（月 約 $7）を、使っていない間は払わない
#
# 使い方（Mac のターミナル。aws CLI のログイン済みが前提）
#   cd <bookmakers-web>/aws/alb
#   bash alb_toggle.sh status            # 今の状態
#   CHECK=1 bash alb_toggle.sh down      # 確認だけ（保存する設定を表示。何も変えない）
#   bash alb_toggle.sh down              # 開発終了: web/front を 0 台 → 設定を alb_state.json に保存 → ALB 削除
#   bash alb_toggle.sh up                # 開発開始: ALB 作成 → リスナー・ルール・証明書 → Route 53 → web/front 起動
#   WEB_COUNT=2 bash alb_toggle.sh up    # 起動台数を変える（既定 web 1・front 1）
#
# 消さないもの: ターゲットグループ・セキュリティグループ・ACM 証明書・Route 53 のレコード（up で向け直す）
# 注意: alb_state.json は消さない（up の元になる。秘密情報は入っていない）
# =============================================================================
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
CMD="${1:-status}"
REGION="${REGION:-ap-northeast-1}" CHECK="${CHECK:-0}" python3 "${HERE}/alb_toggle.py" "${CMD}"
