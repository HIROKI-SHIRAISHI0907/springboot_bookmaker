# dev_toggle — あまり触らない AWS リソースを止める・戻す

`bookmakers-web/aws/alb/alb_toggle.sh` の汎用版です。使わない間は止める（消す）、開発するときに戻す。

## 最初にやること

1. `bash dev_toggle.sh inventory` — 置いておくだけでお金がかかるものを一覧にします。各行の `→` の後ろに、対象にするときの JSON があります。
2. `dev_toggle_targets.json` のグループに、その JSON を貼ります。見本のグループ（`example-*`）は `"enabled": false` になっています。使うときは enabled の行を消してください。
3. `CHECK=1 bash dev_toggle.sh down <GROUP>` で、やることを確認します。何も変えません。
4. `bash dev_toggle.sh down <GROUP>` で止めます。戻すときは `bash dev_toggle.sh up <GROUP>` です。

## type ごとの書き方

| type | 書き方 | down | up |
|---|---|---|---|
| alb | `{"type":"alb"}` | alb_toggle.py down（web/front を 0 台 → ALB 削除） | alb_toggle.py up |
| ecs | `{"type":"ecs","cluster":"..","service":"..","count":1}` ※ count は任意 | 今の台数を保存して 0 台 | 保存した台数（count があればそれ）で、新しいデプロイとして起動 |
| schedule | `{"type":"schedule","name":"..","group":"default"}` | EventBridge Scheduler を DISABLED | ENABLED |
| rule | `{"type":"rule","name":".."}` | EventBridge ルールを disable | enable |
| rds | `{"type":"rds","id":".."}`（Aurora は `"cluster":true`） | stop（available のときだけ） | start（stopped のときだけ）して available まで待つ |
| vpce | `{"type":"vpce","id":"vpce-.."}` | 設定を保存して削除（Interface 型だけ） | 保存した設定で作り直す。ID は変わる（state に記録） |
| nat | `{"type":"nat","id":"nat-.."}` | 経路と設定を保存して削除。EIP は残す | 同じ EIP で作り直し、経路を新しい NAT に付け替える |

各項目に `"enabled": false` を書くと、その項目は飛ばします。

## 順番

- down: schedule → rule → ecs → alb → vpce → nat → rds
- up: その逆です。DB とネットワークを先に戻し、スケジュールは最後に有効にします。

## 注意

- `dev_toggle_state.json` は消さないでください。up はこのファイルをもとに戻します。秘密情報は入っていません。
- RDS は、止めてから 7 日たつと AWS が自動で起動します。長く止めるなら、週に 1 回 down してください。
- NAT を消している間は、その経路が blackhole になります。プライベートサブネットからは外に出られません。
- VPC エンドポイントを消している間は、それを使うタスクが ECR や Logs に届きません。必要なら、パブリック IP を付けて起動してください。
- 料金は目安です（東京リージョンの公開価格からの概算）。実際は Cost Explorer で確認してください。
