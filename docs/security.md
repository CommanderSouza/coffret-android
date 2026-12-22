# How Coffret keeps the vault

What it protects, how, and what it cannot. The code is small enough to check: `core/Crypto.kt`,
`android/Store.kt`, `android/Hub.kt` and `android/Fill.kt`.

## Keys

- The master password becomes the master key with the account's own settings (PBKDF2-SHA256 or Argon2id).
  Settings weaker than Bitwarden's minimum are refused, so a false server cannot ask for an easy hash.
- The server gets only a hash of it. The password itself is never kept.
- The user key, which opens everything, is in memory while the vault is open. Locking overwrites it. Text that
  was decrypted cannot be overwritten in Java's memory, so Coffret decrypts only names, user names and
  addresses for the list, and a secret when it is asked for.
- Values are AES-256-CBC with HMAC-SHA256, checked before they are decrypted. The old type without a MAC
  is refused.

## On the phone

- `noBackupFilesDir` holds the account and the vault, as the server encrypted them. Both files are sealed
  again with AES-256-GCM, by a key that the Android Keystore wraps. They are in no backup.
- **Fingerprint:** the user key, encrypted by a Keystore key that works only right after a strong biometric
  check. A new fingerprint on the phone destroys that key.
- **Names in Escale while locked** (off at first) keeps item names and their hosts in a third file, sealed by the
  phone but not by the master password.

## In use

- Only https, no redirects, and the certificates of the system or those the user installed.
- Screenshots, screen sharing and the preview in recent apps are blocked.
- Clipboard: marked sensitive, cleared after 30 seconds by a system job. In the background Android does not
  tell an app what is on the clipboard, so something copied since may be cleared too.
- **Autofill:** a suggestion holds a name and a user name. The password goes to Android only once it is chosen.
  A website's name is believed only when a known browser tells it; any other app is matched by its package.
- **Escale:** its search gets names, hosts and kinds, never a user name or a secret, and only Escale's
  signing certificate may ask.

## Changing items

What did not change is sent back exactly as it came, so values that Coffret does not know (passkeys, for one)
survive an edit. The server refuses a change made over an old copy, so another device's change is not lost.
An item that cannot be decrypted is shown as such and cannot be edited.
