# Diakrisis project agenda

## Open product questions

- [x] Offer personal imports, chosen curators and bulk imports with a preview.
- [x] Reduce repeated scorecards and offer explicit, reversible feedback.
- [ ] Compare the same follows with and without a trusted curator. Check both the variety of authors and the usefulness of each explanation.
- [ ] [Relay signal source experiment](docs/proposals/signal-relay.md). Deferred until trusted curators have been tested and the experiment has separate approval.

## Reading list performance

- [x] Measure event preparation, ranking, database writes and cache pruning separately in local build diagnostics.
- [ ] Target a first list in under ten seconds. Compare the first build after launch with consecutive builds using the same follow set.
- [ ] Investigate how to reduce relay wait time while retaining coverage across authors and curators. Check discovery quality alongside build duration.

## Project presentation

- [ ] Refresh the README. Open with the reading experience, show how to try the alpha, explain privacy defaults and give contributors a clear path to build and test the app.
- [ ] Add a short GitHub repository description. Suggested wording is “An Android Nostr reader with finite reading lists, private highlights and on-device recommendations.”
