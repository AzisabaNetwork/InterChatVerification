# InterChat Verification Server

InterChat の初回連携用 Velocity プラグイン。専用プロキシで Minecraft のオンライン認証を行い、InterChat API の承認結果をログイン切断パケットで返す。

## 配備

1. Java 25 と Velocity 4.3.2-SNAPSHOT を用意する。`./gradlew build` で生成した `build/libs/InterChatVerification-1.0-SNAPSHOT.jar` を、専用 Velocity の `plugins/` に置く。
2. `velocity.toml` で `online-mode = true` と正の `login-ratelimit`（ミリ秒）を設定する。たとえば `login-ratelimit = 3000`。バックエンドを経由せず、Mod の信頼済み設定に登録した verify ホストにクライアントを直接接続させる。
3. 初回起動で生成される `plugins/interchat-verification/config.json` を編集し、PKCS#12 と対応する環境変数を配備して再起動する。設定や TLS ストアの読み込みに失敗するとログインを拒否する。

| 設定 | 内容 |
| --- | --- |
| `apiBaseUrl` | 承認ルートの直前までの HTTPS URL。引き継ぎ資料の構成では `https://api.example.net/interchat/auth/v1`。現行 InterChatServer をそのパスのまま公開する場合は `https://api.example.net/v1/auth`。 |
| `clientKeyStore` | クライアント証明書チェーンと秘密鍵を含む PKCS#12。既定は `client.p12`。相対パスはプラグインのデータディレクトリ基準。 |
| `clientKeyStorePasswordEnv` | PKCS#12 のパスワードを設定する環境変数名。既定は `INTERCHAT_VERIFY_KEYSTORE_PASSWORD`。 |
| `trustStore` | 承認先が私設 CA を使う場合の信頼済み CA を格納した PKCS#12。空欄なら JVM 既定の信頼ストア。 |
| `trustStorePasswordEnv` | 信頼ストアのパスワードを設定する環境変数名。既定は `INTERCHAT_VERIFY_TRUSTSTORE_PASSWORD`。 |
| `serviceTokenEnv` | Bearer が必要な承認先で使う環境変数名。既定は空欄。現行 InterChatServer では `VERIFICATION_SERVER_TOKEN` を指定し、API 側と値を揃える。 |

承認先の TLS 終端ではクライアント証明書を必須にし、verify サービスの ID にだけ内部承認ルートを許可する。TLS 終端から API への経路は非公開にする。

## Mod との通信契約 v1

- Velocity はログイン暗号化前に `interchat:verify` の Login Plugin Request を送る。ペイロードは 1 バイトの `0x01`。
- Mod の Login Plugin Response は successful を設定し、Minecraft のパケット外枠に続くペイロードを `0x01` と `request_id` の ASCII 43 バイトにする。追加の文字列長や JSON は不要。ID は 32 バイトをパディングなしの Base64URL で符号化した文字列。要求を開始していないクライアントは unsuccessful を返す。
- Velocity は元プロフィールの認証済み UUID で承認を呼ぶ。成功時は暗号化済みの同じ接続のログイン切断コンポーネントを返す。Adventure の翻訳キーは `interchat.verify.approved.v1`、第一翻訳引数のテキストが `exchange_code`。JSON の概形は `{"translate":"interchat.verify.approved.v1","fallback":"InterChat verification complete.","with":[{"text":"<exchange_code>"}]}`。Mod は自身が開始した verify 接続の暗号化後に、このキーと引数を解釈して HTTPS 交換へ進み、切断画面とログにはコードを渡さない。
- 承認失敗時の翻訳キーは `interchat.verify.failed.v1`。Minecraft 自体の認証失敗や設定不備などでは通常の切断理由になる。承認の応答を失った場合は、新しい連携要求でやり直す。
