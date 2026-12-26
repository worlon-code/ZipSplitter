# Zip splitter for Android

Splits a big zip into smaller, ordinary zips that each stay under a size you set, such as 30 MB. It comes with a Home screen widget that sets the size and opens the file picker.

- Splits with no internet. Your zips never leave the phone.
- Looks for a newer version in this repository's releases once a day when you open it, and installs it after you say yes. That is the only thing it uses the internet for.
- Copies the files inside as they are, so passwords, dates and names stay the same.
- Has keys for Gmail, Outlook, Discord and WhatsApp, and keeps sizes that you name yourself. The email keys are 18 MB, because email makes files bigger and its limit is 25 MB.
- Lets you leave out files before you split.
- Shares the zips one by one and marks those you shared, or shares all at once.
- Lists your past splits, to share them again or delete them.
- Goes on saving while you use other apps or turn the screen off, and shows how far it is in a notification.
- Cuts a single file that is over your size into pieces, and can rejoin them.
- Saves to `Download/Zip splitter`. Needs Android 10 or later.

## Build on your computer

1. Open this folder in Android Studio and let it finish loading. It downloads what it needs.
2. Press **Run** to try the app on a phone or an emulator.

## Your signing key

The release key already exists. Don't make another one: phones refuse an update signed with a different key. Keep `signing-key.jks` and `keystore.properties` backed up somewhere private and never commit them. See [RELEASING.md](RELEASING.md).

## Release

Raise `versionCode` and `versionName` in `app/build.gradle`, then push a tag that matches `versionName`, such as `v1.4`. GitHub Actions builds the signed APK and publishes the release. The steps, the signing secrets and what to do when it fails are in [RELEASING.md](RELEASING.md).

The app offers the newest release whose tag is higher than its own version and that holds an `.apk`. It can only see releases while this repository is public.

## Tests

Each push runs the tests and builds the app in GitHub Actions. That build is signed with a key made for it alone unless the secrets are there, so it can't replace the installed app. Put `[device test]` in the commit message, or press **Run workflow**, to also try the app on emulated Android 10 and 15 phones.

## Code

- `Zip.java`: reads, plans, writes and rejoins zips. It uses no Android code.
- `Tree.java`: the files of a zip by folder, with their ticks. It uses no Android code either.
- `Files.java`: the file picker's files and Downloads.
- `Share.java`: shares saved zips and marks them.
- `Work.java`: the job in hand, on its own thread.
- `Saver.java`: keeps a save going in the background, with its notification.
- `Update.java`: finds, downloads and installs a new release.
- `MainActivity.java`, `FilesActivity.java`, `PastActivity.java` and `SizeWidget.java`: the screens and the widget.
- `test/device.py`: uses the app on an emulator and compares what it saved with the original.
