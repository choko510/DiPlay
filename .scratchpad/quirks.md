# 現在も有用な環境上の注意

- **Windows/SDK:** `local.properties` がないcheckoutは `ANDROID_HOME`/`ANDROID_SDK_ROOT` を実際のSDKへ向ける。必要ならAndroid Studio JBRを `JAVA_HOME` に指定。個人環境の絶対パスはコミットしない。
- **Java/Robolectric:** Windows Java 25では一部テストが `libandroid_runtime.dll` access deniedになった。確認済みJBR 21を使う。Gradle daemonの一時設定変更は必ず戻す。
- **Bash/native:** PATHの `bash` が動かないWSL shimの環境ではGit Bash/MSYS2 UCRTを明示。GCCは `CC` にWindowsバックスラッシュ付きパスを渡すとbashが無言で失敗するため、`C:/msys64/ucrt64/bin` をPATHへ追加して `CC=gcc` を使う。ローカルMSYS2の `libasan`/`libubsan` 不在は `BLOCKED_ENV`。GitHub Actionsはリポジトリ設定で無効化されており、sanitizer workflowも起動できない。
- **行末:** Windows `core.autocrlf=true` で固定EX-08 JSONL/CSVがCRLFとなり、バイトhashが不一致になることがある。コミットされたLF内容と照合し、台帳を書き換えてごまかさない。
- **API 36.1 Espresso:** 2026-10-31時点でCompose interactionが `InputManager.getInstance()` 不在の初期化段階で停止。テストメソッド未実行のため製品不合格とはしない。API 35で実行する。
- **Emulator/計測:** 大きなandroidTest APKには十分なdata partitionが必要。高負荷並列ビルド時のwall p99を単独のthread CPU p99と混同しない。
- **AtomicFile:** Windows Robolectricのrenameが既存ファイルを置換しないケースあり。ホストテストのwriter注入とAndroid実機instrumentationの永続化検証を区別する。
- **MFi:** `DIPLAY_AUTH_ASSETS_DIR` は `offline-mfi` 自体ではなくその親を指す。秘密の認証資産をGitに含めない。
- **署名:** release鍵がない場合 `validateSigningRelease` はfail closed。debug署名による入替を製品署名・rollback成功と扱わない。
- **Actions:** docs-only・Draft・FROM-CACHE・cancel/retryを確認し、runの `head_sha` と実行済みtaskだけをPASSの根拠にする。このリポジトリはActions自体が無効で、`workflow_dispatch` もHTTP 422になるためCI結果を捏造しない。
- **動的receiver（API<33）：** `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` はAPI 28–32で `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` を要求し、未宣言だとRobolectric/実機で `SecurityException`。本プロジェクトは `Build.VERSION.SDK_INT >= 33` のときだけflag付き `registerReceiver`、それ未満はflagなしの直接呼び出しにする（`DiPlaySessionService` の画面ON/OFF受信）。
- **`onUserLeaveHint`：** ホーム/履歴へのユーザー離脱では呼ばれるが、アプリ自身が別Activity（外部Settingsなど）を開始した場合は呼ばれない。外部Settingsをこのコールバックだけで検出・抑制しない。
- **BALとRobolectric：** Robolectricは `startActivity` を記録するが、Android 10の背景Activity起動制限（FGSは前面扱いにならない）を再現しない。RobolectricでActivityが生成されたことを実機の前面表示成功の証拠にしない。
