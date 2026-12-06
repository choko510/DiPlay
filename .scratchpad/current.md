# 現在の状況 — PR #83（車速連動音量、Draft）

- 対象：[PR #83](https://github.com/choko510/DiPlay/pull/83) / ブランチ `t3/dd1d14c3` / base `main`。Draftのまま維持し、マージしない。最新コミットは `git log -1` を参照。
- 製品経路：`CarPlay MEDIA PCM → 既存DSP → 既存リミッター → 車速スカラー（L/R共通）→ PCM変換/AudioTrack`。速度は独立control channelで、`DspRuntimeConfig` の世代・HOTキュー・graph再構築・AudioTrack再生成を変更しない。
- 方式：停車時に最大6dBまで減衰し、速度上昇に伴い減衰を解除する。`attenuationDb = maxCompensationDb - speedCompensationDb`、`linearGain = 10^(-attenuationDb/20)`。ゲインは常に0.5〜1.0で、正のブーストや周波数特性変更は行わない。既存の worst-case PREAMP 予約と350ms待機は削除。Auto Headroomは変更しない。
- カーブ標準（0/30/60/80/100/120km/h）：0/0.8/2.0/2.75/3.5/4.0dB。弱0.5倍、強1.4倍、custom最大6dB。120km/h超は最終点でクランプ。停車時0dB、単調、連続。
- 平滑化：GPS推定 rise 1.0s / fall 0.5s、停車3km/h・再発進6km/h、stale 2.5s、制御0.45s・200ms tick・0.05dB通知閾値、native 250ms線形ランプ。同一targetの再送でランプを再開始しない。
- GPS喪失：2.5s保持し、その後0.6dB/sで「停車時最大減衰」へ戻す。unityへは戻さない。新規の有効Fixと受信状態の復帰が揃うまで解除しない。権限取消・provider無効・staleも同じ保持→停車床。初期測位なしは停車床。購読失敗は1秒間隔で再試行。
- 明示OFF/host離脱：0.6dB/sでunityへ。DSP OFFは既存設計どおり即時バイパスで、減衰を滑らかに解放する経路は未実装（音量段差は実機確認が必要）。手動音量は変更しない。
- 適用範囲：`DspStreamPolicy.allowsFullDsp` はMEDIAのみ。通話・Siri・ナビ・通知・アラートには車速段を適用しない。UIはON/OFF、preset、現在速度、GPS状態、要求/適用減衰、カーブ、停車時からの増加量、停車中の模擬速度テストを表示し、速度EQ UIは持たない。
- 永続化：schema 2は音量カーブのみ。schema 1の旧EQ値は読み込み時に破棄し、custom curveを現行6点へ再正規化する。壊れた/未知のschemaはOFFへフォールバックし、位置履歴・座標は保存しない。
- 診断：要求減衰、native current/target linear gain、raw GPS、fix age、GPS状態・精度、sequenceをUIから確認できる。入力/出力peak・RMSとnative timingは既存DSP診断にある。clipping回数・limiter GR・underrun・pipeline再構築回数は同じ速度スナップショットには未統合。
- 位置共有：`AndroidLocationHub` がプロセス内でLocationManager購読を共有し、consumer単位の開始/終了、最後のconsumerで解放する。車速とCarPlay iAP2測位は同じhubを使い、要求間隔は最も速いconsumerに合わせる。
- バックグラウンド測位：`DiPlaySessionService` はCarPlay session中のiAP2測位を `FOREGROUND_SERVICE_TYPE_LOCATION` の利用者として扱い、車速機能のON/OFFとは独立。Activity可視中にのみ起動し、更新だけではserviceを新規作成しない。fine permissionがない場合はlocation typeを付けない。追加失敗時は30s後に再試行する。車速側は毎tick権限を確認し、callbackなしの取消でも購読を止めて停車床へ戻る。
- telemetry：sink世代ごとのowner tokenとseqlock。旧sinkのcloseは新sinkの適用値を消さず、旧世代のreport/clearは拒否する。audio threadはCAS 1回のみでlock/allocationなし。

## 検証（この作業ツリー）

- `:shared:testDebugUnitTest :common:testDebugUnitTest`：187 suites / 1225 tests / 0 failures / 0 errors / 0 skipped（`--rerun-tasks`、最終変更後）。
- native `CC=<MSYS2 gcc> bash scripts/test_dsp_native.sh`：PASS（速度段の周波数平坦性、ステレオ、ランプ、44.1/48kHz、mono/stereo、HOT共存を含む）。
- `python scripts/check_jni_mapping.py`、`python scripts/check_public_tree.py`：PASS。
- `:mobile:assembleDebug :automotive:assembleDebug`：BUILD SUCCESSFUL。`:mobile:lintDebug :automotive:lintDebug`：BUILD SUCCESSFUL。
- `:common:lintDebug`：788 errors / 86 warnings / 2 hints。クリーンなHEAD worktreeの同一環境ベースラインと一致し、新規findingなし（lintは既存errorのためexit 1）。
- ASan/UBSan：ローカルMSYS2に `-lasan`/`-lubsan` が無く **BLOCKED_ENV**（再確認済み）。

## 未検証・残課題

- TS10/K706実機でのGPS精度、聴感（歪み・音量追随・音色）、通話/ナビ/アシスタント非適用、CPU/熱、長時間soakは未実施。実機合格とは主張しない。
- 実機で画面OFF/Activity停止中、CarPlay再接続、権限取消/再付与、省電力制限下の測位継続を確認する。測位開始後にfine permissionを付与した場合、CarPlay測位は再接続まで再購読されない。
- DSP OFF時の即時バイパスによる音量段差、AudioTrack再生成直後の適用値、reconnect時の減衰保持は実機で確認する。
- 速度スナップショットへのclipping/limiter GR/underrun/再構築回数の統合は未完了。
- native 250msランプは200ms制御tickで再targetされ得る。ACKループや再構築はないが、長い加速中はランプが追従し続ける。
- 実機・CI・ASan/UBSanの結果は未取得。