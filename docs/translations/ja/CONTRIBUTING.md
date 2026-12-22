# コントリビューションガイド

[README](README.md) · [開発ガイド](DEVELOPMENT.md) · [行動規範](CODE_OF_CONDUCT.md) · [セキュリティ](SECURITY.md)

`Notify` に関心を寄せていただきありがとうございます。バグ報告、機能提案、文書の改善、コードの貢献を歓迎します。

## 1. まず Issue から始める

コードを提出する前に、既存の [Issues](https://github.com/LiuChip/Notify/issues) を検索してください。

- バグには Bug テンプレートを使用します。
- 新機能には Feature テンプレートを使用します。
- 大きなリファクタリングは先に Issue を作成し、目標、対象外、リスク、受け入れ基準を明確にします。
- 一時的な実装計画、端末受け入れ記録、一時的なデバッグログをそのままリポジトリにコミットしないでください。
- 最終的にユーザーに役立つ情報は、安定した結論だけを `README.md`、`SECURITY.md`、`CHANGELOG.md` などの公開文書に反映してください。

製品要件と優先順位は GitHub Issues を基準にします。

## 2. 開発環境

Android Studio または同等の Android ツールチェーンを使用できます。正確な JDK、Android SDK、NDK、CMake のバージョンと、クリーンな端末でのビルド手順は [DEVELOPMENT.md](DEVELOPMENT.md) を参照してください。実機とエミュレーターは受け入れ確認に使います。端末データ、ADB ログ、エミュレーターイメージをリポジトリにコピーしないでください。

`local.properties`、署名ファイル、API Key、モデル Key、ユーザーデータ、機密情報を含むログをコミットしないでください。Release 署名は追跡対象外のローカル設定または CI Secret から設定してください。

## 3. よく使う検査

```bash
./gradlew :app:testDebugUnitTest --tests 'com.example.qqaihelper.data.ItemEditIntegrationTest'
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

通常の開発では変更範囲に関係するテストだけを実行します。毎回、全体の回帰テストを実行する必要はありません。受け入れ確認の段階と Release 基準は [docs/ACCEPTANCE-MATRIX.md](../../../docs/ACCEPTANCE-MATRIX.md) を参照してください。

Release ビルドと署名の制約は [DEVELOPMENT.md](DEVELOPMENT.md) を参照してください。署名設定がない成果物を配布可能な正式パッケージとして扱わないでください。

ローカルモデル、Python、文書解析、ツールパッケージ、通知のバックグラウンド処理に影響する変更では、Issue または Pull Request に次の内容を記載してください。

- 使用したビルド設定。
- JVM テストと端末テストの結果。
- 追加のローカル payload が必要かどうか。
- 実機で受け入れ確認を行ったかどうか。
- まだ確認していないリスク。

## 4. コードとアーキテクチャの要件

- Kotlin の公式スタイルに従い、純粋なロジックを優先してユニットテスト可能にします。
- UI にデータベースやツール実行の詳細を直接持たせないでください。
- Agent ツールは、モデルの文章による説明を信頼せず、アプリ側で権限、引数、副作用を再確認してください。
- ネットワークリクエスト、ファイル入力、Python の出力、ログにはサイズ、時間、ライフサイクルの上限を設けてください。
- 永続化フィールドを追加するときは、データ移行、旧データとの互換性、失敗時のロールバックを検討してください。
- 一つの画面の問題を直すために、別の Repository、LLM クライアント、ツールプロトコルを複製しないでください。
- システムプロンプトに Key、エンドポイント、端末パス、その他の秘密情報を含めないでください。

## 5. 文書とリポジトリの衛生

リポジトリには安定して再利用できる公開文書だけを残します。

- `README.md` ではプロジェクトの範囲、使い方、データ移行、ビルド手順を説明し、言語と文書の索引を提供します。
- 主要文書を更新するときは、[`docs/translations/`](../README.md) の対応する 4 言語の翻訳も確認し、内容をそろえてください。
- `SECURITY.md`：セキュリティ境界と脆弱性の報告。
- `CONTRIBUTING.md`：協力ルール。
- `DEVELOPMENT.md`：開発環境とビルドの手引き。
- `CHANGELOG.md`：ユーザー向けの変更履歴。
- `docs/ACCEPTANCE-MATRIX.md`：ホスト、エミュレーター、実機、リリースの受け入れ要件。
- ライセンス、行動規範、Issue/Pull Request テンプレート。

次の内容はコミットしないでください。

- Android SDK、NDK、エミュレーターイメージ、Docker イメージ、Gradle キャッシュ。
- `build/`、`.cxx/`、`.externalNativeBuild/`、APK/AAB、テストレポート、一時スクリーンショット。
- ADB/Logcat 出力、実機情報、ユーザー添付ファイル、API リクエスト全文。
- ホストの絶対パス、一時的な引き継ぎ文書、古い Plan、バッチ受け入れ証拠、個人の作業メモ。

ローカルデータを整理するときは、Android Studio/SDK Manager、Docker の標準クリーンアップ機能、または OS のごみ箱を優先してください。削除対象の個人パスや端末データを文書またはコミット記録に書かないでください。

## 6. Commit と Pull Request

コミットメッセージには作業の経緯ではなく、変更の結果を記載してください。例：

```text
fix(agent): persist tool result before rendering final answer
docs: clarify local build artifacts and security boundaries
refactor(schedule): introduce unified organized item model
```

Pull Request には少なくとも次の内容を記載してください。

- 変更の目的と関連 Issue。
- 影響範囲と既知の対象外。
- テストコマンドと結果。
- データベース、権限、ネットワーク、互換性への影響。
- 受け入れ確認が未完了の場合、その項目。エミュレーターで成功した結果を実機で成功したかのように記載しないでください。

## 7. セキュリティ上の問題

API Key、個人データ、悪用可能な詳細を公開 Issue、Pull Request、ログに掲載しないでください。報告手順は [SECURITY.md](SECURITY.md) に従ってください。
