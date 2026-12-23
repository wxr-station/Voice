# Voice WXR

This fork of [Voice](https://github.com/PaulWoitaschek/Voice) adds a sign-in for Audiobookshelf servers behind
Cloudflare Access. It installs next to the original app.

## What is different

- The foss build has its own application ID, `io.github.wxrstation.voice`, and the name "Voice WXR" (`app/src/foss`).
- Voice signs in to Cloudflare Access in a Custom Tab, when the server answers with the Managed OAuth challenge
  (`core/audiobookshelf/impl`, package `access`). Then the usual username and password step follows.
- Each request to the server has the Access token in `cf-access-token`, without "Bearer". The token of Audiobookshelf
  stays in `Authorization`.
- Gradle publishes no build scans.
- The emulator scripts open the fork's foss build. The smoke tests in `smoke-tests/` still name the original app, so
  they don't test this one.

## Cloudflare Access settings

Turn on Managed OAuth for the Access application of the server. Turn on dynamic client registration, and allow this
redirect URI exactly:

```
io.github.wxrstation.voice:/oauth/callback
```

## Build

```sh
nix-shell wxr/shell.nix --run './gradlew voiceUnitTest'
nix-shell wxr/shell.nix --run 'scripts/build_wxr.ts 26.12.5-wxr.1'
```

The second command writes the signed APK to `app/build/wxr`. The signing key is in `~/.config/voice-wxr` on the build
machine, not in this repository. Make a backup of that folder. Without the key, no update installs over the app.
