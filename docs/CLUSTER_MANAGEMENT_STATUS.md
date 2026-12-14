# クラスター管理UI: 実装状況と参照資料

**更新日:** 2026-12-12  
**対象:** Android版 Nezumi AI の端末間GGUFクラスター機能

## 概要

クラスター画面、招待による接続、層割り当ての基礎は実装済みです。ただし、提供された画面案にある全画面・全操作が揃った状態ではなく、複数端末での分散推論も未検証です。現状は「実機で基盤テスト済み、製品機能としては未完了」です。

## 現在実装されている範囲

- ドロワー、モデル管理画面、および「プリセット / モデル」画面のモデルタブからクラスター管理画面を開けます。プリセット / モデル画面では、PDF案に合わせて単独チャットカードの直下に入口を表示し、接続状態とノード数を示します。
- GGUFサービスでホスト招待の発行・接続待ち、招待JSONの貼り付けまたはQR読み取りによる参加、ノード一覧の更新ができます。
- 招待はAndroid Keystoreの証明書を使ったTLS接続で保護し、証明書SHA-256 pinningと一回限りの秘密値で認証します。招待の有効期限は2分です。
- RPCデータはTLSトンネルからアプリ管理のAF_UNIXソケットペアへ中継します。未認証のRPC TCP待受は公開しません。
- ノード一覧からワーカーを選び、ホスト・ワーカーごとのGGUF transformer block数を入力して配置を適用できます。適用時はモデルをアンロードし、配置を設定した後、同じモデルを再ロードします。
- Android 17以降のローカルネットワーク権限要求と、QR読み取り時のカメラ権限要求があります。
- 通信方式のUSBはUSBテザリングで作られたIPネットワーク（`rndis*` / `usb*`）を利用します。USBホスト/アクセサリ通信やADB forwardによる直接USBプロトコルではありません。
- クラスターAPIはGGUFサービス側に実装されています。LiteRTサービスはクラスター配置をサポートせず、非対応エラーを返します。
- 提供パッチにあったHTTP JSON-RPCはローカルAPIに取り込まれています。`POST /rpc`、`/jsonrpc`、`/v1/rpc`で`ping` / `health`、`models.list`、`generate`を扱います。これはクラスター間のllama.cpp RPCとは別のAPIです。

## 参照した資料

PDFはこの文書と同じ`docs`ディレクトリに保管しています。画像ZIP、会話に添付された画像、パッチはリポジトリには含めていないため、再利用する場合は元ファイルを別途保管してください。

| 資料 | 内容と実装への利用 |
|---|---|
| [`Nezumi AI クラスター管理UI.pdf`](<Nezumi AI クラスター管理UI.pdf>) | クラスター画面の画面遷移・状態表示・操作案の主資料。ページ画像と照合して要件を整理しました。 |
| `NezumiAIクラスター管理UI_pages.zip` | PDFの12ページをPNG化した資料。各ページのUI要素を確認する際に使用しました。 |
| `image-1797076949099.png`、`image-1797076960384.png` | 会話に添付された補足画像。画面案の確認資料として参照しました。 |
| `local-rpc-http-20261212.patch` | ローカルHTTP APIにJSON-RPCを追加するパッチ。HTTP JSON-RPC実装とテストの参考にしました。クラスターRPCの認証・転送方式を定義する資料ではありません。 |

### 画面案（PNG 12ページ）の要約

| ページ | 画面・主な要求 |
|---:|---|
| 1 | クラスター概要。モデル、接続台数、総メモリ、層の配分、ホスト/ワーカー一覧、通信方式フィルター、ノード選択・追加。 |
| 2 | デバイス追加。USB/Wi-Fiの切り替え、近隣端末の検索、QR接続、IP手入力。 |
| 3 | ノード詳細。担当層、負荷、遅延、帯域、メモリ、温度、通信方式変更、切断。 |
| 4 | チャット画面のクラスター台数表示。 |
| 5 | モデル管理画面からクラスターを設定する入口。 |
| 6 | Wi-Fiホストの招待QR、短いコード、有効期限、招待再生成。 |
| 7–8 | USBペアリング時にホストとワーカーの双方で確認コードを照合する画面。 |
| 9 | ワーカーモード。Wi-Fi/USB選択、QR読み取りまたはコード入力による参加。 |
| 10 | ノード選択と自動/手動の層割り当て。メモリ不足端末の選択抑止、ロード開始。 |
| 11 | モデル転送の進捗、端末別状態、転送速度・残り時間、キャンセル/バックグラウンド化。 |
| 12 | 生成詳細にクラスター担当台数・端末別の層範囲を表示。 |

## 未完了項目

### P0 — 実機での分散推論を完了する

- [ ] **2台以上のAndroid端末でE2E検証**: ペアリング、ノード表示、実モデルのロード、複数端末への配置、生成完了まで通す。現在の実機検証はPixel 8a 1台での基盤テストまでです。
- [ ] **USBテザリング検証**: 2台を接続し、ネットワークIFの検出、招待、TLS、RPC、生成まで確認する。USBの直接接続とUSBテザリングをUI・ヘルプでも区別する。
- [ ] **配置操作の排他制御**: [`ModelManager.applyClusterPlacement`](../app/src/main/java/com/nezumi_ai/data/inference/ModelManager.kt)は状態取得、アンロード、配置設定、再ロードが一連の排他操作になっていません。並行したロード/アンロードとの競合を防ぎ、失敗時のモデル・配置状態を定義する。
- [ ] **切断・再接続と障害回復**: ノード単位の切断操作、接続終了時の状態更新、再接続、ホスト/ワーカーのサービス再起動を実装・検証する。RPC異常終了時に`:gguf`プロセスが異常終了する可能性があるため、メインアプリへの影響と復帰手順も確認する。

### P1 — 画面案との差分を埋める

- [ ] **ペアリングUI**: 現状は招待JSONをQR表示/読み取りまたは貼り付けて接続します。画面案の短い確認コード、両端末での照合、期限表示・再生成、USBペアリング専用画面は未実装です。
- [ ] **ノード追加・詳細**: 近隣端末の発見、IP手入力、ノード詳細画面、個別切断、通信方式変更を追加します。現在取得できる情報は接続方式、アドレス、デバイス数、空き/総メモリ、遅延などに限られ、画面案の温度・負荷・帯域等は揃っていません。
- [ ] **割り当て支援**: 現状のUIはblock数を手入力します。メモリ見積もりに基づく選択抑止や自動最適化は未実装です。
- [ ] **転送フローの要否を確定**: 画面案にはモデル転送UIがありますが、アプリ内の転送画面・再開可能な転送プロトコルは未実装です。llama.cpp RPCでモデル/重みをどう扱うかを確認してから、転送要否・対象・失敗時の再開仕様を決めます。
- [ ] **チャット連携**: チャットヘッダーの接続台数と、生成詳細の端末別担当層表示は未実装です。
- [ ] **状態の永続化**: ノード一覧・配置・選択状態をアプリ再起動後に復元する仕組みはありません。認証情報の保存範囲や失効方法を含めて設計します。

### P2 — 品質・権限・回帰確認

- [ ] Pixel 8aで招待QRの表示/読み取り、Android 17ローカルネットワーク権限の許可・拒否、カメラ権限の拒否を画面経由で確認する。
- [ ] 招待期限切れ、誤った招待、ワーカー離脱、配置失敗、モデル再ロード失敗を含むUI/APIテストを追加する。
- [ ] 全単体テストを安定して通す。現在の全件実行では、`MemoryEstimatorTest.estimateParams_defaultsAreReasonable`が`nBatch`を512と期待する一方、実装値1024のため失敗しました。また同じ全件実行でペアリングテストのタイムアウトも発生しました。クラスター/RPC関連テストの個別実行はその後成功しています。

## 検証記録

| 検証 | 結果 |
|---|---|
| `:app:compileDebugKotlin` | 成功 |
| `:app:externalNativeBuildDebug` | 成功 |
| クラスター/RPC関連の単体テスト | 個別実行で成功 |
| Pixel 8a / Android 17のネイティブRPC・TLSインストルメンテーションテスト | 3件成功 |
| `:app:installDebug` | Pixel 8a 1台へインストール成功 |
| 複数台の分散推論、USBテザリング、画面経由のQR操作 | 未検証 |

## 実装の参照先

- [クラスター管理画面](../app/src/main/java/com/nezumi_ai/presentation/ui/fragment/ClusterManagementFragment.kt)
- [TLS招待・RPCトンネル・ノード管理](../app/src/main/java/com/nezumi_ai/data/inference/cluster/ClusterRpcWorkerManager.kt)
- [招待TLS・証明書pinning](../app/src/main/java/com/nezumi_ai/data/inference/cluster/PairingTransport.kt)
- [Keystore端末ID](../app/src/main/java/com/nezumi_ai/data/inference/cluster/AndroidPairingIdentity.kt)
- [TLSとローカルRPCソケットの中継](../app/src/main/java/com/nezumi_ai/data/inference/cluster/TlsRpcTunnel.kt)
- [GGUFサービス](../app/src/main/java/com/nezumi_ai/data/inference/remote/GgufInferenceService.kt)
- [LiteRTサービス](../app/src/main/java/com/nezumi_ai/data/inference/remote/LiteRtEngineService.kt)
- [クラスターAIDL](../app/src/main/aidl/com/nezumi_ai/data/inference/remote/IRemoteInferenceEngine.aidl)
- [ローカルHTTP JSON-RPC](../app/src/main/java/com/nezumi_ai/data/inference/localapi/LocalApiHttpServer.kt)
- [JSON-RPCテスト](../app/src/test/java/com/nezumi_ai/data/inference/localapi/LocalApiJsonRpcTest.kt)

