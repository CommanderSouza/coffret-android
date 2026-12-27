# Coffret for Android

Coffret for Android is the phone side of [Coffret](https://github.com/CommanderSouza/coffret): a
manager for a [Vaultwarden](https://github.com/dani-garcia/vaultwarden) or self-hosted Bitwarden vault. It
speaks to the server itself, works on a kept copy when there is no connection, and fills logins in other
apps. *Coffret* is French for a small chest for valuables, which is what the icon shows.
Under its icon it is called Vault (Cofre in Portuguese).

<img src="docs/screenshot.png" alt="Coffret for Android: the list, an item and the settings" width="720">

## Features

- **Every kind of item**: logins, cards, identities, secure notes and SSH keys, with folders, favorites,
  custom fields, earlier passwords, the archive and the trash. Search by name, user name or address; the
  chip in the search field picks what the list shows (a kind, a folder, the trash), and its ⋮ menu holds the
  generator, folders and settings.
- **Autofill**: logins for the app or website in front, in the keyboard's row or under the field. A login
  typed by hand can be saved. An item that asks for the master password asks here too, and filling one in a
  place it was not saved for takes a second yes.
- **Passkeys**: use the ones in the vault and make new ones, in apps and websites. They are kept as Bitwarden keeps
  them, so its own apps can use them too.
- **Cards** fill payment forms, lists of months and years as well.
- **Attachments**: open, save, add and delete the files of an item.
- **One-time codes** with the time they have left, Steam Guard's too. After a login is filled, its code waits
  on the clipboard.
- **Generator** for passwords and passphrases, and new Ed25519 SSH keys.
- **Locks** after 10 minutes without use (you choose), and opens with the master password or a fingerprint.
- **Colours, corners and look** from [Escale](https://github.com/CommanderSouza/escale) when it is the launcher,
  else from the phone.
- **In Escale's search**: a tap on an item copies its password, and a button its user name or one-time code.
  Coffret does the copying, so the launcher never sees a secret.

Left out: sending, organizations' own management, filling identities, attachments on a server that keeps them in
Azure, and second steps other than an authenticator app, email or a YubiKey's code. Accounts with Bitwarden's newer "V2" encryption cannot be opened yet.

## Setting it up

Log in with the server's address (always https), the email and the master password. Then, in Settings, turn on
the fingerprint, **Autofill** and **Passkeys**. Chromium browsers also need "Autofill using another service" in their own
settings; Firefox and IronFox do not.

## How it is kept safe

The keys are only in memory, and only while the vault is open. What is on the phone is still encrypted as the
server sent it, inside files sealed with a key of the phone's hardware. Screenshots are off. Copied values are
marked as sensitive and cleared after 30 seconds. More in [docs/security.md](docs/security.md).

## Build

```sh
mise exec -- gradle testDebugUnitTest assembleDebug
```

`testdata/` is a made-up vault that Bitwarden's own command line tool wrote. The tests in `LiveTest` need a
throwaway Vaultwarden and are skipped without `COFFRET_TEST_SERVER`. `fish tools/release.fish` publishes the
version in `app/build.gradle.kts`, signed with the key in `~/.secrets/`.

## License

GPL-3.0-or-later. See [LICENSE](LICENSE).

## Credits

Thanks to these open source projects:

- [Bitwarden for Android](https://github.com/bitwarden/android) (GPL-3.0): the ideas for autofill, and which
  apps count as browsers. No code was copied.
- [Bitwarden's list of browsers](https://github.com/bitwarden/android) (GPL-3.0), most of it
  [Google's](https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json): which apps may ask for a website's passkeys.
- [Vaultwarden](https://github.com/dani-garcia/vaultwarden) (AGPL-3.0): its source showed how the API works, and
  the tests run against it.
- [Bitwarden CLI](https://github.com/bitwarden/clients) (GPL-3.0): wrote the vault that the tests read.
- [Bouncy Castle](https://www.bouncycastle.org) (MIT): Argon2, PBKDF2 and Ed25519.
- [Public Suffix List](https://publicsuffix.org) (MPL-2.0): tells which part of an address someone registered.
- [EFF's long word list](https://www.eff.org/dice) (CC BY 3.0 US): the words of the passphrases.
- [Jetpack Compose, Material 3, Autofill and Credentials](https://developer.android.com/jetpack/androidx) (Apache-2.0): the interface.
- [Material Symbols](https://github.com/google/material-design-icons) (Apache-2.0): the icons.
- [Kotlin coroutines](https://github.com/Kotlin/kotlinx.coroutines) (Apache-2.0): background work.
