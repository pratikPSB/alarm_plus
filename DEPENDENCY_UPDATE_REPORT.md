# Dependency update check — alarm_plus

Generated: 2026-12-21 (scheduled run) · branch `claude/nice-curie-g08pya` @ `7420ae3`

Sources: pub.dev API, Maven Central, Google Maven (dl.google.com), Gradle Plugin Portal,
services.gradle.org, developer.android.com release notes, upstream CHANGELOGs, OSV.dev.
No Flutter/Dart SDK is installed in this container, so `flutter pub outdated` / `gradle
dependencyUpdates` were not run — everything below comes from registry metadata.

Current toolchain reference: Flutter stable **3.50.3** / Dart **3.14.3** (2026-12-10).

---

## 1. Security advisories

### HIGH PRIORITY — Kotlin Gradle Plugin (build toolchain)

| | |
|---|---|
| **Advisory** | [GHSA-r937-wjx7-w2jp](https://github.com/advisories/GHSA-r937-wjx7-w2jp) / [CVE-2026-53914](https://nvd.nist.gov/vuln/detail/CVE-2026-53914) |
| **Summary** | JetBrains Kotlin: unsafe deserialization in **build cache metadata** enables code execution |
| **Severity** | MODERATE — `CVSS:3.1/AV:L/AC:H/PR:H/UI:N/S:C/C:H/I:L/A:L` |
| **Affected** | `org.jetbrains.kotlin:kotlin-gradle-plugin` < `2.4.20-Beta1` |
| **Fixed in** | 2.4.20 (latest stable **2.5.0**) |
| **Where in this repo** | `android/build.gradle.kts:4` → KGP **2.2.20** · `example/android/settings.gradle.kts:23` → KGP **2.3.20** |

Both the plugin module and the example app are in the affected range. Exploitation is
local, high-complexity and needs high privileges, and it only touches the build cache —
nothing ships in the published plugin or the app artifact. Still the only CVE found, so it
is the one update worth doing first.

### Everything else — clean

- **Pub**: all 34 resolved packages in `example/pubspec.lock` plus the 3 direct root
  dependencies → **0 advisories**.
- **Maven**: gson, coil, kotlinx-coroutines-android, room-runtime, core-ktx, junit,
  mockito-core, kotlin-stdlib, AGP → **0 advisories**.

---

## 2. Dart — root package (`pubspec.yaml`)

| Package | Current | Latest | Type | Notes |
|---|---|---|---|---|
| `plugin_platform_interface` | ^2.1.8 | 2.1.8 | — | up to date |
| `flutter_lints` | ^6.0.0 | 6.0.0 | — | up to date |
| `very_good_analysis` | ^10.3.0 | **11.1.0** | **major** | see below |

### `very_good_analysis` 10.3.0 → 11.1.0 (major)

**SDK requirement**: 11.0.0 needs Dart `^3.13.0`, 11.1.0 needs Dart `^3.14.0`. The root
pubspec declares `sdk: ^3.8.0`, so `environment.sdk` has to be raised first. (The existing
10.3.0 pin already requires `^3.12.0`, so that lower bound is stale today.)

**Breaking rule changes (11.0.0)** — new lints, all of which can fail the build:
`async_return_with_no_await`, `empty_container_bodies`, `initialize_in_field_declaration`,
`unnecessary_const_in_enum_constructor`, `unnecessary_primary_constructor_body`,
`unnecessary_type_name_in_constructor`, `use_declaring_parameters`, plus automatic trailing
commas.

**Breaking rule changes (11.1.0)**:
- `migrate_design_widgets` — **flags every `package:flutter/material.dart` and
  `package:flutter/cupertino.dart` import** and tells you to use `material_ui` /
  `cupertino_ui` (Flutter ≥3.47). No autofix; most files get flagged. Opt out with
  `linter: rules: migrate_design_widgets: false`.
- `future_sync_value` (autofixable via `dart fix --apply`), `unnecessary_this_alias` added.
- `use_late_for_private_fields_and_variables` removed.
- `no_runtimeType_toString` renamed to `no_runtimetype_tostring` (casing only; existing
  `// ignore:` comments still work).

**CI impact**: `.github/workflows/flutter_ci.yml` runs `flutter analyze --fatal-infos`, so
every new lint is a hard CI failure until the code is cleaned up or rules are opted out.

---

## 3. Dart — example app (`example/pubspec.yaml`)

| Package | Constraint | Locked | Latest | Type | Notes |
|---|---|---|---|---|---|
| `material_ui` | ^1.1.0 | 1.3.0 | **1.14.0** | minor | constraint already allows it — the lockfile is just stale; `flutter pub upgrade` picks it up |
| `cupertino_icons` | ^1.0.8 | 1.0.9 | **2.0.0** | **major** | 2.0.0 needs Flutter 3.44 / Dart 3.12 and migrates to `cupertino_ui` instead of `flutter/cupertino.dart`. The example already requires Flutter ≥3.47, so only the constraint needs bumping to `^2.0.0` |
| `flutter_lints` | ^6.0.0 | 6.0.0 | 6.0.0 | — | up to date |

`example/pubspec.lock` is 11 versions behind on `material_ui` — worth a `flutter pub
upgrade` regardless of the rest.

---

## 4. Android — plugin module (`android/build.gradle.kts`)

| Dependency | Current | Latest stable | Type | Notes |
|---|---|---|---|---|
| `org.jetbrains.kotlin:kotlin-gradle-plugin` | 2.2.20 | **2.5.0** | minor (feature) | **SECURITY — CVE-2026-53914**, needs ≥2.4.20. Also: the `kotlinOptions { }` block in this file is deprecated in favour of `kotlin { compilerOptions { } }` (the example app already migrated) |
| `com.android.tools.build:gradle` (AGP) | 8.11.2 | **9.5.3** | **major** | AGP 9.0 uses the new DSL interfaces exclusively — the old `BaseExtension`-style types are gone. Min Gradle 9.1 for AGP 9.0, **min Gradle 9.6.0 for AGP 9.5**; JDK 17; min KGP 2.2.10. Note the example app is already on AGP 9.3.2, so plugin and example disagree by a major version |
| `com.google.devtools.ksp` | 2.3.4 | **2.3.16** | patch | KSP 2.3.16 is built against Kotlin 2.3.20 — bump together with KGP |
| `androidx.room:room-runtime` / `room-compiler` | 2.7.2 | **2.8.5** | minor | 2.8.0 raised Room's own minSdk 21→23 (module is 24, fine) and the Room Gradle Plugin's min AGP 8.1→8.4 (fine). Adds `room-sqlite-wrapper`, watchOS/tvOS KMP targets |
| `androidx.core:core-ktx` | 1.16.0 | **1.20.0** | minor | Additive only (ViewTreeObserver listeners, `FontRequest.Builder`, experimental `PublicationInfoCompat`). **Caveat**: recent androidx releases build against API 37 while this module is `compileSdk = 36` (the example app is already 37) — a compileSdk bump may be required. Verify with a build |
| `com.google.code.gson:gson` | 2.13.1 | **2.15.0** | minor | Changelogs for >2.10 live only on GitHub Releases, which this session cannot read (GitHub API is scoped to this repo) — **changelog not reviewed** |
| `io.coil-kt:coil` | 2.6.0 | **2.7.0** | minor | 2.7.0: coroutine-usage perf work, fixes duplicate network calls for chunked responses, Kotlin→2.0.0. Separately, **Coil 3.7.0** exists under new coordinates `io.coil-kt.coil3` — a breaking rewrite (`coil.` → `coil3.`, reworked `Image` API, Android minSdk 24). Only `AlarmRingingService.kt` touches Coil (2 imports), so a 3.x migration would be small if you want it |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.8.1 | **1.11.0** (1.12.0-rc01 is pre-release) | minor ×3 | Spans 1.9 / 1.10 / 1.11. Deprecations in 1.11.0: using `CoroutineDispatcher` as a context key (use `ContinuationInterceptor`), new lint deprecating passing a `Job` to coroutine builders. Only `AlarmRingingService.kt` uses coroutines |
| `org.mockito:mockito-core` | 5.0.0 | **5.25.0** | minor | Test-only, 25 minors behind. Needs Java 11+ (module targets 17) |
| `junit:junit` | 4.13.2 | 4.13.2 | — | up to date (JUnit 4 is in maintenance; JUnit 5 would be a migration, not an update) |

## 5. Android — example app

| Dependency | Current | Latest stable | Type | Notes |
|---|---|---|---|---|
| Kotlin Android plugin | 2.3.20 | **2.5.0** | minor | **SECURITY — CVE-2026-53914**, needs ≥2.4.20 |
| `com.android.application` (AGP) | 9.3.2 | **9.5.3** | minor | Requires Gradle ≥9.6.0; the wrapper is on 9.5.0, so bump both together |
| Gradle wrapper | 9.5.0 | **9.9.4** | minor | Valid as-is with AGP 9.3.2 (min 9.5.0); mandatory bump if AGP goes to 9.5.x |
| `org.gradle.toolchains.foojay-resolver-convention` | 0.10.0 | **1.0.0** | **major** | Toolchain resolver only; low risk |

## 6. GitHub Actions

| Action | Current | Latest | Type | Notes |
|---|---|---|---|---|
| `actions/checkout` | v4 | **v7** | **major ×3** | Newer Node runtime; needs a reasonably current runner. Used in `flutter_ci.yml` and `release_validation.yml` |
| `subosito/flutter-action` | v2 | v2.24.0 | — | v2 is still the current major |
| `dart-lang/setup-dart` (publish workflow) | v1 | v1.9.0 | — | v1 is still the current major |

---

## 7. Suggested order

1. **Kotlin → 2.5.0** in both `android/build.gradle.kts` and
   `example/android/settings.gradle.kts` (the only CVE), bumping **KSP → 2.3.16** at the
   same time and migrating `kotlinOptions` → `compilerOptions` in the plugin module.
2. **Low-risk Android bumps**: Room 2.8.5, gson 2.15.0, coil 2.7.0, mockito 5.25.0;
   core-ktx 1.20.0 together with a `compileSdk` check.
3. **Gradle 9.9.4 + AGP 9.5.3** in the example, and decide whether the plugin module's
   stale AGP 8.11.2 buildscript classpath should follow (major, DSL-breaking).
4. **`flutter pub upgrade`** in `example/` to refresh the stale lockfile; bump
   `cupertino_icons` to `^2.0.0`.
5. **`very_good_analysis` → 11.1.0** last, as its own change — it needs an
   `environment.sdk` bump and will surface a large batch of new lint failures under
   `flutter analyze --fatal-infos`.

Items 1–4 are mechanical. Item 5 is a code-change project, not a version bump.

## 8. Coverage gaps

- No Flutter/Dart SDK in this container → no `flutter pub outdated` cross-check and no
  resolution test of any proposed constraint change.
- gson's post-2.10 release notes are on GitHub Releases, unreadable from this session
  (GitHub API access is scoped to `pratikPSB/alarm_plus`).
- OSV coverage for the Pub ecosystem is thinner than for Maven/npm; a clean Pub result is
  weaker evidence than a clean Maven one.
