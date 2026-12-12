# javadrive

個人の Google Drive を、Linux のコマンドと同じ感覚で管理する CLI。

## ビルド

JDK 21 以上と Maven が必要です (`sudo apt install maven`)。

```sh
mvn package                                      # テストを実行し、target/javadrive を作る
install -m 755 target/javadrive ~/.local/bin/    # PATH の通った場所に置く
```

`target/javadrive` は依存ライブラリをすべて含む単体の実行ファイルです。実行には Java 21 以上だけが必要で、
コピーするだけで動きます。

- Linux / macOS: `javadrive ls` のように直接実行できます。
- Windows: `java -jar javadrive ls` で実行します (この形はどの OS でも使えます)。

GitHub Actions の成果物 (`javadrive`) も同じファイルです。成果物は zip で配布される都合で実行権限が外れるので、
直接実行する場合は展開後に `chmod +x javadrive` してください。

## 初期設定

1. [Google Cloud Console](https://console.cloud.google.com/) でプロジェクトを作り、**Google Drive API** を有効にする。
2. 「API とサービス → 認証情報」で、種類が **デスクトップ アプリ** の OAuth クライアント ID を作成する。
   (OAuth 同意画面が「テスト中」の場合は、自分のアカウントをテストユーザーに追加する)
3. `javadrive init` を実行し、`~/.javadrive/config` にクライアント ID とシークレットを記入する。
4. `javadrive auth` を実行し、表示された URL をブラウザで開いてログインする。

### リモート (SSH 先) での認証

`javadrive auth` が表示する URL は、どの PC のブラウザで開いても構いません。

- **同じ PC のブラウザ**でログインした場合は、そのまま自動で完了します。
- **別の PC のブラウザ**でログインした場合は、最後に「このサイトにアクセスできません」(This site can't be reached) と表示されます。
  そのときアドレスバーにある `http://127.0.0.1:.../?code=...` という URL (またはその `code` の値) を、
  ターミナルに貼り付けて Enter を押してください。

## 使い方

パスはマイドライブを `/` とする絶対パスです。

```sh
javadrive ls -l /Documents
javadrive mkdir /Documents/2026
javadrive mv /Documents/a.txt /Documents/2026/     # 移動
javadrive mv /Documents/a.txt /Documents/b.txt     # 名前変更
javadrive rm /Documents/b.txt                      # ゴミ箱へ移動 (フォルダには -r)
javadrive rm -f /Documents/b.txt                   # ゴミ箱を経由せず完全に削除 (復元不可)

# cp は Drive 側のパスに drive: を付ける (scp と同じ要領)
javadrive cp report.pdf drive:/Documents/          # アップロード
javadrive cp drive:/Documents/report.pdf .         # ダウンロード
javadrive cp drive:/a.txt drive:/backup/           # Drive 内でコピー
javadrive cp -r photos drive:/backup/              # フォルダごと (-r はどの向きでも使える)
```

- 成功時は何も表示しません。失敗時は終了コード 1 (引数の誤りは 2) を返します。
- `rm` は完全な削除ではなくゴミ箱への移動です (30 日以内なら Drive の画面から復元可能)。`rm -f` は完全に削除し、復元できません。
- 既存のファイルは上書きしません。

## 保存されるファイル

| パス | 内容 |
| --- | --- |
| `~/.javadrive/config` | OAuth クライアントの ID とシークレット (自分で編集) |
| `~/.javadrive/tokens/` | `javadrive auth` が保存するトークン |

Linux / macOS では、どちらも本人だけが読める権限で作成されます。

## 構成

| ファイル | 役割 |
| --- | --- |
| `Main.java` | サブコマンドの定義 ([picocli](https://picocli.info/)) |
| `Config.java` | `~/.javadrive/config` の作成と読み込み |
| `Auth.java` | OAuth 2.0 の認証とトークンの保存 |
| `DriveClient.java` | パスを ID に解決し、Drive API ([公式クライアント](https://github.com/googleapis/google-api-java-client-services)) を呼ぶ |

## 制限

- Google ドキュメント / スプレッドシートなどはダウンロードできません (エクスポート未対応)。
- `cp -r` でのダウンロードでは、Google ドキュメント類を警告を出して飛ばします。アップロードではシンボリックリンクを飛ばします。
- 同じフォルダに同名のエントリが複数ある場合は、最初の 1 件を対象にします。

## ライセンス

[MIT License](LICENSE)
