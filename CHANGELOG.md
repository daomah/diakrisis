# Android test builds

## Alpha 18

- Recover an overdue slot without replacing the original scheduled job. Use the same short relay waits as a manual build for recovery, and check the saved list before either worker proceeds.
- Show interrupted builds separately from relay timeouts, including Android’s stop reason when available. Avoid showing the previous successful build’s timing for an interrupted attempt.
- Clarify that a test list inherits the last slot and does not consume a new one.

## Alpha 17

- Recover the most recent overdue slot on resume. Preserve the current list if a scheduled build fails or returns no cards, and retry transient failures up to twice.
- Show slot times and the last scheduled result under Reading schedule. Identify test, manual and scheduled work in the local build report.
- Keep completed lists on device and show their cached contents separately from saved items marked Done. Recover the current list on upgrade if the saved page is its recap.

## Alpha 16

- Choose whose public picks to read, independently of following the same people. Preview bulk imports and manage trusted curators in Library.
- Use private, reversible feedback to reduce a topic, author, curator or similar posts. Reduce repeated short templates within each list.
- Share image redirect approval per host within a note. Recognize extensionless images identified by NIP-92 metadata.
- Fetch known authors’ profiles alongside missing quotes and reuse recently fetched profiles for seven days.
- Preserve existing lists and imports when upgrading. Newly built cards record their recommending curator when available.

## Alpha 15

- Tap an author or inline note mention to open a public profile in another Nostr app or copy its npub.
- Show why an image failed and offer recovery options. Ask before following redirects or loading larger images. Recognize AVIF, HEIC and HEIF links when the device supports decoding them.

## Alpha 14

- Organize Settings into six sections with summaries. Save schedule changes independently of storage and relay settings.
- Find the test list under Reading schedule and the build report under Diagnostics. Show full public keys and unconfirmed matches on request.
- During a cold start or after a taste reset, skip decoding unrelated cached posts and avoid extracting topics from ineligible cards. Keep rollover context and check the local cache for quoted posts before contacting relays.

## Alpha 13

- Choose active follow sources, refresh or remove a confirmed import and reset taste signals reversibly.
- Keep test lists out of regular presentation history and give them a separate rotation. Restrict recency ranks to alpha builds.
- Review, copy or delete a local diagnostic report with request outcomes and separate preparation, ranking, write and cleanup timings.
- Reuse recent relay lists, overlap independent relay work and bound cached public activity to the latest 1,500 events from the last 30 days.

## Alpha 12

- Restore Alpha 10’s Settings layout. After the first reading list, “Build fresh test list” appears under Reading schedule, below the early build button.
- Use a higher Android version code so Alpha 11 testers can update in place.

## Alpha 11

- Show the installed alpha version and “Build fresh test list” at the top of Settings, including before the first reading list exists.

## Alpha 10

- Add “Build fresh test list” in Settings for repeatable testing in alpha debug builds. Each test uses the normal recommendation and timing pipeline without consuming a scheduled slot.
- Reset the page position for each replacement and ignore delayed page updates from the previous list.

## Alpha 9

- Track overlapping imported follow lists on device. Inspect sources in Settings and filter by source in Library → Follows. Older imports can show possible matches from cached public lists.
- Explain each new card with its route into the reading list, publication age, recency rank and relevant boosts. Keep the Alpha 8 scoring weights.
- Request priority for manual builds on Android 12 and newer when the battery permits. Shorten individual relay waits on manual builds and report scheduling and build contention separately.

## Alpha 8

- Experiment with local author and topic preferences from explicit actions. Favor articles and commentary, reduce near-duplicates and allow multiple posts by one author.
- Explain picks with topic matches and curator actions when available.
- Offer text previews for public HTTPS links on notes. Automatic previews require separate consent and stay off for sensitive posts.

## Alpha 7

- Index cached events and migrate in place, including direct upgrades from Alpha 5.
- Keep screen state across configuration changes. Library changes update through Room flows.
- Share the relay pool across concurrent requests and disconnect when idle. Reuse cached follow lists for a day.
- Pin OkHttp 5.5.1 and verify Gradle dependency checksums.

## Alpha 6

- Prevent repeated cards across reading lists during the configured retention window. Only the current reading list is available to seed history on upgrade.
- Keep completed Later items and their recommendation signals. Restore them from Library → Completed. Delete still removes the save.
- Preserve individual saves and maintain stable, complete bookmark sets. Recover scheduled builds and show a placeholder for unavailable cards.
- Open web links inline, remember article type size and anchor new highlights to the original Markdown. Older highlights retain best-effort matching.
