# Android test builds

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
