# javadrive

個人の Google Drive にあるファイルやフォルダを扱うためのユーティリティ。

[English](README.md)

注: javadrive は Google の製品ではありません。

## 概要

javadrive を使うと、Google Drive 上のファイルを、Linux のコマンドと同じ感覚でターミナルから扱えます。

次のコマンドがあります。

* auth: javadrive に Google Drive へのアクセスを許可する
* generate-completion: zsh / bash 用のタブ補完スクリプトを出力する
* cp: アップロード、ダウンロード、Google Drive 内でのコピー (暗号化もできる)
* init: 設定ファイルのひな形を作る
* ls: Google Drive 上のフォルダの中身を一覧する
* mkdir: Google Drive 上にフォルダを作る
* mv: Google Drive 上のファイルやフォルダを移動する、または名前を変える
* rm: ファイルやフォルダをゴミ箱へ移動する、または完全に削除する

各コマンドのオプションは `javadrive <コマンド> --help` で確認できます。

## はじめに

1. JDK (21 以上) と Maven が必要です。Debian / Ubuntu では `sudo apt install default-jdk maven`。
2. javadrive をビルドする: `mvn package`。テストを実行し、`target/javadrive` を作ります。
3. 実行ファイルを `PATH` の通った場所に置く: `install -m 755 target/javadrive ~/.local/bin/`。
4. [Google Cloud Console](https://console.cloud.google.com/) でプロジェクトを作り、**Google Drive API** を
   有効にして、「API とサービス → 認証情報」で種類が **デスクトップ アプリ** の OAuth クライアント ID を
   作成する。OAuth 同意画面が「テスト中」の場合は、自分のアカウントをテストユーザーに追加します。
5. `javadrive init` を実行して `~/.javadrive/config` のひな形を作り、前の手順のクライアント ID と
   クライアント シークレットを記入する。
6. javadrive に Google Drive へのアクセスを許可する: `javadrive auth` を実行し、表示された URL を
   ブラウザで開いてログインします。

### 実行ファイル

`target/javadrive` は依存ライブラリをすべて含む単体のファイルです。実行には Java 21 以上だけが必要で、
どのマシンにもコピーするだけで動きます。

* Linux / macOS: `javadrive ls` のように直接実行できます。
* Windows: `java -jar javadrive ls` で実行します。この形はどの OS でも使えます。

GitHub Actions の成果物 (`javadrive`) も同じファイルです。成果物は zip で配布される都合で実行権限が
外れるので、直接実行する場合は展開後に `chmod +x javadrive` してください。

### タブ補完

zsh と bash で、コマンド、オプション、Google Drive 上のパスをタブで補完できます。補完スクリプトを一度ファイルに書き出し、
`~/.zshrc` (または `~/.bashrc`) から読み込みます。

```sh
javadrive generate-completion > ~/.javadrive/completion
echo 'source ~/.javadrive/completion' >> ~/.zshrc
```

javadrive を更新したら、ファイルを書き出し直してください。

パスの補完では、入力済みのフォルダの中身を Google Drive に問い合わせるので、少し時間がかかります。
`javadrive auth` が済んでいる必要があります。`cp` では、`drive:` で始まるものを Drive 上のパスとして
補完し、それ以外はローカルのファイルとして補完します。

### リモートのマシンからの認証

`javadrive auth` が表示する URL は、どのマシンのブラウザで開いても構いません。

* **同じマシン**のブラウザでログインした場合は、そのまま自動で完了します。
* **別のマシン**のブラウザでログインした場合 (SSH 先で javadrive を動かしているときなど) は、最後に
  「このサイトにアクセスできません」と表示されます。アドレスバーにある `http://127.0.0.1:.../?code=...`
  という URL、またはその `code` の値をターミナルに貼り付けて、Enter を押してください。

## 使い方

Google Drive 上のパスは、マイドライブを `/` とする絶対パスです。

どのオプションにも長い形があります。`-l` は `--long`、`-r` は `--recursive`、`-f` は `--force`、
`-e` は `--encrypt`、`-v` は `--verbose` です。

成功時は何も表示しません。`-v` を付けると、どのコマンドも完了した処理を 1 行ずつ表示し、失敗時には
スタックトレースも表示します。

```
$ javadrive cp -rv photos drive:/backup/
photos -> drive:/backup/photos
photos/a.jpg -> drive:/backup/photos/a.jpg
```

終了コードは、失敗時が 1、引数の誤りが 2 です。既存のファイルは上書きしません。

### ファイルとフォルダの一覧

```sh
javadrive ls /Documents
javadrive ls -l /Documents      # サイズと更新日時 (UTC) も表示
```

### フォルダの作成

```sh
javadrive mkdir /Documents/2026
```

### 移動と名前の変更

```sh
javadrive mv /Documents/a.txt /Documents/2026/     # 移動
javadrive mv /Documents/a.txt /Documents/b.txt     # 名前変更
```

### アップロード、ダウンロード、コピー

`cp` は 3 つの向きすべてで使えます。Google Drive 側のパスには `drive:` を付けて、ローカルのパスと
区別します (`scp` と同じ要領)。

```sh
javadrive cp report.pdf drive:/Documents/          # アップロード
javadrive cp drive:/Documents/report.pdf .         # ダウンロード
javadrive cp drive:/a.txt drive:/backup/           # Google Drive 内でコピー
javadrive cp -r photos drive:/backup/              # フォルダごと
```

アップロードやダウンロードの間は、進捗を 1 行で表示し、転送が終わると消します。`-r` の場合、
サイズと割合は全ファイルの合計で、転送中のファイルが何番目かと、その名前を並べて表示します。

```
[3/120] photo.jpg  21.0 / 450.0 MB  4%
```

出力先が端末でない場合は何も表示しません。

`-r` はどの向きでも使えます。既存のフォルダへのマージはしません。宛先に同名のエントリがあると
`cp` は失敗します。

### 暗号化

`-e` を付けると、`cp` はファイルを暗号化してからアップロードし、ダウンロード時に復号します。
Google Drive には暗号文だけが保存されます。

```sh
javadrive cp -e secret.pdf drive:/backup/       # 暗号化してアップロード (secret.pdf.enc になる)
javadrive cp -e drive:/backup/secret.pdf.enc .  # ダウンロードして復号 (secret.pdf になる)
javadrive cp -re private drive:/backup/         # フォルダごと、中のファイルをすべて暗号化
```

鍵はパスフレーズから導出します。パスフレーズは環境変数 `JAVADRIVE_PASSPHRASE` から読み、設定されて
いなければ端末で尋ねます。パスフレーズはどこにも保存しません。忘れると、誰にも復号できません。

* 暗号化したファイルは、名前の末尾に `.enc` が付きます。ファイル名やフォルダ名そのものは暗号化しません。
* `-e` を付けたダウンロードでは、`.enc` で終わるファイルを復号し、それ以外はそのままダウンロードします。
  `-e` を付けなければ、`.enc` のファイルは暗号文のままダウンロードされます。
* 中身は AES-256-GCM で暗号化するので、Google Drive 上で書き換えられたファイルは復号に失敗します。
  形式は javadrive 独自のものです。

### ファイルとフォルダの削除

```sh
javadrive rm /Documents/b.txt       # ゴミ箱へ移動
javadrive rm -r /Documents/2026     # フォルダには -r が必要
javadrive rm -f /Documents/b.txt    # 完全に削除
```

`rm` はゴミ箱へ移動します。30 日以内なら Google Drive の画面から復元できます。`-f` を付けると
その場で削除され、復元できません。

## 保存されるファイル

| パス | 内容 |
| --- | --- |
| `~/.javadrive/config` | OAuth クライアントの ID とシークレット (自分で編集) |
| `~/.javadrive/tokens/` | `javadrive auth` が保存するトークン |

Linux / macOS では、どちらも本人だけが読める権限で作成されます。

## 制限

* Google ドキュメントやスプレッドシートなどはダウンロードできません (エクスポート未対応)。
  `cp -r` では警告を出して飛ばします。
* `cp -r` でのアップロードでは、シンボリックリンクを警告を出して飛ばします。
* 暗号化では、アップロードの間、ファイルごとに一時的なコピーを置く空き容量が必要です。
* 同じフォルダに同名のエントリが複数ある場合は、最初の 1 件を対象にします。

## ソース

| ファイル | 役割 |
| --- | --- |
| `Main.java` | コマンドの定義 ([picocli](https://picocli.info/)) |
| `Config.java` | `~/.javadrive/config` の作成と読み込み |
| `Auth.java` | OAuth 2.0 のログインとトークンの保存 |
| `Crypto.java` | ファイルの中身の暗号化と復号 |
| `Progress.java` | アップロードとダウンロードの進捗表示 |
| `DriveClient.java` | パスを ID に解決し、Drive API ([公式クライアント](https://github.com/googleapis/google-api-java-client-services)) を呼ぶ |

## ライセンス

[MIT License](LICENSE)
