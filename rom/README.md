# Material Files for the ROM

This fork replaces DocumentsUI with Material Files under `com.android.documentsui`.
It requires Android 11 or later. Firebase and its build plugins are removed.

The picker returns document URIs for open/save requests and tree URIs for folder
access. It supports installed document providers, MIME filters, multiple files,
local-only requests, virtual documents, initial locations and read-only storage.
Folder access requires confirmation. Work-profile switches use Android's policy
checked intent forwarder rather than granting another profile's files directly.
Providers without tree support remain available for individual files and cannot
grant access to folders.

The included provider exposes shared storage and configured network storage.
Document IDs are opaque and persist across provider restarts and renames. It
rejects private paths, traversal, symlink escapes and forged tree descendants.
USB root selection follows ExternalStorageProvider's flags.

## Build

Install JDK 21, the Android SDK platform 37.2, build tools 37.0.0 and NDK
30.0.16248370. Set `ANDROID_HOME` or add `sdk.dir` to `local.properties`, then run:

```sh
./rom/build-prebuilt.sh --max-workers=2
```

This builds the release APK, runs unit tests and release lint, and copies the
unsigned APK to `prebuilt/MaterialFiles.apk`. Soong signs it with the platform key;
the ROM's release signing process replaces that with its release platform key.

Sync this repository at `packages/apps/MaterialFiles` and inherit
`packages/apps/MaterialFiles/rom/product.mk` from the device product. The
`MaterialFiles` module replaces both `DocumentsUI` and `DocumentsUIOverlay`.
ExternalStorageProvider, DownloadProvider and DownloadProviderUi remain installed.
Existing launcher and picker component names have compatibility aliases.

## Provider tests

```sh
./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest
```

Install the debug APK and instrumentation APK on a test device, grant all-files
access, then run:

```sh
adb shell am instrument -w \
  -e class me.zhanghai.android.files.file.FileDocumentsProviderTest \
  com.android.documentsui.test/androidx.test.runner.AndroidJUnitRunner
```

These are provider tests with no UI automation. The upstream-provider test adopts
the shell's document-management permission for its duration. Real cloud servers,
USB hardware and managed profiles need separate device validation.
