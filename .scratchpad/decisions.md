# 設計判断 — 変更時に守る契約

詳細な旧判断・レビュー経緯は[整理前の決定集](https://github.com/choko510/DiPlay/blob/7198329afeb0c77fe57a7d861e26a2ba7b651d02/.scratchpad/decisions.md)。**このファイルは現行実装に重要な判断だけ**を保持し、確認していない実機動作を断定しない。

## 自動接続

- **要求と接続の分離：** 「DiPlayを開いたときに接続」の起動判定は `AutoConnectCoordinator` が担当し、既存の `CarPlayBackgroundSession` / `CarPlayController` / USB自動起動処理へ委譲する。状態管理を二重化しない。
- **Bluetooth非自動化：** Bluetoothデバイスの常時監視・自動ペアリング・自動接続は追加しない。手動iPhone選択と、明示的に開始した無線CarPlayのRFCOMM処理だけを維持する。
- **起動キー：** 自動要求は起動ごとのキーで識別し、Activity再生成では同じキーを復元する。同一キーの `onResume` 連続呼び出しや `onNewIntent` で二重接続しない。新しい起動キーだけが、前回の権限拒否・試行上限を新しい試行としてリセットできる。`onNewIntent`では新しいユーザー起動・BOOT・USB通知を明示的に判別し、終端状態のときだけキーを更新する。設定画面への内部遷移や同じ操作の再配送ではキーを維持する。
- **ユーザー選択待ち：** iPhone選択は権限待ちと別の`WAITING_FOR_USER`として扱う。Activity再生成後も有効な要求があれば選択UIを復元する。明示的なキャンセルはその起動キーを終了済みとして記録し、同じキーの再評価では再表示しない。ランチャー等からの新しいユーザー起動だけが新しいキーで再開できる。「別のiPhoneをペアリング」はキャンセルではなく外部設定への移動なので要求を維持し、復帰時に一覧を再取得する。
- **権限待機と再生成：** 権限ダイアログ中は要求を失効させず、transport・自動要求世代・iPhone選択待ちを`savedInstanceState`へ保存する。通知権限は接続の必須条件ではないが、拒否後も要求世代を継続する。`onResume()`前に届いた古い権限結果は古い要求を再実行せず、復旧要求として記録し、`onResume()`で新しい起動キーを発行して評価する。有効な要求が既にある場合は復旧を重ねない。
- **再試行：** ホストActivity起動失敗だけを上限付き・バックオフ付きで再試行する。自動接続OFF、明示的切断、必須権限拒否、初期化失敗、既存セッション/teardown中は再試行しない。
- **復旧の所有：** コントローラ生成後の復旧は既存の `ReconnectAfterLossGate` と世代/owner epochに任せる。自動開始セッションに限り、自動接続OFF・ユーザー切断・権限拒否・試行上限でホスト復旧を抑制する。手動/USBセッションの復旧は変更しない。自動接続OFF後も、既に自動開始したセッションの復旧抑制判定は保持し、予約済み再試行を実行時に取り消す。
- **ホスト結果の通知：** `startActivity`成功は起動要求の受付にすぎない。ホストは自動接続世代を引き継ぎ、作成・セッション成立・セッション終了・起動失敗をCoordinatorへ直接通知する。ホームActivityのポーリングだけに状態遷移を依存させない。ホスト作成時は世代・有効要求・`STARTING`状態を検証し、無効化済みの自動接続Intentでは起動しない。`onNewIntent`の古い世代は無視し、既存ホストや接続中セッションを終了させない。
- **所有権移行と復旧：** USB/手動セッション開始時は自動接続世代を無効化し、古いホストコールバックを無視する。ホストもUSB Intent受信時に古い自動接続世代を破棄する。プロセス死亡で残った権限待ちは、現在の自動接続設定がONの場合だけ新しい要求として復旧する。セッション未成立のホスト終了は起動失敗として扱い、要求を残留させない。
- **起動フォールバック：** `BOOT_COMPLETED` からのActivity起動はOS/OEMが拒否し得る。起動前に通知を用意し、Activity起動後に取消す。非公開APIや権限回避は使わない。

## 自動表示

- **責務分離：** 自動接続の成否と表示は別。表示は `AutoDisplayCoordinator` が状態だけを決め、`AutoDisplayDispatcher` が main thread で `SHOW_CARPLAY` を送る。接続要求の再実行、`CarPlayController` の再生成、AirPlay/USB/Bluetoothの切断・再接続は行わない。
- **同一ホストの再利用：** 表示は既存の `CarPlayHostActivity`（`singleTask`）へ `SHOW_CARPLAY` + `NEW_TASK|SINGLE_TOP` を送る。`OPEN_CARPLAY` を使わないため、Split/DSP/レイアウトの初期化をやり直さない。二重Activityを作らず、既存セッションをそのまま前面化する。
- **成功判定：** `startActivity` 成功は表示成功ではない。ホストの `onResume` と `onWindowFocusChanged(true)` でActivity表示を確認し、Surfaceへの初回MAINフレームで映像到着を別に記録する。映像が来ないことだけを理由に再起動しない。映像確認前でもActivityが前面なら再試行を止める。
- **安定化：** 1/2/4/8秒の上限付き再試行、最大5回・20秒。pauseで前面が失われたら窓内で再試行する。映像確認後2秒以内のpauseは起動直後のランチャー奪取とみなし、2秒以上安定した後のpauseはユーザー離脱とみなして停止する。恒久的な前面競合はしない。
- **抑制：** 明示的切断、設定#3 OFF、内部設定遷移、外部Settings画面を開く操作（表示要求がある場合のみ）、明示的なアプリ離脱（`onUserLeaveHint`）、stale generation、期限切れ、セッション終了、画面OFFで表示要求を破棄する。`onUserLeaveHint` はホーム/履歴からの離脱を表すが、設定画面など同一アプリ外のActivity起動とも完全には区別できない。USB/手動OPENでホスト所有権が移った場合は、自動表示要求を再試行せず `SUPERSEDED` で破棄する。新規の車両起動と新規ユーザー起動で抑制をリセットする。OS/ランチャーとユーザー操作は完全には区別できないため、上限付き再試行と明示的な通知フォールバックを安全側の解とする。
- **設定#3：** `auto_show_carplay` は既定ON（既存ユーザーは移行不要）。#2（自動接続）がONのときだけ機能し、#1（車起動）とは独立。OFFでも接続確立に必要なホストの初回起動は残るが、既存セッションの再表示・自動再前面化・再試行は行わない。
- **Android 10 BAL：** FGSは前面扱いにならず、背景からのActivity起動は拒否され得る（例外なし）。`SYSTEM_ALERT_WINDOW`、`moveTaskToFront`、非公開API、アクセシビリティ、ダミーオーバーレイ、Full Screen Intentの濫用は使わない。拒否時は通知の `PendingIntent` でユーザーが明示的に開く。TS10/K706のOEM許可は実機で確認するまで成功と主張しない。
- **復帰経路：** フルブートは `BOOT_COMPLETED`、プロセス生存中の車両起動は既存の自動接続/明示起動経路で処理する。`ACTION_SCREEN_ON` はmanifest登録不可で、通常のスマートフォン画面点灯でも発生しACC ONを証明しないため、`DiPlaySessionService` の動的receiverはログだけに使う。SCREEN_ONでは前面表示も再接続も開始しない。プロセスがACC OFFで死亡した場合、ACC ONを検知するブロードキャストはなく、BOOT_COMPLETED/USB attach/ランチャー起動まで自動表示できない。
- **世代と所有権：** 表示世代、自動接続世代、通信セッションを別々に扱う。古い `SHOW_CARPLAY`/`OPEN_CARPLAY`、古いActivityのpause/focus/destroyは、現在の表示世代・再試行・通知・所有Activityを変更しない。`SHOW_CARPLAY` は表示専用で、接続・権限・VPN/Bluetooth/USBを開始しない。セッション終了後も「自動表示済み」の自動接続世代は保持し、同じセッションの切断復旧で再前面化しない。新しい車両起動/明示起動だけがリセットする。
- **通知フォールバック：** 背景起点（BOOT/AUTO_CONNECT/SESSION）の最終失敗時で、既存セッションがある場合だけ `diplay_auto_display` を出す。セッションなし・停止中は通知を出さず、既存の起動通知/画面に委ねる。ホスト前面確認・セッション終了・切断・設定OFF・内部遷移・明示的なアプリ離脱・車両起動で取り下げる。通知は表示要求の検証を通して `SHOW_CARPLAY` を直接開き、プロセス内トークンに依存しない。停止済みセッションを復活させない。

## 開発・証拠

- **固定ベース：** PR #45はfork mainを基準とし、上流差分を一括で取り込まない。EX-08の元 `source_review_state` は出典、現在のdispositionは審査結果。`NEED_EVIDENCE` は合格ではない。候補ごとに必要な挙動・テスト・権限を判断する。
- **品質ゲート：** docs/markdown/workflowのみの変更は静的チェックでよいが、製品/未知の変更は適切なunit/native/ビルド/JNI/instrumentationゲートを通す。スキップやキャッシュを実機試験と混同しない。CI結果はSHA単位で扱う。
- **プライバシー：** トレースは明示的opt-in・上限付き・ペイロードなし・端末内に限定。MAC/端末名/認証情報/音声・画面データを診断やLogcatに常時書かない。

## 有線接続

- **所有権：** USB permission、Controller、connection epoch、非同期startup/teardownを同じ有効世代で検証。古いretry・callback・closeが次セッションを破壊しない。閉鎖バリアを完了前に通過しない。
- **自動起動：** Apple USB attachはopt-in・初期OFF。現在の端末/descriptor/interface、USB permission、`MANAGE_USB`の入口制約を守る。VID/PIDで個体同一視せず、意図された再試行はdebounceで消さない。
- **USBMUX：** 永続IN requestは単一ownerに保ち、`requestWait(timeout)` は完了待ち継続とみなす。`null`・queue失敗・閉鎖とは区別し、bufferを勝手に再利用しない。
- **NCM：** CDC Unionからinterfaceを対応させ、送受信の証拠でreadyを認定。NTB16/NDP/MTU/paddingを境界検証し、不完全NTBの誤resyncを避け、処理量も有界に保つ。8秒観測/15秒hard timeoutを維持し、早いcontrol成功だけで画面準備完了にしない。
- **通信設定：** WIREDで不使用のhotspot資格情報を必須にしない。WIRELESSの検証・OS permissionは維持。BYD専用制御、root/appops書換え、無条件追加StartSessionは採用しない。

## 映像・Split・入力

- **LOCAL Split：** 分割はAndroid表示ペインだけの変更。AirPlay側のremote canvas/暗黙単一ViewArea wire互換を保つ。明示的ViewAreaではsafeAreaを全辺内包・偶数画素整列し、領域重複がなければ拒否。dynamic ViewAreaは別ゲート。
- **動画：** MAIN/ALTそれぞれのscreen ownerでcallback・keyframe要求・decoder停止・Surface解放を直列化。解放ACK前に新ownerを採用しない。Surface recoveryは実機計測までdefault-off。`receivedToCodecSurfaceReleaseMs` はパネル表示時刻ではない。
- **入力：** タッチのmoveはまとめても、down/up/cancel境界は黙って捨てない。上限に達した場合は全接触cancelで固着を防ぐ。
- **Host遷移：** hidden DSP paneはBackを奪わない。HostからのCarPlay/YouTube Split退出もSave/Discard/Continueを経由し、新しい退出要求が古い非同期遷移に上書きされない。ブラウザーの再利用/保存領域は検証済み電話identityに結ぶ。
- **接続と画面の分離：** 接続・復旧処理は画面を前面化してよい理由にならない。自動接続/USB自動起動は実アプリ起動だけを契機とし、設定・DSP・Menu表示中は自動要求を保留する（明示要求のみ前面化）。前面化の可否は`DiPlayUiFocus`と`IphoneUsbAutoLaunchSource`で判断し、古いセッションやpause中のOEM要求ではMenuを起動しない。Activity多重生成を避けるため、ホストは`singleTask`、Menu/設定は`REORDER_TO_FRONT`、DSPは`singleTop`を維持する。
- **画面遷移の宣言：** Androidは遷移元を先にpauseするため、開く側は`navigatingTo`、`finish()`で戻る側は`announceReturn`で遷移先を事前に宣言し、遷移先がresumeするまで保護を維持する。起動失敗時はトークンで同じ遷移だけを取り消し、元の画面へ戻す。
- **透過Activityによる割り込み：** USB接続イベントのようにAndroidが直接起動する透過Activityは`navigatingTo`を実行できない。受信Activityは`transientOverlayResumed`で覆われた画面を復元し、ユーザーが自分で別画面へ移った場合と区別する。
- **要求の再実行：** 保留要求は起動成功を確認してから破棄し、起動失敗時は保持して次のresumeで再検証・再実行する。
- **保護の解放条件：** 前面画面の保護はpauseでは解除せず、`onStop`（ホームや他アプリでDiPlayが前面を離れた）でのみ解除する。pauseはダイアログ・透過Activity・画面受け渡しを意味し、protected状態のままにする。
- **ハンドオーバー：** 無線→有線などの非同期再起動は接続処理と画面表示を分ける。旧接続終了後の再起動コールバックでも表示意図を再検証し、設定/Menu表示中は要求を保留する。iPhoneはidentity付きでdeferredへ（`hostLaunchState`＝分割状態と比率も保持）、CH341は`CarPlayUsbAttachDispatcher`の保留へ回し、どちらもCarPlay復帰時に自動再開する。保留できない場合のみ通知で明示導線を出す。
- **透過レシーバの所有権：** USB受信Activityは画面を所有せず、覆っている間だけ一時保護を追加し、終了時（`onDestroy`）に解放する。複数重なっても最後の1つが終了するまで保護を維持する。覆われた画面が既に`onStop`していた場合は、復帰しない限り保護を残さない。
- **復旧意図の明示：** ハンドオーバー後の再起動は`CarPlayHostRecovery`で復旧先を明示する。`WIRED_USB`だけがCH341保留へ回り、`RESTORE_TRANSPORT`（無線復旧）は`CarPlayHostRestartQueue`に保留する。CH341が接続されているだけで接続方式を変えない。
- **保留要求の更新：** 同一identity/sourceの保留要求は重複起動を避けるため1件に集約するが、新しい`hostLaunchState`は捨てずに採用する。

## 音声とDSP

- **マイク：** uplink開始は明示的voice request policyで制御し、Siri/通話等の分類とdownlink MEDIA動作を分離する。実機AEC/AGC合格を主張しない。
- **音声キュー：** 192 packetのdrop-newestを同一実機A/Bまで保持。RTP受信・デコード・AudioTrack処理・A/V時刻の問題を混ぜて評価しない。
- **DSP OFF：** master off/MEDIA限定/zero latency/PCM16 byte-identical bypassを維持。DSP失敗時は安全な旧経路に戻し、不確かなnative graphを続行しない。
- **graph寿命：** renderer/format epoch/generationに属するprepared/fallback状態を一貫して扱い、retire/closeはaudio callbackから隔離。解放失敗はそのrendererでstickyとし、次graphを無条件に公開しない。Seat/Convolver/fadeの遅延はトラックのformatと時間軸に合わせる。
- **HOT更新：** bounded queue、世代とowner fenceを利用し、queue generationをslot indexより先にpublish。UI/ファイル保存・大きなgraph構築や解放を音声処理経路に置かない。
- **ゲイン安全性：** 保護attenuationは即時、返還は関連モジュールgainの収束後に20ms ramp。判定にはキャンセル前のrequested dBではなく**現在の有効linear gain**を使い、最終サンプルを正確なtargetへ。ACKは実際に収束した後。待機中の旧rampもowner/format/generationで止める。
- **性能：** エミュレーターのwall p99・thread CPU p99を区別し、Debug/Release最適化差や競合実行時の尾部を明示。p99閾値を安易に緩めず、TS10/K706のCPU/遅延/熱/音質は別途確認。
- **車速連動音量：** 速度はプロファイルの世代・HOTキュー・graph再構築・AudioTrack再生成に含めない独立control channelとする。既存リミッター後段にL/R共通の単一スカラー（減衰0〜6dB、gain≤1）だけを適用し、EQ・Dynamic Bass・Smart Loudness・compressor・limiter・time alignment・手動音量を変更しない。停車時に最大減衰、速度上昇で減衰を解除する。GPS喪失は短時間だけ現在の減衰を保持し、fixが戻らなければunityではなく停車時減衰へ滑らかに戻す（異常で音量を上げない）。機能の明示OFFやhost離脱はunityへ緩やかに解放する。DSP master OFFは車速減衰のフェード完了後にbypassへ遷移し、非収束時はDSPを維持して跳ねを出さない。DSP処理失敗時は旧PCM経路へ0.6dB/sのallocation-free rampで戻す。復帰には新しいGPS Fixを要求し、旧速度を再生しない。MEDIA以外へ適用しない。worst-case PREAMP予約は持たず、Auto Headroomの設定は変更しない。

## 測位共有と診断

- **位置共有：** 車速とCarPlay iAP2はプロセス内の単一LocationManager購読をref-countで共有し、重複consumerを作らない。権限取消は即時に安全停止し、再付与は取消前fixを破棄して新しいfixを待って再購読する。権限を高頻度pollingしない。
- **診断：** 音声・座標・経路・PIIを記録しない。記録は明示操作の既定OFF・固定リング・上限付き。音声threadにfile I/O・allocation・JSON生成・blocking lockを置かず、未対応値は0ではなく「-」/nullで表す。

## DSP Studioの状態管理

- **タブ：** Studio（Macro/基本）、EQ（PEQ）、Spatial（Width/Mono Bass/Seat/M/S）、Dynamics（Smart Loudness/Dynamic Bass/Compressor系）、Advanced（Headroom/Cabin/Harmonic/Convolver/診断）。旧設定の編集到達性を保つ。
- **保存：** 編集中previewと確定Workspaceは別。runtime再生成は確定状態から復元し、未保存draftを永続化しない。presetは担当moduleだけ書き換える。
- **custom保存：** `custom1/custom2` は最後の確定Workspaceから対象profileだけ更新し、旧customファイルとジャーナル/rollback/recoveryで原子的な結果にする。FutureSchemaを破壊しない。
- **Cancel復元：** 開始時のrenderer ownerを保持し、存在したownerが消えたなら正当なownerから対象generation ACTIVEの証拠が得られるまで待つ。timeout時にSavedを偽装しない。
- **互換性：** schema v7・既存master設定・旧profile migration・Android AtomicFileを尊重。Windows Robolectric向けwriter差替えを製品実装へ持ち込まない。
