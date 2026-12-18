# 未完了・根拠待ち

## P0 — 受入れを止めているもの

- [ ] PR #82: TS10/K706（Android 10）実機で、車両起動→自動接続→既存 `CarPlayHostActivity` の自動前面表示を確認する。OEMランチャーが直後に奪うケース、BAL拒否で `startActivity` が無言失敗するケース、通知フォールバック、設定#3 ON/OFF、明示的切断・設定画面・アプリ切替・ホーム直後に再表示しないこと、映像到着の有無、Split/DSP併用をログと画面で確認する。`ACTION_SCREEN_ON` が通常の画面点灯でも発生しACC ONを証明しないため、SCREEN_ONだけでは前面表示しないことも確認する。RobolectricのActivity生成を前面表示成功と扱わない。
- [ ] PR #82: ACC OFF→ON復帰（`DiPlaySessionService` 生存/プロセス死亡の両方）、画面OFF→ON、iPhone既接続、BOOT_COMPLETED、USB attachの各経路で自動表示の抑制/再開が設計どおりか確認する。プロセス死亡後のACC ONは検知不能であることを受入れ条件に明記する。
- [ ] PR #82: TS10/K706（Android 10）でBOOT_COMPLETEDのActivity起動可否と通知フォールバック、Android 13+通知権限、Bluetooth/無線権限拒否、Activity再生成、USB+無線の競合、明示的切断後の非再接続を実機確認。Robolectric成功を実機接続成功と扱わない。
- [ ] PR #82: 自動開始セッションのホスト復旧抑制と、手動/USBセッションの既存バックオフ再試行が実機ログで期待どおり分離されることを確認。

- [ ] TS10/K706 + iPhoneで有線NCM/IPv6→TUN、AirPlay映像/タッチ/音声、Siri・通話・AEC/AGC、ルーティング・音量を実機確認。SH M20の結果で代替しない。
- [ ] MAIN/ALT、Surfaceの停止/再生成、rotation/safeArea/HID、Full/LOCAL Splitの同一Controller/Session維持を20サイクルで検証。
- [ ] DSPのバイパス、THD/ヘッドルーム/レイテンシ、A/V同期、CPU/RSS/FD/温度/アンダーラン、30〜60分soakを対象端末で計測。
- [ ] Android 10 TS10/K706でApple USB自動起動（初期OFF）の `MANAGE_USB` 制約、chooser/permission拒否・再試行、20回抜差し、ナビ再起動後の既接続端末、wireless→wired・Split保持を確認。VID/PIDのみで同一端末と判定しない。
- [ ] F8-01 MAIN/ALT RECORD前の切断復旧、F8-02 4MiB RTSP body互換、F8-03 4セッション上限・解放を実トラフィックで検証。
- [ ] SH-M27でDSP Splitのinset、スクロール境界、ComposeView実測を確認。既に解消したC-00は再オープンしない。
- [ ] API 35でP2 ComposeのSave/Discard/Continue操作テストを実行。API 36.1のEspresso初期化失敗はテスト結果ではない。
- [ ] 公式リリース署名で更新・既存設定の引継ぎ・インストール済みのロールバックを検証。debug署名を代用しない。
- [ ] PR #82: R2レビューP1/P2（stale表示/接続Intentの分離、表示専用SHOWの再検証、世代分離、SCREEN_ONのACC非証明、`onUserLeaveHint`、20秒/5回の重複非更新）のローカル修正・回帰テストは完了。再レビューとTS10/K706実機確認を待つ。G8は `NO_GO_THIS_RUN` のまま扱う。

## P1 — 計測してから判断

- [ ] 車速連動音量（Draft PR #83）をTS10/K706実機で受入れ: GPSのみでの速度取得（トンネル・停車・低速でのヒステリシス）、GPS喪失2.5s保持→停車床、音量追随の聴感（歪み・音色変化・ポップ・段差なし）、通話/ナビ/アシスタントに適用されないこと、CPU負荷、バックグラウンド再生中の挙動。
- [ ] 車速連動とCarPlay iAP2測位の共有FGS `location` を、Android 10 TS10/K706実機の画面OFF・Activity停止・省電力制限下で確認する。権限取消/再付与時のiAP2再購読は実装・単体テスト済みで、実機確認が残る。
- [ ] 車速カーブの速度ポイント編集UIは未実装。要求減衰とnative適用値の表示は実装済み。
- [ ] 車速のASan/UBSanを利用可能な環境で実行する（現状はローカル `-lasan`/`-lubsan` 不在、GitHub Actionsもリポジトリ設定で無効のためBLOCKED_ENV）。
- [ ] DSP OFFのフェード後bypass、OFF/ON・preset変更・最大幅変更・AudioTrack再生成・CarPlay再接続時の音量段差・減衰保持を実機確認する（コード経路とfallback rampは実装済み）。
- [ ] 診断記録のON/OFF時CPU影響、CSV/JSONの実機保存・共有、1Hz記録の長時間動作を確認する。

- [ ] 音声192-packet drop-newest方針の変更は同一端末A/Bで遅延・欠落・再接続を比較してから。
- [ ] 動画の `receivedToCodecSurfaceReleaseMs` と**実表示遅延**を分け、MAIN/ALT、復旧、CPU/GC/FD/soakを記録。Surface recoveryは証拠が揃うまでdefault-off。ログ処理の最適化も実測後。
- [ ] NCM `AUTO` / `NO_STATUS_POLLING` のfirst-frame・`SCREEN_STREAM_OPENED`・timeoutを同端末で比較。
- [ ] USB接続中に `queue()==false` / `requestWait()==null` を再現。単なるtimeoutで永続requestを破棄しない。
- [ ] Stage3は時刻計測のみ。追加StartSessionやステータス制御要求は実際の因果が示されるまで無効。

## P2 — 条件付き候補

- [ ] EX-08 `NEED_EVIDENCE` とPass15 delta 4/24/28/44を個別の実機証拠で再審査。古い判定台帳はGit履歴を参照。
- [ ] 動的ViewArea、`ROTATION_SQUARE_CANVAS`、vendor codec override、無条件StartSession再試行は `NO_GO_THIS_RUN`。
- [ ] upstream一括取り込み・BYD OEM固有機能・root/appops権限書換え・複数ゲート混合コミットは採用しない。必要な場合も個別候補として独立審査。