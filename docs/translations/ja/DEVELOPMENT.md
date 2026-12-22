# 開発環境とビルドの手引き

[README](README.md) · [コントリビューション](CONTRIBUTING.md) · [セキュリティ](SECURITY.md)

この文書は、クリーンな開発端末でリポジトリから作業を始めるための手順です。現在のリポジトリ設定と CI が実際に使うツールチェーンを記録しています。Gradle 設定または CI が更新された場合は、この文書も更新してください。製品の方向性と機能の優先順位は GitHub Issues を基準にします。

## 1. 現在のビルド基準

Android メインプロジェクトの現在の要件は次のとおりです。

| 項目 | 現在の要件 |
| --- | --- |
| JDK | 21（`.github/workflows/android-ci.yml` と一致） |
| Gradle | Wrapper 9.6.0（`gradle/wrapper/gradle-wrapper.properties` で固定） |
| Android Gradle Plugin | 9.4.1（`gradle/libs.versions.toml` で固定） |
| Android SDK Platform | API 37（`compileSdk` / `targetSdk`） |
| Android NDK | 27.2.12479018（`app/build.gradle.kts` で固定） |
| CMake | 3.22.1（`app/build.gradle.kts` で固定） |
| Python 3 | 一部のパッケージング・検査テストに必要。Android APK のビルド時に使うランタイム依存ではありません。 |

アプリの `minSdk` は 26 です。これらは現在のソースコードが要求する値であり、将来のツールバージョンを保証するものではありません。該当する SDK Platform、NDK、CMake は Android Studio の SDK Manager からインストールしてください。ビルドエラーを回避するために `compileSdk`、`targetSdk`、NDK、Gradle のバージョンを独自に下げないでください。

通常の Debug ビルドでは、スマートフォンやエミュレーターを接続する必要はありません。Docker、Termux payload、ローカルモデルの重み、API Key も不要です。`localllm` は任意のローカルモデルモジュールです。通常のビルドのためにモデルの重みをダウンロードまたはコピーしないでください。

## 2. ソースの取得とローカル設定

```bash
git clone https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

既存の開発ブランチから作業を続ける場合は、まずブランチと作業ツリーの状態を確認し、GitHub Issue の指示に従ってブランチを切り替えるか作成してください。他の端末のキャッシュ、SDK、エミュレーターイメージ、個人用の一時引き継ぎファイルをリポジトリにコピーしないでください。

初回ビルドの前に Git、JDK 21、Android SDK Platform API 37、NDK 27.2.12479018、CMake 3.22.1 をインストールします。Android Studio からコンポーネントをインストールするか、既存の Android SDK を使用できます。Gradle Wrapper はリポジトリの設定に従って Gradle 9.6.0 と Maven 依存関係をダウンロードします。初回ビルドにはネットワーク接続と追加のディスク容量が必要です。

Android Gradle Plugin は SDK Manager または Android Studio を通じて Android SDK を参照します。IDE が SDK パスを設定していない場合は、リポジトリのルートに端末専用の `local.properties` を作成できます。このファイルは Git の対象外です。

```properties
sdk.dir=/本机/Android/Sdk
```

これは書式の例です。現在の端末の実際のパスに置き換えてください。`local.properties` をコミットしないでください。

## 3. よく使うビルドと検査

リポジトリのルートで実行します。

```bash
# Java/Gradle の実行環境を確認
java -version
./gradlew --version

# 変更に関係する Kotlin/JVM テスト
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'

# Android 静的検査
./gradlew :app:lintDebug

# Debug APK
./gradlew :app:assembleDebug

# Release APK と AAB（それぞれ 100 MB の上限を検査）
./gradlew :app:assembleRelease :app:bundleRelease
```

`dev` と `master` への push および Pull Request では、CI が上記の検査を実行し、Debug APK と未署名 Release APK もスキャンします。Python 3 がインストールされている場合は、次の軽量検査をローカルで再現できます。

```bash
python3 -B -m unittest discover -s tools/termux -p 'test_packaging.py'
python3 -B -m unittest discover -s tools -p 'test_check_no_bundled_ocr.py'
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/debug/app-debug.apk
python3 tools/check_no_bundled_ocr.py app/build/outputs/apk/release/app-release-unsigned.apk
```

署名済みビルドを検査する場合は、上記の Release APK のパスを実際の APK パスに置き換えます。失敗時は実行したコマンドと、秘密情報を削除したエラー情報を記録してください。端末パス、通知、認証情報、ユーザーデータを含むログを公開またはコミットしないでください。

Debug APK は通常 `app/build/outputs/apk/debug/app-debug.apk` に生成されます。個人用テスト端末へのインストールは任意です。開発者が端末を明示的に選び、インストール対象のアプリ識別子を確認してください。エミュレーターと自動テストは、通知権限、バックグラウンド制限、システム設定への遷移、再起動後の復旧、メーカー固有の省電力動作について、実機での受け入れ確認に代わるものではありません。実行していない手順は「未確認」と記録してください。

## 4. Release 署名

Release 署名は通常の Debug ビルドに必要ありません。ビルドスクリプトは、ローカルの `local.properties` に必要な設定がすべてある場合に限り Release 署名設定を作成します。設定がない場合、生成される Release 成果物はそのまま配布できる正式な署名済みパッケージではありません。読み込む設定キーは次のとおりです。

- `RELEASE_STORE_FILE`
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

署名ファイルとパスワードは、安全なローカル設定または保護された CI Secret からのみ設定してください。鍵、署名ファイル、API Key、非公開エンドポイントをソースコード、Issue、ログ、テストデータ、スクリーンショットに含めないでください。この手引きの例示パスを実際の設定にそのまま使わないでください。

## 5. 任意の Termux/CPython payload

通常の `assembleDebug` に `termuxPayloadDir` は必要ありません。CPython ランタイム payload を含む特定の variant を検証またはビルドすると明確に決めた場合に限り、検証済み payload を別途用意し、`app/build.gradle.kts` の要件に従って次のファイルを用意してください。

- `bootstrap-arm64-v8a.zip`
- `bootstrap-arm64-v8a.zip.sha256`
- `jniLibs/arm64-v8a/libpython3.so`

次に、ローカル Gradle プロパティ `-PtermuxPayloadDir=<payload目录>` で指定します。payload は該当する Issue またはツールの説明に従ってソースからビルドするか、安全な方法で取得してください。ランタイム payload、Docker イメージ、ビルドキャッシュ、実験用ディレクトリを通常のソースコード変更に含めないでください。`task33CpythonSpike` と `task33NativeLauncherSpike` は実験用のスイッチであり、通常の開発・リリース手順には含まれません。

## 6. 実機受け入れ確認の範囲

変更が端末上の動作に関係するときに、端末での確認が必要です。少なくとも次の確認を区別してください。

- **自動テスト/ユニットテスト**：純粋なロジック、Repository、プロトコル、状態機械。
- **エミュレーター確認**：画面レイアウト、通常の操作、権限フロー、再現可能なシナリオ。
- **実機確認**：実際の通知元、通知アクセス権、バックグラウンドでの維持または停止、アプリ再起動、リマインダー発火、メーカー固有のシステム動作。

実機の接続、インストール、アンインストール、アプリデータの消去、システム設定の変更を行う前に、対象端末と操作範囲を確認してください。root の使用を前提にしないでください。ユーザーファイルや無関係なアプリのデータを削除しないでください。凍結解除リスト、画面ロック、ネットワーク、権限、その他の環境条件が結果に影響した場合は記録します。ただし機密情報は記録しないでください。

## 7. 成果物、キャッシュ、データの管理

次の項目はローカル専用または生成データであり、コミットしないでください。

- `local.properties`、署名情報、API Key、エンドポイント認証情報。
- Android SDK/NDK、エミュレーターイメージ、Gradle/Maven キャッシュ。
- `build/`、`.gradle/`、`.cxx/`、`.externalNativeBuild/`、APK/AAB、テストレポート。
- 端末ログ、通知や添付のサンプル、テストスクリーンショット、ユーザーデータベース。

ビルド成果物とキャッシュは通常、Git の対象外であるディレクトリまたはユーザーディレクトリにあります。ディスク容量が不足した場合は、まず実際の使用量を確認し、Android Studio/SDK Manager、Gradle、または OS の管理機能を使ってください。範囲が不明な一括削除を実行したり、ユーザーデータをキャッシュと誤認して削除したりしないでください。キャッシュの削除によってソースコードやテスト結果が変わることはありません。

## 8. Notify の識別子とアプリデータの移行

アプリの表示名は `Notify`、Android applicationId は `com.github.liuchip.notify` です。Kotlin の `namespace` とソースパッケージは `com.example.qqaihelper` のままです。不要なディレクトリ移動は行いません。リポジトリは `https://github.com/LiuChip/Notify` です。

旧版と新版の applicationId が異なるため、Android は旧版のアプリデータを自動で引き継ぎません。移行時は旧版でバックアップを書き出し、新版に読み込んで予定、タスク、下書き、プロフィール、会話、添付ファイルを確認してください。確認が終わるまでは旧版をインストールしたままにしてください。API Key、エンドポイント秘密情報、第三者認可は新版で再設定または再確認が必要です。詳細は [Issue #35](https://github.com/LiuChip/Notify/issues/35) を参照してください。

## 9. 定向テストと受け入れ基準

通常の開発では変更に関係するテストだけを実行します。例：

```powershell
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew.bat :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.NotificationProcessingStoreTest'
./gradlew.bat :localllm:testDebugUnitTest --tests 'com.example.qqaihelper.localllm.PluginManagerStorageBudgetTest'
```

受け入れ確認の段階と Release 基準は [docs/ACCEPTANCE-MATRIX.md](../../../docs/ACCEPTANCE-MATRIX.md) を参照してください。実機テストはメンテナーが指定した端末の準備ができてから実行し、自動列挙によって対象端末を選ばないでください。実行していない実機項目は未確認のままにしてください。
