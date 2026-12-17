# Diakrisis project agenda

## Open product questions

- [ ] Decide whether adding another public identity should import its follows, use its public curation as a taste signal, or offer a choice. Consider separate personal imports, chosen curators with immediate influence, and explicit bulk imports. Preserve existing sources until the reader chooses otherwise.
- [ ] Evaluate reducing repeated game scorecards within a list using examples. Paging past a result must never influence taste.

## Reading list performance

- [x] Measure event preparation, ranking, database writes and cache pruning separately in local build diagnostics.
- [ ] Target a first list in under ten seconds. Compare the first build after launch with consecutive builds using the same follow set.
- [ ] Investigate how to reduce relay wait time while retaining coverage across authors and curators. Check discovery quality alongside build duration.

## Project presentation

- [ ] Refresh the README. Open with the reading experience, show how to try the alpha, explain privacy defaults and give contributors a clear path to build and test the app.
- [ ] Add a short GitHub repository description. Suggested wording is “An Android Nostr reader with finite reading lists, private highlights and on-device recommendations.”
