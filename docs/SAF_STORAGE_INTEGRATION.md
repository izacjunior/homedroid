# SAF storage integration for Homedroid 2.1.1

Status: proposed implementation plan; no production storage behavior is changed by this document.

Target branch: `experiment/homedroid-2.1.1-saf-storage`

## User requirements

- Keep the installed Homedroid 2.1.1 APK and its private data untouched.
- Support USB drives and other Android Storage Access Framework (SAF) tree providers.
- Provide both explicit folder synchronization and selection of a removable drive as a logical storage destination for Homedroid data/services.
- Preserve the existing native-volume and root-disk storage paths.

## Verified repository facts

- `Storage.kt` discovers native filesystem volumes and returns `Volume` objects whose roots are ordinary `File` paths.
- `Storage.folderOn()` maps an app's storage folder to a native volume path.
- `Paths.kt` keeps Homedroid's server runtime and home under app-private `filesDir`.
- `UsbSafSyncBridgeActivity.kt` is a standalone SAF-to-SAF copier. It uses persisted tree grants and `DocumentsContract`; it does not create a POSIX mount.
- The standalone bridge was manually tested by the user: a text file was copied and its contents were verified at the destination.

## Critical platform boundary

A SAF tree URI (`content://...`) is not a Linux path and cannot be passed directly to Alpine, Jellyfin, Immich, SSH/SFTP, or other native daemons as a mounted directory. A successful SAF grant only authorizes Android-side calls through `ContentResolver`.

Therefore, this project must not label a SAF tree as a directly mounted filesystem. A FUSE/root mount is a separate, optional future investigation and is not part of this no-root SAF implementation.

## Proposed architecture

### 1. SAF volume registry

Add a repository/service that owns:
- user-selected tree URI and display label;
- persisted read/write grant validation and recovery;
- a stable internal volume ID (never derive paths from the raw URI);
- volume capabilities and last successful access time.

Use `ACTION_OPEN_DOCUMENT_TREE` and persist only the grant flags returned by Android. Do not silently take a grant for a URI that was not returned by the picker.

### 2. Internal staging mirror

Each registered SAF volume gets a private staging directory under Homedroid's app-private files area. Linux services only receive ordinary filesystem paths inside this staging area.

The staging layer must:
- copy SAF content to the private mirror for reads;
- upload changed mirror content to SAF for writes;
- use temporary files and atomic rename where the provider supports it;
- record per-file size, modified time, and content hash where practical;
- detect conflicts rather than silently overwrite either side;
- never delete the only copy of user data;
- report that the mirror consumes internal storage.

This is synchronization-backed storage, not transparent live USB I/O. A file must be staged locally before a Linux service can read it. Writes become durable on the USB provider only after a successful upload/sync.

### 3. Two user-facing modes

- **Sync mode:** user selects source and destination trees and runs a one-way or explicitly configured two-way sync.
- **Service storage mode:** user selects a SAF volume and a Homedroid data category/module. Homedroid maps that selection to a private staging path and exposes sync status, capacity, last sync, and offline state. The user must confirm the initial import/export direction before data moves.

Do not switch existing module data automatically. Migration requires a preview, sufficient free space, a completed copy, verification, and an explicit commit step. Rollback must remain possible.

### 4. Background execution

Use a foreground operation owned by Homedroid's existing service/job lifecycle for long transfers, with cancellation and progress. Handle USB removal, provider disconnects, app process death, and revoked grants as recoverable states. Never assume a SAF provider is continuously available or that Android will keep a background process alive indefinitely.

### 5. Service compatibility

Initially, services continue to read/write normal paths in the staging mirror. Do not claim that Immich/Jellyfin are writing directly to the physical USB device. Add per-module opt-in only after sync semantics, conflict handling, and capacity requirements are tested.

## Safety rules

- No changes to the production package ID, signing configuration, or existing app data.
- Keep this work on the experimental branch and build a separately installable test APK.
- Never delete source files during initial integration.
- Do not automatically overwrite a newer destination file.
- Do not migrate existing Immich/Jellyfin/NAS data until a verified backup exists.
- A disconnected drive or invalid grant must not cause a service's existing data directory to disappear.

## Implementation milestones

1. Introduce SAF volume model and persisted-grant repository; add unit tests for URI/grant validation.
2. Extract the tested recursive copy logic into a reusable component; add checks for zero-byte files, partial-copy cleanup, duplicate names, nested folders, cancellation, and large files.
3. Add a storage screen to register/list/eject SAF volumes and show grant/availability state.
4. Add a staging mirror and explicit one-way sync with a foreground job and progress.
5. Add conflict-safe two-way sync and reconciliation.
6. Add per-module logical storage selection, starting with a disposable test module—not the user's live Immich/Jellyfin data.
7. Run Android lint, unit tests, assemble the experimental APK, and test on the Mi 9/Android 11 with the Kingston and a second provider.

## Acceptance criteria

- Existing Homedroid 2.1.1 installation and data remain unchanged.
- SAF grants survive app restart and are reported invalid if revoked.
- Copy tests cover multiple files, nested directories, zero-byte files, duplicate destination entries, interrupted transfers, and a large file.
- A staged file is byte-for-byte identical to the SAF source.
- A Linux service can read/write the staging path while the physical USB is unavailable; pending uploads are clearly shown and are not reported as synced.
- No source or destination data is deleted as part of initial rollout.
- The APK is built and its installability/signature compatibility is checked before asking the user to install it.
