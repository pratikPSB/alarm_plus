# Dependency audit — alarm_plus (2026-11-23)

Repository in session: `pratikPSB/alarm_plus` (branch `claude/nice-curie-e74apz`, HEAD `7420ae3`)

No Flutter/Dart toolchain is installed in this container, so `flutter pub outdated` could not be
run. Versions were resolved directly from pub.dev, Maven Central, the Gradle services API, the
AndroidX/AGP release notes and the GitHub Advisory Database. `api.osv.dev`, `search.maven.org`
and `dl.google.com` are blocked by this session's network policy; `maven.google.com` redirects to
the blocked host, so AndroidX versions come from the published release notes instead.

---

## 1. Security — act on these first

### 1.1 Gradle wrapper 9.5.0 — CRITICAL
`example/android/gradle/wrapper/gradle-wrapper.properties` → `gradle-9.5.0-all.zip`

Gradle 9.5.0 is inside the affected range of **8 published Gradle advisories**, including a 9.3
Critical. Current Gradle is **9.9.2** (2026-11-19); the fixes land across 9.8.1, 9.9.1 and 9.9.2.

| Advisory | Severity | Affected | Patched | Issue |
|---|---|---|---|---|
| GHSA-3cfg-jpcr-gfp3 | **Critical 9.3** (no CVE) | 7.0–8.14.6, 9.0.0–9.9.0 | 8.14.7 / 9.9.1 | Version-catalog values written unescaped into generated accessors → code execution when the catalog loads |
| GHSA-7f7r-77ff-fr6f | High 8.8 | ≤8.14.7, 9.0.0–9.9.1 | 8.14.8 / 9.9.2 | Transitive snapshot dependencies skip dependency verification |
| GHSA-xwqc-3h47-hg64 | High | <8.14.6, 9.0.0–9.8.0 | 8.14.6 / 9.8.1 | Deserialization of untrusted Java objects before auth in client↔daemon comms |
| GHSA-gqrr-4j89-5267 | High 8.6 | — | 8.14.7 / 9.9.1 | Gradle client trusts daemon-registry content |
| GHSA-pcp8-98xm-c6pr | High 7.0 | — | 8.14.7 / 9.9.1 | Stale daemon-registry entries enable port squatting |
| GHSA-99wf-vhq9-wm2x | High | — | 8.14.8 / 9.9.2 | TestKit uses a predictable system-temp directory |
| GHSA-4mf6-7pm2-6wm8 | High | — | 8.14.8 / 9.9.2 | SFTP repositories do not verify host keys |
| GHSA-35pj-rg5r-8rpv | High | — | 8.14.8 / 9.9.2 | Daemon registry briefly readable by other local users at creation |

Practical exposure for this repo is a malicious/compromised dependency or version catalog during
a local or CI build of the example app — not the shipped plugin. Still, the wrapper is the one
item here with a Critical rating.

**Fix:** `distributionUrl=https\://services.gradle.org/distributions/gradle-9.9.2-all.zip`.
(AGP 9.5 requires Gradle ≥ 9.6.0 anyway, so this is also a prerequisite for the AGP bump below.)

Already-patched-in-9.5.0, listed for completeness: CVE-2026-22816 and CVE-2026-22865 (repository
failure handling / dependency confusion, High 8.6, patched in 9.3.0).

### 1.2 actions/checkout@v4 — low exposure, worth bumping
Latest is **v7.0.1**; the v4 line ends at v4.4.0, which was a *breaking* backport of
`allow-unsafe-pr-checkout`, and v7.0.0 blocks checking out fork PRs for `pull_request_target` /
`workflow_run`. The three workflows here only use `push`, `pull_request` and tag triggers with no
fork-PR checkout, so exposure is low — but the bare `@v4` floats onto the behaviour change either
way. Used in `flutter_ci.yml` and `release_validation.yml`.

### 1.3 No advisories found
`com.google.code.gson:gson` 2.13.1 (the only gson advisory, CVE-2022-25647, affects <2.8.9),
`io.coil-kt:coil` 2.6.0, `kotlinx-coroutines-android` 1.8.1, `mockito-core` 5.0.0,
`junit` 4.13.2 (CVE-2020-15250 fixed in 4.13.1), `androidx.room` 2.7.2,
`androidx.core:core-ktx` 1.16.0, `plugin_platform_interface`, `material_ui`, `cupertino_icons`.

---

## 2. Dart / pub

### Plugin — `pubspec.yaml`
| Package | Current | Latest | Type | Notes |
|---|---|---|---|---|
| plugin_platform_interface | ^2.1.8 | 2.1.8 | — | up to date |
| flutter_lints | ^6.0.0 | 6.0.0 | — | up to date |
| very_good_analysis | ^10.3.0 | **11.0.0** | major | 7 new lints (`async_return_with_no_await`, `empty_container_bodies`, `initialize_in_field_declaration`, `unnecessary_const_in_enum_constructor`, `unnecessary_primary_constructor_body`, `unnecessary_type_name_in_constructor`, `use_declaring_parameters`) plus automatic trailing commas; built on Dart 3.13. With `flutter analyze --fatal-infos` in CI this will almost certainly surface new findings, and it conflicts with the declared `sdk: ^3.8.0` floor. |

SDK constraints: `sdk: ^3.8.0`, `flutter: '>=3.3.0'`. Current stable is **Flutter 3.50.1 / Dart
3.14.0** (2026-11-20). The `flutter >=3.3.0` floor is still the open item #10 in AGENTS.md (the
Swift package needs 3.44) and the example app already demands `>=3.47.0`.

### Example app — `example/pubspec.yaml`
| Package | Constraint | Locked | Latest | Type | Notes |
|---|---|---|---|---|---|
| material_ui | ^1.1.0 | 1.3.0 | **1.11.1** | minor, 8 releases behind | 1.4.0 raised the floor to Flutter 3.47 / Dart 3.13 (already met). Deprecated: `Typography.material2021` `black`/`white` (1.10.0). Behaviour change: default M3 primary `TabBar` indicator is now ≥24dp (1.11.0). |
| cupertino_icons | ^1.0.8 | 1.0.9 | **2.0.0** | major | Now depends on the `cupertino_ui` package instead of `flutter/cupertino.dart`; floor rises to Flutter 3.44 / Dart 3.12. The `^1.0.8` constraint will not pick it up — needs an explicit bump. |
| flutter_lints | ^6.0.0 | 6.0.0 | 6.0.0 | — | up to date |

---

## 3. Android — plugin module (`android/build.gradle.kts`)

| Dependency | Current | Latest | Type | Breaking / behaviour notes |
|---|---|---|---|---|
| com.android.tools.build:gradle (AGP) | 8.11.2 | **9.5.1** | **major** | Also inconsistent with the example app, which is on AGP 9.3.2. AGP 9.5 requires Gradle ≥9.6.0, JDK 17, max API 37. |
| org.jetbrains.kotlin:kotlin-gradle-plugin | 2.2.20 | **2.4.21** | minor ×2 | Example is on 2.3.20 — three different Kotlin/AGP pairs across the repo. Kotlin's fully-tested matrix for KGP 2.4.20–2.4.21 is AGP 8.5.2–9.3.1. |
| com.google.devtools.ksp | 2.3.4 | **2.3.14** | patch ×10 | AGP 9 migration guidance requires KSP ≥2.3.6. KSP has been versioned independently of Kotlin since 2.3.0, so 2.3.4 next to KGP 2.2.20 is a skew. |
| androidx.room:room-runtime / room-compiler | 2.7.2 | **2.8.5** | minor | 2.8.0 raises Room's minSdk 21→23 (module is 24, fine) and the Room Gradle Plugin's minimum AGP to 8.4. **2.8.5 makes suspending queries and `InvalidationTracker` operations throw `IllegalStateException` after the database is closed** — worth checking against the boot receiver / ringing-service code paths, which query after process events. New `room-sqlite-wrapper` artifact. |
| androidx.core:core-ktx | 1.16.0 | **1.19.1** | minor ×3 | core-ktx is now an **empty compatibility artifact** — its Kotlin APIs were merged into `androidx.core:core` in 1.19.0-alpha01, so the dependency should become `androidx.core:core`. 1.17.0 requires KGP ≥2.0; 1.18.0 builds against compileSdk 36.1 while this module is still `compileSdk = 36`; `FingerprintManagerCompat` was no-opped in 1.18.0-rc01; `bundleOf(...)` deprecated in 1.18.0. |
| com.google.code.gson:gson | 2.13.1 | **2.15.0** | minor ×2 | — |
| io.coil-kt:coil | 2.6.0 | **2.7.0** (2.x) | minor | Coil 3 is at **3.6.3** under new coordinates `io.coil-kt.coil3:coil` — a separate major migration, not a version bump. |
| kotlinx-coroutines-android | 1.8.1 | **1.11.0** | minor ×3 | — |
| org.mockito:mockito-core | 5.0.0 | **5.24.0** | minor ×24 | test-only |
| junit:junit | 4.13.2 | 4.13.2 | — | up to date (latest 4.x) |

## 4. Android — example app

| Item | Current | Latest | Type | Notes |
|---|---|---|---|---|
| Gradle wrapper | 9.5.0 | **9.9.2** | minor | **Security — see §1.1** |
| com.android.application (AGP) | 9.3.2 | **9.5.1** | minor ×2 | needs Gradle ≥9.6.0 |
| org.jetbrains.kotlin.android | 2.3.20 | **2.4.21** | minor | outside the officially tested AGP range if paired with AGP 9.5 |
| org.gradle.toolchains.foojay-resolver-convention | 0.10.0 | **1.0.0** | major | — |
| dev.flutter.flutter-plugin-loader | 1.0.0 | 1.0.0 | — | pinned by Flutter |
| compileSdk / targetSdk | 37 / 37 | — | — | within AGP 9.5's max API 37 |

## 5. GitHub Actions

| Action | Current | Latest | Notes |
|---|---|---|---|
| actions/checkout | v4 | **v7.0.1** | see §1.2 |
| subosito/flutter-action | v2 | v2.23.0 | major tag current |
| dart-lang/setup-dart/.github/workflows/publish.yml | v1 | v1.8.2 | major tag current; v1.8.2 restructured `publish.yml` into validate/package/publish jobs and added an `sdk` input |

## 6. Suggested order

1. Gradle wrapper → 9.9.2 (security, one line).
2. `actions/checkout@v4` → `@v7` in both workflows.
3. Android library bumps with no API impact: gson 2.15.0, coroutines 1.11.0, coil 2.7.0, mockito 5.24.0.
4. Room 2.7.2 → 2.8.5, then review post-close DAO access in the boot receiver and ringing service.
5. core-ktx 1.16.0 → `androidx.core:core:1.19.1`, and raise the module's `compileSdk` to 37 to match the example.
6. Align the toolchain: one Kotlin version (2.4.21) and one AGP version across plugin and example; KSP → 2.3.14.
7. Example Dart deps: material_ui → ^1.11.1; decide on cupertino_icons 2.0.0 (pulls in `cupertino_ui`).
8. very_good_analysis → 11.0.0 last, since the new lints plus `--fatal-infos` will need a cleanup pass, and it pairs with raising the plugin's SDK floor (AGENTS.md item #10).
