# Android test builds

## Alpha 6

- Prevent repeated cards across reading lists during the configured retention window. Only the current reading list is available to seed history on upgrade.
- Keep completed Later items and their recommendation signals. Restore them from Library → Completed. Delete still removes the save.
- Preserve individual saves and maintain stable, complete bookmark sets. Recover scheduled builds and show a placeholder for unavailable cards.
- Open web links inline, remember article type size and anchor new highlights to the original Markdown. Older highlights retain best-effort matching.
