# How Coffret keeps the vault

What it protects, how, and what it cannot. The code is small enough to check: `core/Crypto.kt`,
`core/Passkeys.kt`, `android/Store.kt`, `android/Hub.kt`, `android/Fill.kt` and `android/PasskeyActivity.kt`.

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
  In a page with frames of other sites, only the fields of one site are filled.
- **Cards** belong to no site, so they are offered wherever a form asks for a card, and go nowhere until one is chosen.
- **Passkeys:** a browser is believed about its website only when it is on the list in `res/raw/browsers.json`
  with its signing certificate. Any other app gets a site's passkeys only if that site's own `assetlinks.json`
  names it. The phone's fingerprint or PIN is asked for unless the vault was unlocked for it or the site does
  not want it. The answers say honestly whether it was. The private key is decrypted only to sign.
- **Attachments** come down encrypted and are checked whole before a byte is decrypted. An opened one is
  decrypted into Coffret's own cache, lent read-only to the app that shows it, and deleted when the vault
  locks. One saved to the phone is an ordinary file.
- **Escale:** only Escale's signing certificate may ask. Its search gets names, hosts and kinds, and user
  names while the vault is open, but never a secret. To copy one it sends the item's id, and Coffret puts
  the value on the clipboard. When the vault has to be opened first, Coffret hands Escale a one-time way to
  its page for that; no other app can open that page and so take passwords by the clipboard.
- **Keyboard:** only Keyboard's signing certificate may ask, and all it gets is a one-time way to open Coffret's page
  of logins. What is picked there goes to the clipboard, which the keyboard in use can always read, and which
  Keyboard leaves out of its history because it is marked sensitive.
- The phone's autofill service is kept out of Coffret's own pages, so it cannot learn the master password.

## Changing items

What did not change is sent back exactly as it came, so values that Coffret does not know survive an
edit. The server refuses a change made over an old copy, so another device's change is not lost.
An item that cannot be decrypted is shown as such and cannot be edited.
