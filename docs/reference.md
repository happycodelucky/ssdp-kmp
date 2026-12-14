---
title: API reference
---

# API reference

Every public declaration of `:ssdp`, read from the ABI dump committed under `ssdp/api/`. `mise run check` fails whenever the code and its dump disagree, so this page always matches the released code and is inlined into `/llms-full.txt` for AI tools.

It lists signatures only. Doc comments, and declarations that exist only on Android or the JVM, are in the [Dokka reference]({{ config.site_url }}api/). Swift consumers see this API through SKIE: `Flow`s become `AsyncSequence`s, sealed types become exhaustive enums via `onEnum(of:)`, and `description()` returns `KotlinResult<DeviceDescription>` (see [iOS](platforms/ios.md)).

Reading the dumps: `com.example/Type` is the type `Type` in package `com.example`, `<init>` is a constructor, and `= ...` marks a parameter with a default value.

{{ api_reference() }}
