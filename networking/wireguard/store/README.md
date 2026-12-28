# Encrypted tunnel profiles

`ProfileStore` saves configurations accepted by the [importer](../profiles/README.md) for the Android user its process runs as. It needs Android API 33 or later. Create it with the app's own context and use it from one process, off the main thread.

| Call             | Effect                                                                          |
| ---------------- | ------------------------------------------------------------------------------- |
| `save(id, text)` | Validate, encrypt and atomically save or replace. Invalid text changes nothing. |
| `load(id)`       | Decrypt, authenticate and parse again.                                          |
| `ids()`          | List valid IDs, including those with unreadable data.                           |
| `remove(id)`     | Delete the profile's key, then its file. If it throws, call it again.           |

The store holds up to 32 profiles. It does not reject a private key shared by two profiles. `TunnelController.add` does that after loading.

## Protection

- Each profile has its own AES-256-GCM key, generated in [Android Keystore](https://developer.android.com/privacy-and-security/keystore) and not exportable. Keystore chooses every IV.
- The format version and profile ID are authenticated, so a file moved to another ID does not load.
- Files are in `getNoBackupFilesDir()/wireguard`, readable only by the app. This is credential-protected storage, so nothing loads before the user's first unlock after a restart. Device-protected contexts are rejected.
- Android gives each user separate app storage and a separate Keystore namespace. There is no sharing between users.
- The store requires an app-owned directory with mode `0700` and singly linked regular files with mode `0600`. Reads use `O_NOFOLLOW` and recheck the opened file. The directory is reserved for this store. Keep unrelated files elsewhere.
- A save syncs the private `pending` file, renames it over the old one, then syncs the directory. The rename publishes the new data. A directory sync error leaves its key intact.

## Recovery

- If a key is missing, unrecoverable or permanently invalidated, `load` and `save` report `UNREADABLE` and keep the file. Unsafe files and damaged data also fail to load. Confirm that you can reimport the configuration before removing the profile.
- For `FAILED`, retry after resolving the storage or Keystore problem. A failed first save attempts to delete its unpublished key and staging file. A process killed before rename cannot run cleanup. The next save replaces a leftover private staging file and a new import under the same ID generates a fresh key. Calling `remove(id)` also deletes that ID's key when the profile file is absent.
- The store ignores invalid names in `ids()`. It refuses to replace a staging path that is a directory, symbolic link or shared file.

`StoreException` has a fixed reason and no cause, so it is safe to display. IDs are not secret. They appear in file names and Keystore aliases.

## Limits

- Keys work while the screen is locked, so a tunnel can reconnect. They do not require user authentication or secure hardware.
- Code running as the app can decrypt its profiles. Imported text and parsed keys stay in the Java heap until garbage collection.
- The store does not detect an older valid file being restored while its key still exists.

The [device tests](../ProfileTests/README.md) cover this store with the real Keystore.
