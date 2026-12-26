# Releasing Zip splitter

Pushing a tag such as `v1.4` makes GitHub Actions build the signed APK and publish it as a GitHub release. Nothing is built or uploaded by hand.

**Agents: a tag push publishes a release. Ask the user before you push one.**

## Release a new version

1. In `app/build.gradle`, raise `versionCode` by 1 (Android refuses a lower one) and set `versionName`, for example `'1.4'`.
2. Get that change into `main`, and check that the Build workflow passes.
3. Tag that commit on `main` with `v` plus the exact `versionName`, and push the tag:

   ```powershell
   git checkout main
   git pull
   git tag v1.4
   git push origin v1.4
   ```
4. Watch the run under **Actions**, then check that **Releases** has `zip-splitter.apk` under the new version.

## What the workflow does

All of it is in `.github/workflows/build.yml`.

| Job | Runs on | Does |
| --- | --- | --- |
| `build` | every branch push, `v*` tags, **Run workflow** | Puts the key in place, runs the unit tests and lint, builds `zip-splitter.apk`, prints its certificate and uploads it as an artifact. |
| `release` | `v*` tags, after `build` | Stops unless the signing secret exists and the tag matches `versionName`, then creates the release with the APK and generated notes. |
| `device` | **Run workflow**, or `[device test]` in the commit message | Tries the app on emulated Android 10 and 15 phones. |

`release` does not wait for `device`, so a release can be public before the emulator tests finish.

## Signing

| Actions secret | Holds |
| --- | --- |
| `KEYSTORE_BASE64` | base64 of `signing-key.jks` |
| `KEYSTORE_PASSWORD` | the password of the keystore and its key |

The key alias is `zipsplitter`. On the owner's computer `signing-key.jks` and `keystore.properties` are in the repository folder. Git ignores both.

- **Never make a new key or replace these secrets.** Phones refuse an update signed with another key.
- Never commit the keystore or write its password into a tracked file, a log or a commit message.
- While the secrets exist, APKs from ordinary branch builds are signed with the release key too.

SHA-256 of the release certificate, to compare with the run's log or with `apksigner verify --print-certs`:

```
8e152e01c4de127089e9bd8d8f64dad26c3fdb4ba6bb0b4d02c2f92cffb48cab
```

## If a release fails

- Open the failed run and read the failed step. A failed lint or test also uploads a `reports` artifact.
- **No release was created:** fix the cause on `main`, then move the tag. Ask the user first.

  ```powershell
  git push origin :refs/tags/v1.4
  git tag -f v1.4
  git push origin v1.4
  ```
- **The release exists and is wrong:** leave its tag alone. Fix the problem and release a higher version.

## Updates inside the app

The app offers the latest release if its tag is higher than the installed `versionName` and it holds an `.apk` (see `Update.java`). It asks GitHub without signing in, so it finds nothing while the repository is private.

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
