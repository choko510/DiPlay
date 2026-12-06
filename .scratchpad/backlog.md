# 未完了・根拠待ち

## P0 — 受入れを止めているもの

- [ ] TS10/K706 + iPhoneで有線NCM/IPv6→TUN、AirPlay映像/タッチ/音声、Siri・通話・AEC/AGC、ルーティング・音量を実機確認。SH M20の結果で代替しない。
- [ ] MAIN/ALT、Surfaceの停止/再生成、rotation/safeArea/HID、Full/LOCAL Splitの同一Controller/Session維持を20サイクルで検証。
- [ ] DSPのバイパス、THD/ヘッドルーム/レイテンシ、A/V同期、CPU/RSS/FD/温度/アンダーラン、30〜60分soakを対象端末で計測。
- [ ] Android 10 TS10/K706でApple USB自動起動（初期OFF）の `MANAGE_USB` 制約、chooser/permission拒否・再試行、20回抜差し、ナビ再起動後の既接続端末、wireless→wired・Split保持を確認。VID/PIDのみで同一端末と判定しない。
- [ ] F8-01 MAIN/ALT RECORD前の切断復旧、F8-02 4MiB RTSP body互換、F8-03 4セッション上限・解放を実トラフィックで検証。
- [ ] SH-M27でDSP Splitのinset、スクロール境界、ComposeView実測を確認。既に解消したC-00は再オープンしない。
- [ ] API 35でP2 ComposeのSave/Discard/Continue操作テストを実行。API 36.1のEspresso初期化失敗はテスト結果ではない。
- [ ] 公式リリース署名で更新・既存設定の引継ぎ・インストール済みのロールバックを検証。debug署名を代用しない。
- [ ] 修正後の二回目独立レビューはユーザー指示により `NOT_RUN`。G8は `NO_GO_THIS_RUN` のまま扱う。

## P1 — 計測してから判断

- [ ] 車速連動音量（Draft PR #83）をTS10/K706実機で受入れ: GPSのみでの速度取得（トンネル・停車・低速でのヒステリシス）、音量追随の聴感（歪み・音色変化・ポップ・段差なし）、通話/ナビ/アシスタントに適用されないこと、CPU負荷、バックグラウンド再生中の挙動。
- [ ] 車速連動のバックグラウンド測位: `DiPlaySessionService` の Foreground Service type に `location` を追加し、Android 8+/14+ の制限下でActivity停止中も測位更新が継続することを実機確認（現状は購読オブジェクトが残るだけでOSが配信を止め得る）。
- [ ] 車速連動のGPS購読を既存 `AndroidCarPlayLocationProvider` と共有するか判断（現在は機能別に別購読。同時有効時は購読2本）。
- [ ] 車速カーブの速度ポイント編集UIは未実装。要求減衰とnative適用値の表示は実装済み。
- [ ] 車速のオンデマンド診断スナップショット（raw GPS・fix age・limiter GR・clipping回数・HOT generation/ACK・underrun・pipeline再構築回数）を一括表示する。
- [ ] 車速のASan/UBSanを利用可能な環境で実行する（現状は `-lasan`/`-lubsan` 不在でBLOCKED_ENV）。

- [ ] 音声192-packet drop-newest方針の変更は同一端末A/Bで遅延・欠落・再接続を比較してから。
- [ ] 動画の `receivedToCodecSurfaceReleaseMs` と**実表示遅延**を分け、MAIN/ALT、復旧、CPU/GC/FD/soakを記録。Surface recoveryは証拠が揃うまでdefault-off。ログ処理の最適化も実測後。
- [ ] NCM `AUTO` / `NO_STATUS_POLLING` のfirst-frame・`SCREEN_STREAM_OPENED`・timeoutを同端末で比較。
- [ ] USB接続中に `queue()==false` / `requestWait()==null` を再現。単なるtimeoutで永続requestを破棄しない。
- [ ] Stage3は時刻計測のみ。追加StartSessionやステータス制御要求は実際の因果が示されるまで無効。

## P2 — 条件付き候補

- [ ] EX-08 `NEED_EVIDENCE` とPass15 delta 4/24/28/44を個別の実機証拠で再審査。古い判定台帳はGit履歴を参照。
- [ ] 動的ViewArea、`ROTATION_SQUARE_CANVAS`、vendor codec override、無条件StartSession再試行は `NO_GO_THIS_RUN`。
- [ ] upstream一括取り込み・BYD OEM固有機能・root/appops権限書換え・複数ゲート混合コミットは採用しない。必要な場合も個別候補として独立審査。
