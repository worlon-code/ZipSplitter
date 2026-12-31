# Releasing Zip splitter

Press **Run workflow** with its release box ticked, or push a tag such as `v1.4`. GitHub Actions then builds the APK, tries it on emulated phones, signs it and publishes it as a GitHub release. Nothing is built or uploaded by hand.

**Agents: both ways publish a release. Ask the user before you use either.**

## Release a new version

1. In `app/build.gradle`, raise `versionCode` by 1 (Android refuses a lower one) and set `versionName`, for example `'1.4'`.
2. In `WHATS_NEW.md`, add a part for the version, such as `## 1.4`, with one short line for each change. The app shows these lines before it updates.
3. Get both changes into `main`, and check that the Build workflow passes.
4. Start the release in one of two ways.

   **On GitHub, also from a phone's browser:** open **Actions**, **Build**, **Run workflow**. Keep the branch on `main`, tick **Release this version for everyone**, and press the green **Run workflow**. The tag is made with the release, once every test has passed.

   **With a tag:** tag that commit on `main` with `v` plus the exact `versionName`, and push the tag:

   ```powershell
   git checkout main
   git pull
   git tag v1.4
   git push origin v1.4
   ```
5. Watch the run under **Actions**. The emulators take about 15 minutes. Then check that **Releases** has `zip-splitter.apk` under the new version.

## What the workflow does

All of it is in `.github/workflows/build.yml`.

| Job | Runs on | Does |
| --- | --- | --- |
| `build` | every branch push, `v*` tags, **Run workflow** | For a release, stops unless `WHATS_NEW.md` has a part for `versionName`. A tag has to match `versionName`. The release box works on `main` alone, for a version with no tag yet. Makes a key for this build alone, runs the unit tests and lint, builds `zip-splitter.apk` and uploads it as an artifact. |
| `device` | `v*` tags, **Run workflow**, or `[device test]` in the commit message | Tries the app on emulated Android 10 and 15 phones. |
| `release` | `v*` tags or the release box, after `build` and `device` | Signs the tested APK with the release key, stops if its certificate isn't the one below, then creates the release, and the tag if there is none, with the APK, the part of `WHATS_NEW.md` and GitHub's list of changes. |

No release is made until both emulators pass. If one fails for a reason outside the app, such as an emulator that didn't start, press **Re-run failed jobs** on the run.

## Signing

| Actions secret | Holds |
| --- | --- |
| `KEYSTORE_BASE64` | base64 of `signing-key.jks` |
| `KEYSTORE_PASSWORD` | the password of the keystore and its key |

The key alias is `zipsplitter`. On the owner's computer `signing-key.jks` and `keystore.properties` are in the repository folder. Git ignores both.

- **Never make a new key or replace these secrets.** Phones refuse an update signed with another key.
- Keep `signing-key.jks` and `keystore.properties` backed up somewhere private.
- Never commit the keystore or write its password into a tracked file, a log or a commit message.
- Only the `release` job uses the secrets. Other builds are signed with a key that is made for each run and thrown away, because anyone with a GitHub account can download the artifacts of a public repository. Such a build can't be installed over the released app: uninstall that first.

SHA-256 of the release certificate, to compare with the run's log or with `apksigner verify --print-certs`:

```
8e152e01c4de127089e9bd8d8f64dad26c3fdb4ba6bb0b4d02c2f92cffb48cab
```

## If a release fails

- Open the failed run and read the failed step. A failed lint or test also uploads a `reports` artifact.
- **An emulator failed:** the run's `shots` artifacts have pictures and logs.
- **No release was created:** fix the cause on `main`. With the release box there is no tag yet, so press **Run workflow** again. With a tag, move it. Ask the user first.

  ```powershell
  git push origin :refs/tags/v1.4
  git tag -f v1.4
  git push origin v1.4
  ```
- **The release exists and is wrong:** leave its tag alone. Fix the problem and release a higher version.

## Updates inside the app

The app offers the latest release if its tag is higher than the installed `versionName` and it holds an `.apk` (see `Update.java`), and shows what the release page says is new. It asks GitHub without signing in, so it finds nothing while the repository is private.

## Build the release APK on the owner's computer

This is only for checking before a release. Keep the build, Gradle's cache and temp files on `E:`, not `C:`. `E:\Repo\zipsplitter-build\env.ps1` sets up the JDK (17), the Android SDK and those folders.

The commands build a copy of the last commit, so commit first. Run them from the repository folder.

```powershell
$b = 'E:\Repo\zipsplitter-build'; $repo = (Get-Location).Path
git archive --format=zip -o "$b\src.zip" HEAD
if (Test-Path "$b\src") { Remove-Item -Recurse -Force "$b\src" }
Expand-Archive "$b\src.zip" "$b\src"
(Get-Content "$repo\keystore.properties") -replace '^file=.*', "file=$($repo -replace '\\','/')/signing-key.jks" | Set-Content "$b\src\keystore.properties" -Encoding ascii
. "$b\env.ps1"
Set-Location "$b\src"
.\gradlew.bat --no-daemon "-Dorg.gradle.jvmargs=-Xmx2g -Djava.io.tmpdir=$b\tmp -Duser.home=$b\home" testReleaseUnitTest lintRelease assembleRelease
Set-Location $repo
```

The APK is `E:\Repo\zipsplitter-build\src\app\build\outputs\apk\release\app-release.apk`.

## GitHub CLI on the owner's computer

`gh` is not on the PATH. It is at `E:\Repo\zipsplitter-build\gh\x\bin\gh.exe`, and its settings are in the folder named by `GH_CONFIG_DIR`:

```powershell
$env:GH_CONFIG_DIR = 'E:\Repo\zipsplitter-build\gh-config'
```

If a shell with no prompt fails to push with `could not read Username`, and `gh auth status` shows a sign-in, use it for that one push:

```powershell
git -c credential.helper= -c "credential.helper=!'E:/Repo/zipsplitter-build/gh/x/bin/gh.exe' auth git-credential" push origin v1.4
```
