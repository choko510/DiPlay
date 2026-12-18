# 現在の状況 — PR #83（車速連動音量、Draft・origin/main統合済み）

- 対象：[PR #83](https://github.com/choko510/DiPlay/pull/83) / ブランチ `t3/dd1d14c3` / base `main`。Draftのまま維持し、マージしない。R3のHEADは `git log -1` を参照。
- 製品経路：`CarPlay MEDIA PCM → 既存DSP → 既存リミッター → 車速スカラー（L/R共通）→ PCM変換/AudioTrack`。速度は独立control channelで、`DspRuntimeConfig` の世代・HOTキュー・graph再構築・AudioTrack再生成を変更しない。
- 方式：停車時に最大6dBまで減衰し、速度上昇に伴い減衰を解除する。`attenuationDb = maxCompensationDb - speedCompensationDb`、`linearGain = 10^(-attenuationDb/20)`。ゲインは常に0.5〜1.0で、正のブーストや周波数特性変更は行わない。既存の worst-case PREAMP 予約と350ms待機は削除。Auto Headroomは変更しない。
- カーブ標準（0/30/60/80/100/120km/h）：0/0.8/2.0/2.75/3.5/4.0dB。弱0.5倍、強1.4倍、custom最大6dB。120km/h超は最終点でクランプ。停車時0dB、単調、連続。
- 平滑化：GPS推定 rise 1.0s / fall 0.5s、停車3km/h・再発進6km/h、stale 2.5s、制御0.45s・200ms tick・0.05dB通知閾値、native 250ms線形ランプ。R3ではパラメータを変更せず、0→100km/hのシミュレーションで単調性・連続性・収束を確認した。
- GPS喪失：2.5s保持し、その後0.6dB/sで「停車時最大減衰」へ戻す。unityへは戻さない。新規の有効Fixと受信状態の復帰が揃うまで解除しない。権限取消・provider無効・staleも同じ保持→停車床。初期測位なしは停車床。
- 明示OFF/host離脱：0.6dB/sでunityへ。DSP master OFFは車速減衰のフェード完了を待ってから既存の安全なbypassへ遷移し、非収束時はDSPを維持する（跳ねを出さない）。DSP処理失敗時はallocation-freeの `PcmFallbackRamp` で旧PCM経路へ0.6dB/sで戻す。
- 適用範囲：`DspStreamPolicy.allowsFullDsp` はMEDIAのみ。通話・Siri・ナビ・通知・アラートには車速段を適用しない。UIはON/OFF、preset、現在速度、GPS状態、要求/適用減衰、ネイティブgain、診断、記録を表示する。
- 位置共有：`AndroidLocationHub` のプロセス内単一listenerをref-countし、車速とCarPlay iAP2が同じ購読を共有する。fine permission取消時はiAP2を安全停止し、再付与時は取消前のfixを破棄して新しいfixを待ってから再購読する。権限の高頻度pollingはしない。
- バックグラウンド測位：`DiPlaySessionService` はCarPlay session中のiAP2測位を `FOREGROUND_SERVICE_TYPE_LOCATION` の利用者として扱い、車速ON/OFFと独立。Activity可視中にのみ起動し、更新だけではserviceを新規作成しない。fine permissionがない場合はlocation typeを付けない。
- telemetry：sink世代ごとのowner tokenとseqlock。旧sinkのcloseは新sinkの適用値を消さず、旧世代のreport/clearは拒否する。audio threadはCAS 1回のみでlock/allocationなし。
- 診断スナップショット：入力peak/RMS、リミッタ前/後peak・GR、車速後peak、最終PCM peak、位置別clipping、処理時間avg/p95/max、予算超過、AudioTrack/DSP再構築、underrun、native error、経路/owner/DSP/車速/fallback、GPS raw/filtered/fix age/accuracy/valid、location consumer数、FGS状態を統合。未対応値は `null`/「-」で表示し、0を捏造しない。
- 診断記録：既定OFF、診断画面で開始した場合のみ約1Hz。固定リング（600サンプル/128イベント）、PIIなし、座標・音声・経路を記録しない。CSV/JSONをDownloadsへ書き出し。音声threadでのfile I/O・allocation・JSON生成・blocking lockはない。
- 並行性監査：JNIのhandle leaseがdestroyとprocess/updateの競合を防ぎ、releaseはactive callの完了を待つ。Kotlin側のhandle再読込はJNIの世代検証で拒否される。速度スカラー更新とreleaseのUAF/data raceは観測されず、R3では新たな同期機構を追加していない。

## 検証（この作業ツリー）

- `:shared:testDebugUnitTest :common:testDebugUnitTest --rerun-tasks`：189 suites / 1236 tests / 0 failures / 0 errors / 0 skipped。
- native `CC=gcc bash scripts/test_dsp_native.sh`：PASS（速度段の周波数平坦性、ステレオ、ランプ、44.1/48kHz、mono/stereo、HOT共存、診断counterを含む）。
- `python scripts/check_jni_mapping.py`、`python scripts/check_public_tree.py`：PASS。
- `:mobile:assembleDebug :automotive:assembleDebug`：BUILD SUCCESSFUL（6 APK生成）。`:mobile:lintDebug :automotive:lintDebug`：PASS。
- `:common:lintDebug`：788 errors / 86 warnings / 2 hints（既存baselineと一致。lintは既存errorのためexit 1）。新規findingなし。
- ASan/UBSan：ローカルMSYS2に `-lasan`/`-lubsan` が無く **BLOCKED_ENV**。workflowには `scripts/test_dsp_native.sh --sanitize` があるが、GitHub Actionsはリポジトリ側で無効化されており起動できない。

## 未検証・残課題（実車/実機）

- TS10/K706実機でのGPS精度、聴感（歪み・音量追随・音色）、通話/ナビ/アシスタント非適用、CPU/熱、長時間soakは未実施。実機合格とは主張しない。
- 実機で画面OFF/Activity停止中、CarPlay再接続、権限取消/再付与、省電力制限下の測位継続を確認する。権限再付与のコード経路は単体テスト済み。
- DSP OFF/ON、AudioTrack再生成、CarPlay再接続、preset/最大幅変更時の音量段差と減衰保持は実機で確認する。
- 診断ON/OFFの実機CPU・音声glitch影響、CSV/JSONの実機保存先・共有導線を確認する。
- 実機・CI・ASan/UBSanの結果は未取得。CIはリポジトリ設定でActionsが無効。