# Zip splitter for Android

Splits a big zip into smaller, ordinary zips that each stay under a size you set, such as 30 MB. It comes with a Home screen widget that sets the size and opens the file picker.

- Splits with no internet. Your zips never leave the phone.
- Looks for a newer version in this repository's releases once a day when you open it, and installs it after you say yes. That is the only thing it uses the internet for.
- Copies the files inside as they are, so passwords, dates and names stay the same.
- Cuts a single file that is over your size into pieces, and can rejoin them.
- Saves to `Download/Zip splitter`. Needs Android 10 or later.

## Build

Each push builds the app in GitHub Actions. Open the newest run under **Actions** and download `zip-splitter-apk`. Put `[device test]` in the commit message, or press **Run workflow**, to also try the app on emulated Android 10 and 15 phones.

To let these builds update an app that is already installed, add the release key to the repository's Actions secrets: the base64 of `signing-key.jks` as `KEYSTORE_BASE64`, and its password as `KEYSTORE_PASSWORD`. Without them a build is signed with a debug key and can't replace the installed app. Never commit the key.

## Release

Raise `versionCode` and `versionName` in `app/build.gradle`, then push a tag with the same name, such as `v1.2`. With the two secrets in place, GitHub Actions builds the app, signs it and creates the release. The app offers any release whose tag is higher than its own version and that holds an `.apk`. Android accepts an update only when it is signed with the same key as the installed app, so keep that key safe.

On a computer, open the folder in Android Studio, or run `./gradlew assembleRelease`.

## Code

- `Zip.java`: reads, plans, writes and rejoins zips. It uses no Android code.
- `Files.java`: the file picker's files and Downloads.
- `Work.java`: the job in hand, on its own thread.
- `Update.java`: finds, downloads and installs a new release.
- `MainActivity.java` and `SizeWidget.java`: the screen and the widget.
- `test/device.py`: uses the app on an emulator and compares what it saved with the original.
