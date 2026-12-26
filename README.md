# Grabber

A small Kotlin library that finds and downloads the video, audio or picture behind a link. It has no third-party dependencies and runs on Android and the JVM.

It handles direct files, HLS (`.m3u8`) streams, media that a web page declares, and sites described by rules. It does not handle encrypted or live streams, or sites that hide their media, such as YouTube.

## Use it

```kotlin
// settings.gradle.kts, in dependencyResolutionManagement.repositories
maven("https://jitpack.io")

// build.gradle.kts
implementation("com.github.dipenladva01-tech:Grabber:1.0.0")
```

```kotlin
val rules = Rules(File(filesDir, "rules.signed"))
val files = Grabber(listener, rules).grab(url, Want.AUTO, outputFolder)
```

Calls block, so use a background thread. `NoMediaException` means the library can't handle the link. When a result has `needsMuxing`, its parts are raw stream data that the app must repack (on Android, with `MediaExtractor` and `MediaMuxer`).

## Site rules

`rules/rules.json` describes sites as data. Apps call `rules.update(...)` to fetch newer rules, so a site can be added or fixed without a new app release.

| Field | Meaning |
|---|---|
| `hosts` | Site addresses, without `www.` |
| `path` | Regular expression for the link's path |
| `request` | `https` address to read; `{1}` is the first group from `path` |
| `find` | List of `{"json": "a.*.url"}` or `{"regex": "..."}`, each with an optional `kind` (`video`, `audio`, `image`) |

To publish a change: edit `rules.json`, raise `version`, run `tools/sign-rules.sh`, run `./gradlew test`, then commit and push. Apps only accept rules signed with the project's private key, which is not in this repository.

Anything rules can't express needs code: implement `Site`, add it to `Grabber.sites`, and release a new version.

Only download content you own or have permission to save.
