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

Phones accept an update only when it is signed with the same key as the installed app, so you make one key and keep it. Do this once, in Android Studio's **Terminal** on Windows:

```
& "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe" -genkeypair -keystore signing-key.jks -alias zipsplitter -keyalg RSA -keysize 4096 -validity 18250 -dname "CN=Zip splitter"
copy keystore.properties.example keystore.properties
```

It asks for a password of your choice, which stays hidden as you type. Open `keystore.properties` and put the same password after `password=`. Git ignores both files. Never commit or share them, and back them up somewhere private.

## Release

1. Raise `versionCode` and `versionName` in `app/build.gradle`.
2. Build the signed app in the same Terminal. It lands in `app/build/outputs/apk/release/app-release.apk`.

   ```
   $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
   .\gradlew.bat assembleRelease
   ```
3. On GitHub open **Releases**, then **Draft a new release**. Make a tag that matches `versionName`, such as `v1.3`, add the `.apk` and publish.

The app offers the newest release whose tag is higher than its own version and that holds an `.apk`. It can only see releases while this repository is public.

GitHub Actions can do steps 2 and 3 instead: push the tag, with these two Actions secrets in place. `KEYSTORE_BASE64` is the base64 of `signing-key.jks`, and `KEYSTORE_PASSWORD` is its password.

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
