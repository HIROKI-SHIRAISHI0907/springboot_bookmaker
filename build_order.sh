#!/usr/bin/env bash
# =============================================================================
# 依存の順番に 1 つずつビルドする（2026-12-18）
#   bookmakers-parents（親 pom）→ common-data → bookmakers-db（db-common → db-batch / db-stat / db-web）
#   → batch → app → web
# どこで失敗したかが分かるように、1 つずつ実行して止まったところで終わる。
#
# 使い方（Mac のターミナル）
#   cd /Applications/Eclipse_2020-12.app/Contents/workspace/GEEKJOB_BlackJack
#   bash build_order.sh              # 全部（テストは飛ばす）
#   bash build_order.sh db           # bookmakers-db まで（アプリはビルドしない）
#   FROM=batch bash build_order.sh   # batch から先だけ（前の段は install 済みのとき）
#   TESTS=1 bash build_order.sh      # テストも流す
# =============================================================================
set -eu
HERE="$(cd "$(dirname "$0")" && pwd)"
cd "${HERE}"
UNTIL="${1:-all}"
FROM="${FROM:-parents}"
SKIP="-DskipTests -Dmaven.test.skip=true"
if [ "${TESTS:-0}" = "1" ]; then SKIP=""; fi

STEPS="parents common-data db-common db-batch db-stat db-web batch app web"
started=0
for s in ${STEPS}; do
  if [ "${s}" = "${FROM}" ]; then started=1; fi
  if [ "${started}" = "0" ]; then continue; fi
  case "${s}" in
    parents)     cmd="mvn -N -f bookmakers-parents/pom.xml ${SKIP} install" ;;
    common-data) cmd="mvn -f bookmakers-common-data/pom.xml ${SKIP} clean install" ;;
    db-common)   cmd="mvn -N -f bookmakers-db/pom.xml ${SKIP} install && mvn -f bookmakers-db/db-common/pom.xml ${SKIP} clean install" ;;
    db-batch|db-stat|db-web) cmd="mvn -f bookmakers-db/${s}/pom.xml ${SKIP} clean install" ;;
    batch)       cmd="mvn -f bookmakers-batch/pom.xml ${SKIP} clean package" ;;
    app)         cmd="mvn -f bookmakers-app/pom.xml ${SKIP} clean package" ;;
    web)         cmd="mvn -f bookmakers-web/pom.xml ${SKIP} clean package" ;;
  esac
  echo ""
  echo "▶ ${s}: ${cmd}"
  if ! eval "${cmd}"; then
    echo "❌ ${s} で失敗しました。直したら FROM=${s} bash build_order.sh で続きから"
    exit 1
  fi
  echo "✅ ${s}"
  if [ "${UNTIL}" = "db" ] && [ "${s}" = "db-web" ]; then break; fi
done
echo ""
echo "✅ 完了"
