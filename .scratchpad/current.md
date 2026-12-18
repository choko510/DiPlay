# 現在の状況

## PR #82 — 自動接続と自動前面表示

- 対象：[PR #82](https://github.com/choko510/DiPlay/pull/82) / `fix/auto-connect-reliability`。base `main`、Draft・未マージ。
- 自動接続の要求・重複排除・権限待機・上限付き再試行・明示的切断の抑制は `AutoConnectCoordinator` のまま。表示だけを `AutoDisplayCoordinator`（純粋状態機械）と `AutoDisplayDispatcher`（main Handler/Activity起動）に分離し、接続・Controller・AirPlay・USB/Bluetoothへ触れない。
- 既存セッションは `SHOW_CARPLAY`（`singleTask` + `NEW_TASK|SINGLE_TOP`）で同一 `CarPlayHostActivity` を前面化。`OPEN_CARPLAY` を使わないためSplit/DSP/レイアウトを変更しない。表示世代はディスパッチャが発行し、ホストの `onResume`/`onWindowFocusChanged`/Surface初フレームで確認する。Activity確認と映像到着を別々に記録する。
- `SHOW_CARPLAY`/`OPEN_CARPLAY` は受領時とディスパッチ直前に、設定・セッション・停止状態・表示世代・Activity所有権を再検証する。古いIntentや古いActivityのpause/focus/destroyは現在の表示世代・再試行・フォールバック・所有Activityを変更しない。`SHOW_CARPLAY` は接続・権限・VPN/Bluetooth/USBを開始しない。
- 安定化は1/2/4/8秒、最大5回・20秒で、同一要求の重複イベントは期限・試行回数を更新しない。Activity確認後は再試行を止め、pauseで再開。映像確認後2秒以内のpauseはランチャー奪取として再試行し、2秒以上安定した後のpauseは再表示しない。古い世代、セッション終了、切断、設定OFF、内部遷移、外部Settings画面（表示要求がある場合のみ）、`onUserLeaveHint` による明示的なアプリ離脱、画面OFFで抑制。USB/有効な手動OPENは実行中の自動表示要求をSUPERSEDEDで取り消す。新規の車両起動/新規ユーザー起動でリセット。
- 設定#3 `auto_show_carplay`（既定ON）を追加。既存の#1（車起動）#2（自動接続）は変更せず、#2がONのときだけ有効。日本語/英語の文言と通知チャンネルを追加。
- BOOTは既存の通知フォールバックを維持。自動表示が最終的に失敗し、既存セッションがある場合（BOOT/AUTO_CONNECT/SESSION）は `diplay_auto_display` 通知から検証済みの `SHOW_CARPLAY` を開く。セッションがない接続失敗では既存の起動通知/画面に委ね、壊れたホストを開かない。`SYSTEM_ALERT_WINDOW`/`moveTaskToFront`/非公開API/アクセシビリティは不使用。
- `ACTION_SCREEN_ON` は通常のスマートフォン画面点灯でも発生しACC ONを証明できないため、`DiPlaySessionService` の動的receiverはログだけに使う。SCREEN_ONでは前面表示も再接続も開始しない。`SCREEN_OFF` は再試行だけを取り消し、通信セッションを終了しない。プロセスがACC OFFで死亡した場合はACC ONを検知できず、BOOT_COMPLETED/USB attach/launcher起動のみ。TS10/K706の実機挙動は未検証。
- 設定#3 OFFでも既存の接続確立は `CarPlayHostActivity` の初回起動を必要とするため、自動接続時の初回ホスト起動は前面に出る。OFFで抑制するのは既存セッションの再表示・自動再前面化・再試行。ヘッドレス接続は未実装（今回の範囲外）。
- ローカル確認：common unit **512/512 PASS**（R2回帰テスト含む）、shared unit **756/756 PASS**、mobile/automotive lint（0 errors、各4件の既存warningのみ）、mobile/automotive `assembleDebug` PASS。Benchmarkモジュールなし。CIはリポジトリでGitHub Actionsが無効（`workflow_dispatch` もHTTP 422）のため未実行。
- **未検証：** TS10/K706（Android 10）実機で車両起動後の自動前面表示、OEMランチャーによる奪取、BAL拒否時の通知、設定#3の移行/OFF、明示的切断/設定画面/アプリ切替/ホーム直後の非表示、ACC OFF→ON（プロセス生存/キル）、Android 13+通知権限。`onUserLeaveHint` はホーム/履歴と外部設定を公開APIだけでは完全に区別できない。RobolectricのActivity生成を実機の前面表示成功と扱わない。
- 実機確認・残課題は [backlog.md](backlog.md)、設計契約は [decisions.md](decisions.md)。