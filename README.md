# javadrive

Utility for working with files and folders stored on your personal Google Drive.

[日本語](README.ja.md)

Note: javadrive is not a Google product.

## Intro

javadrive makes it easy to work with the files on Google Drive from a terminal, with commands
that behave like their Linux counterparts.

javadrive supports the following commands:

* auth: authorize javadrive to access your Google Drive
* generate-completion: print a tab completion script for zsh and bash
* cp: upload, download, or copy within Google Drive, optionally with encryption
* init: create a template configuration file
* ls: list the contents of a folder on Google Drive
* mkdir: create folders on Google Drive
* mv: move or rename a file or folder on Google Drive
* rm: move files and folders to the trash, or delete them permanently

Run `javadrive <command> --help` for the options of a command.

## Getting Started

1. You must have a JDK (version 21 or later) and Maven installed. On Debian and Ubuntu:
   `sudo apt install default-jdk maven`.
2. Build javadrive: `mvn package`. This runs the tests and creates `target/javadrive`.
3. Copy the executable to a directory in your `PATH`:
   `install -m 755 target/javadrive ~/.local/bin/`.
4. In the [Google Cloud Console](https://console.cloud.google.com/), create a project, enable
   the **Google Drive API**, and create an OAuth client ID of type **Desktop app** under
   "APIs & Services > Credentials". If the OAuth consent screen is in "Testing", add your own
   account as a test user.
5. Run `javadrive init` to create a template `~/.javadrive/config`, then fill in the client ID
   and client secret from the previous step.
6. Authorize javadrive to access your Google Drive files: run `javadrive auth`, open the URL it
   prints in a browser, and log in.

### The executable

`target/javadrive` is a single file that contains all of its dependencies. It only needs
Java 21 or later to run, so it can be copied to any machine.

* Linux and macOS: run it directly, as in `javadrive ls`.
* Windows: run `java -jar javadrive ls`. This form works on every OS.

The `javadrive` artifact built by GitHub Actions is the same file. Artifacts are delivered as a
zip, which drops the executable bit; run `chmod +x javadrive` after unpacking to run it directly.

### Tab completion

javadrive can complete its commands, options and the paths on Google Drive in zsh and bash. Write the completion script to
a file once, and load it from `~/.zshrc` (or `~/.bashrc`):

```sh
javadrive generate-completion > ~/.javadrive/completion
echo 'source ~/.javadrive/completion' >> ~/.zshrc
```

Write the file again after updating javadrive.

Completing a path asks Google Drive for the entries of the folder typed so far, so it takes a
moment and needs `javadrive auth` to be done. For `cp`, paths are completed once they start with
`drive:`; anything else is completed as a local file.

### Authorizing from a remote machine

The URL that `javadrive auth` prints can be opened in a browser on any machine.

* If the browser is on the **same machine**, the login completes on its own.
* If the browser is on **another machine** (for example when javadrive runs over SSH), the
  browser ends on a "This site can't be reached" page. Copy the URL from the address bar, which
  looks like `http://127.0.0.1:.../?code=...`, or just its `code` value, paste it into the
  terminal, and press Enter.

## Usage

Paths on Google Drive are absolute, with My Drive as `/`.

Every option also has a long form: `-l` is `--long`, `-r` is `--recursive`, `-f` is `--force`,
`-e` is `--encrypt` and `-v` is `--verbose`.

Commands print nothing when they succeed. With `-v`, every command prints a line for each step
it has completed, and the stack trace when it fails:

```
$ javadrive cp -rv photos drive:/backup/
photos -> drive:/backup/photos
photos/a.jpg -> drive:/backup/photos/a.jpg
```

The exit status is 1 when a command fails and 2 when
its arguments are wrong. Existing files are never overwritten.

### Listing files and folders

```sh
javadrive ls /Documents
javadrive ls -l /Documents      # also show size and modification time (UTC)
```

### Creating folders

```sh
javadrive mkdir /Documents/2026
```

### Moving and renaming

```sh
javadrive mv /Documents/a.txt /Documents/2026/     # move
javadrive mv /Documents/a.txt /Documents/b.txt     # rename
```

### Uploads, downloads and copies

`cp` works in all three directions. Prefix paths on Google Drive with `drive:` to tell them from
local paths, as with `scp`.

```sh
javadrive cp report.pdf drive:/Documents/          # upload
javadrive cp drive:/Documents/report.pdf .         # download
javadrive cp drive:/a.txt drive:/backup/           # copy within Google Drive
javadrive cp -r photos drive:/backup/              # a folder with its contents
```

While files are uploaded or downloaded, the progress is shown on one line, which is erased when
the transfer ends. With `-r`, the sizes and the percentage cover all files together, next to
the position and name of the file in transfer:

```
[3/120] photo.jpg  21.0 / 450.0 MB  4%
```

Nothing is shown when the output is not a terminal.

`-r` works in every direction. An existing folder is never merged into: if the destination
already has an entry of the same name, `cp` fails.

### Encryption

With `-e`, `cp` encrypts files before uploading them, so that Google Drive only stores
ciphertext, and decrypts them again when downloading.

```sh
javadrive cp -e secret.pdf drive:/backup/       # upload encrypted, as secret.pdf.enc
javadrive cp -e drive:/backup/secret.pdf.enc .  # download and decrypt, as secret.pdf
javadrive cp -re private drive:/backup/         # a folder, with every file in it encrypted
```

The key is derived from a passphrase, which is read from the environment variable
`JAVADRIVE_PASSPHRASE`, or asked for on the terminal when the variable is not set. The
passphrase is not stored anywhere: without it, the files cannot be decrypted by anyone.

* Encrypted files are marked by `.enc` at the end of their name. File and folder names
  themselves are not encrypted.
* When downloading with `-e`, files ending in `.enc` are decrypted and all others are downloaded
  as they are. Without `-e`, `.enc` files are downloaded as ciphertext.
* The contents are encrypted with AES-256-GCM, so a file that was modified on Google Drive fails
  to decrypt. The format is specific to javadrive.

### Removing files and folders

```sh
javadrive rm /Documents/b.txt       # move to the trash
javadrive rm -r /Documents/2026     # folders need -r
javadrive rm -f /Documents/b.txt    # delete permanently
```

`rm` moves entries to the trash, from where they can be restored in the Google Drive UI within
30 days. With `-f` they are deleted right away and cannot be restored.

## Files

| Path | Contents |
| --- | --- |
| `~/.javadrive/config` | OAuth client ID and client secret (edited by you) |
| `~/.javadrive/tokens/` | Token stored by `javadrive auth` |

On Linux and macOS, both are created so that only you can read them.

## Limitations

* Google Docs, Sheets and other Google documents cannot be downloaded (exporting is not
  supported). `cp -r` skips them with a warning.
* `cp -r` skips symbolic links when uploading, with a warning.
* Encrypting needs free space for a temporary copy of each file while it is uploaded.
* When a folder has several entries of the same name, the first one is used.

## Source

| File | Role |
| --- | --- |
| `Main.java` | Definition of the commands ([picocli](https://picocli.info/)) |
| `Config.java` | Creates and reads `~/.javadrive/config` |
| `Auth.java` | OAuth 2.0 login and token storage |
| `Crypto.java` | Encryption and decryption of file contents |
| `Progress.java` | Progress display of uploads and downloads |
| `DriveClient.java` | Resolves paths to IDs and calls the Drive API ([official client](https://github.com/googleapis/google-api-java-client-services)) |

## License

[MIT License](LICENSE)
