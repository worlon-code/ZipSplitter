# Zip splitter for Android

Splits a big zip into smaller, ordinary zips that each stay under a size you set, such as 30 MB. It comes with a Home screen widget that sets the size and opens the file picker.

- Splits with no internet. Your zips never leave the phone.
- Looks for a newer version in this repository's releases once a day when you open it, shows what's new, and installs it after you say yes. That is the only thing it uses the internet for.
- Copies the files inside as they are, so passwords, dates and names stay the same.
- Can make big photos smaller before the split, if you ask it to. iPhone photos and screenshots become JPG files. Your own zip isn't changed.
- Can take the place where they were taken out of photos.
- Has keys for Gmail, Outlook, Discord and WhatsApp, and keeps sizes that you name yourself. The email keys are 18 MB, because email makes files bigger and its limit is 25 MB.
- Shows which files Gmail refuses, such as .exe, and puts them in zips of their own.
- Can also make one zip for each main folder, or split into a number of zips.
- Lets you leave out files before you split, and shows what's in each zip.
- Shares the zips one by one and marks those you shared, or shares all at once.
- Adds a short note to a zip that you share, with its number and how to open it. You can switch this off.
- Lists your past splits, to share them again or delete them.
- Goes on saving while you use other apps or turn the screen off, and shows how far it is in a notification. When it's done, share the next zip from the notification or the widget.
- Cuts a single file that is over your size into pieces.
- Asks whether to unzip or split when another app opens or shares a zip with it, or when you pick one from the widget.
- Shows a photo, PDF, text, sound or video from a zip before you unzip it.
- Offers to delete the old zip once all its files are saved.
- Saves in Downloads, or in a folder or SD card that you choose.
- Goes straight to Unzip, Split or Make a zip when you hold its icon.
- Unzips one zip or several into one folder, with a tick for each file, puts cut files back together, and opens zips in parts (`.z01`, `.zip.001`).
- Unzips files that have a password, locked with AES or with the old ZipCrypto. PKWARE's strong encryption isn't supported.
- Keeps passwords, if you ask it to, and tries them on a locked zip by itself. They are encrypted with a key that stays in the phone, and you can see or delete them under Settings.
- Makes a new zip from files and folders, also those that another app shares, with a password if you want one. Each file is opened again and checked before the zip shows in its folder. It can make several, each under your size.
- Saves the good files of a damaged zip.
- Speaks English, Telugu and Hindi, and follows the phone's language.
- Saves to `Download/Zip splitter`. Needs Android 10 or later.

## Build on your computer

1. Open this folder in Android Studio and let it finish loading. It downloads what it needs.
2. Press **Run** to try the app on a phone or an emulator.

## Your signing key

The release key already exists. Don't make another one: phones refuse an update signed with a different key. Keep `signing-key.jks` and `keystore.properties` backed up somewhere private and never commit them. See [RELEASING.md](RELEASING.md).

## Release

Raise `versionCode` and `versionName` in `app/build.gradle` and say what's new in `WHATS_NEW.md`, then press **Run workflow** under **Actions**, **Build** with the release box ticked, or push a tag that matches `versionName`, such as `v1.4`. GitHub Actions builds the APK, tries it on emulated phones, signs it and publishes the release. The steps, the signing secrets and what to do when it fails are in [RELEASING.md](RELEASING.md).

The app offers the newest release whose tag is higher than its own version and that holds an `.apk`. It can only see releases while this repository is public.

## Tests

Each push runs the tests and builds the app in GitHub Actions. That build is signed with a key made for it alone, so it can't replace the released app. Only a release uses the release key. Put `[device test]` in the commit message, or press **Run workflow**, to also try the app on emulated Android 10 and 15 phones.

## Code

- `Zip.java`: reads, plans, writes and rescues zips. It uses no Android code.
- `Merge.java`: opens several zips into one folder, with their pieces and parts.
- `Lock.java`: passwords. `Pack.java`: makes new zips. Neither uses Android code.
- `Vault.java`: the saved passwords.
- `Plan.java`: the ways to fill the zips. `Gmail.java`: the files that Gmail refuses.
- `Photos.java`: makes a photo smaller, or takes its place out.
- `Tree.java`: the files of a zip by folder, with their ticks. It uses no Android code either.
- `Files.java`: the file picker's files and Downloads. `Place.java`: another folder that the person chose.
- `Share.java`: shares saved zips and marks them.
- `Work.java`: the job in hand, on its own thread.
- `Saver.java`: keeps a save going in the background, with its notification.
- `Update.java`: finds, downloads and installs a new release.
- `Screen.java`: what every screen shares. `About.java`: the developer, their other apps and the star ask. `Ui.java` and `Keys.java` hold its small parts.
- `MainActivity.java` (the first screen), `AskActivity.java` (unzip or split?), `SplitActivity.java`, `SizeActivity.java`, `OwnActivity.java`, `FilesActivity.java`, `PastActivity.java`, `OpenActivity.java`, `PasswordActivity.java`, `MakeActivity.java`, `SavedActivity.java`, `InsideActivity.java`, `SeeActivity.java` (one file of a zip, which `SeeFiles.java` lets another app open), `NextActivity.java`, `UpdateActivity.java` and `SettingsActivity.java`: the screens.
- `SizeWidget.java`: the widget.
- `res/values`, `res/values-te` and `res/values-hi`: the words in English, Telugu and Hindi. A new text goes into all three.
- `test/device.py`: uses the app on an emulator and compares what it saved with the original.
