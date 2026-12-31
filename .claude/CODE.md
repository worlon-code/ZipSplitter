# Notes on the code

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

## Tests

Each push runs the tests and builds the app in GitHub Actions. That build is signed with a key made for it alone, so it can't replace the released app. Only a release uses the release key. Put `[device test]` in the commit message, or press **Run workflow**, to also try the app on emulated Android 10 and 15 phones.

## Build on your computer

1. Open this folder in Android Studio and let it finish loading. It downloads what it needs.
2. Press **Run** to try the app on a phone or an emulator.

## Updates

The app offers the newest release whose tag is higher than its own version and that holds an `.apk`. It can only see releases while this repository is public.
