# PROJECT_STATE — Yoink

Last reviewed: **2026-12-29 (America/New_York)**. Continuity schema: **1**.

Recheck the current branch and source at session start. This handoff covers the GitHub project. It cannot establish the state of a separate local checkout or every historical conversation.

## End goal

An Android media-link downloader with a local history library and gallery saving.

## Architecture

Kotlin/Compose, platform extractors, WorkManager, MediaStore, Room-backed history and DataStore settings.

## Decisions and workflow

- Current source/history supersede HANDOFF.md's earlier assertion that the app had never compiled.
- Do not present disabled Instagram support as available.
- Preserve existing acceptance gates and uncommitted work. The 2026-10-12 authorization covers continuity documentation branches only, not merging features, deploying, or pushing unrelated code.

## Current status

- Repository [ZuruiKyoku/Yoink](https://github.com/ZuruiKyoku/Yoink) is public. The X fix was prepared from `claude/yoink-android-app-aqjca6` at `469332a534c2cb2656b14173c5019298e8d3c8f6`. All base files and modes matched its Git tree.
- The app uses the original package names and existing download queue. The separate test APK uses an isolated application ID only in its build workspace.

## Completed work

- The existing app includes compile fixes, Pinterest media fixes, branding and empty-state polish. Instagram support remains disabled.
- `TwitterExtractor.kt` tries X first. If the embed service rejects the lookup with 403, is unavailable or supplies no usable variant for a media attachment, Yoink tries the public FxTwitter v2 status API once. The X input hint explains that the fallback sends the post ID. It does not send share parameters, account data or cookies.
- The extractor honors explicit unavailability, authentication failures, rate limits and text-only results. It preserves mixed-media order and picks the highest-bitrate MP4, including GIFs that have no bitrate. Media and preview URLs must use X's HTTPS media hosts.
- `TwitterExtractorTest.kt` has deterministic tests for both providers. Only the test configuration adds JUnit and an Android-compatible JSON implementation.

## Known issues and gaps

- HANDOFF.md is stale relative to current HEAD.
- X embed responses and FxTwitter availability can change. Neither service is guaranteed. No account login is supported.
- Android device testing of the share sheet, download worker, gallery and history is still outstanding.
- No directly associated local coding transcript was found in the reviewed inventory. Project goals come from source/README unless explicitly marked inferred.
- ChatGPT discovery returned a bounded recent list, not every project conversation. Some retrieved assistant messages contain only content-reference placeholders; attachments and unavailable responses were not reconstructed.

## Roadmap

- Refresh the legacy handoff and keep the X response fixtures current.
- Test the share intent, multi-item selection, gallery save, history and disabled-platform messaging.
- Reconcile the missing historical context before treating this document as a complete replacement for old chats.

## Next steps

1. Read this file and applicable `AGENTS.md`. Inspect the current branch, working tree and remote refs.
2. Test a public X video, a GIF and a mixed post on Android. Confirm playback, picker order, gallery output and history.
3. Perform the project's required checks for any code change, obtain existing acceptance where required, and update this handoff with actual results.

## Verification and evidence

- On December 29, 2026, the original embed lookup returned a Forbidden response. A JVM check replayed HTTP 403 and ran the actual Kotlin fallback against the live service. The matching post returned HTTP 200 and its video CDN returned HTTP 206, `video/mp4` and an MP4 file signature for a 32-byte range request.
- The standalone Kotlin/JVM tests and the Android Gradle tests passed on the same source. With JDK 17 and SDK 35, `./gradlew :app:assembleDebug :app:testDebugUnitTest` built the debug APK and ran 10 tests with no failures or skips. APK signature and ZIP alignment checks passed.
- Device behavior, a production release and deployment remain unverified. The media check fetched the file header only.
- The October continuity review found no matching local coding transcript. Earlier history remains incomplete.

## Session handoff

- December 29, 2026. The user requested a fix for X media downloads. Deliver the extractor, messages, test dependencies and regression tests together with this handoff. Keep personal post links, temporary build files and signing keys out of Git.
- No separate local checkout was modified. All project changes for the fix are included together. The separate test package, local SDK and build caches stay outside the repository. Verify the current remote head before any further changes.
