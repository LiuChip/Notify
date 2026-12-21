# 開発ガイド

[README](README.md) · [コントリビューション](CONTRIBUTING.md) · [セキュリティ](SECURITY.md)

この文書は現在のリポジトリのツールチェーンを説明します。製品要件と優先度は GitHub Issue を基準にします。

## ツールチェーン

| コンポーネント | バージョン |
| --- | --- |
| JDK | 21 |
| Gradle Wrapper | 9.6.0 |
| Android Gradle Plugin | 9.4.1 |
| Android SDK | API 37、minSdk 26 |
| Android NDK | 27.2.12479018 |
| CMake | 3.22.1 |

Notify リポジトリを取得したら、編集前にブランチと作業ツリーを確認してください。

```bash
git clone https://github.com/LiuChip/Notify.git
cd Notify
git status --short --branch
```

`local.properties` は端末固有の設定で Git の対象外です。SDK パス、署名ファイル、API Key、エンドポイント秘密情報をコミットしないでください。

## ビルドとテスト

```bash
./gradlew --version
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease :app:bundleRelease
```

通常の開発では変更に関係するテストだけを実行します。広範な回帰テストはリリース単位の作業完了時、必要な統合確認、または明示的な依頼がある場合に行います。テスト段階とリリース基準は[受け入れテスト表](../../../docs/ACCEPTANCE-MATRIX.md)を参照してください。

Release 署名はローカルビルドの必須条件ではありません。署名情報は保護されたローカル設定または CI secret に保管してください。

各 Release APK と AAB は 100,000,000 bytes 以下である必要があります。アプリ、モデル、データベース、添付ファイル、ランタイム、キャッシュの合計上限は 300,000,000 bytes です。ユーザーツールと専用依存関係は別に計測します。

実機確認には、ユーザーが指定したエミュレーターまたは実機を使います。対象端末を自動列挙して選ばないでください。エミュレーターの結果はメーカー固有のバックグラウンド挙動を証明しません。未実施の実機確認は保留と記録します。

## アプリ識別子の移行

表示名は `Notify`、Android applicationId は `com.github.liuchip.notify` です。Kotlin namespace は `com.example.qqaihelper` のままです。旧 applicationId のデータは自動移行されません。旧アプリで書き出し、新アプリに読み込んで確認し、確認完了までは旧アプリを残してください。API Key、エンドポイント秘密情報、第三者認可は別途設定または審査が必要です。[Issue #35](https://github.com/LiuChip/Notify/issues/35)を参照してください。
