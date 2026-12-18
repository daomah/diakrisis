# Diakrisis project agenda

## Next steps after Alpha 18

These are plans for review. Keep the current ranking and schedule during the next test cycle.

1. Let another scheduled slot run without a manual build. Compare the scheduled time, actual ready time and the report's “Scheduled build” or “Overdue recovery” label. The label identifies the worker that ran. It cannot establish why Android delayed work. Revisit preparing lists early only with evidence and separate approval.
2. Replace completion tracking with **Past lists**. Archive the outgoing list on replacement, including its order, explanations, curators, window and rollover markers. Retain the referenced events until the archive expires. Label test lists separately. Keep page position confined to the current list. Reserve Completed for Later items marked Done.
3. Separate **Preferences** from publishable templates. See the migration and interaction checks below.
4. Measure and improve personalised builds while preserving discovery quality.
5. Bring a short **Reflection** proposal for review before any implementation.

### Archive and preference checks

- Test every Room migration from the exported schema immediately preceding it, starting with v7. Import existing FinishedList IDs, order, dates and test status. Leave unavailable explanations unknown. Test replacement before and after reaching the recap, including cache pruning.
- Move LocalAction kinds −1 and −2 into private preferences. Reject future negative kinds at the LocalAction write boundary. Key preferences by type, scope and value. Keep a label, date and optional example ID. Store the actual format pattern independently of the example. Verify multiple reasons per note and deduplication across notes.
- Let readers choose multiple concrete reasons for “Fewer like this” from author, curator, topic words, detected format and “Already seen”. Keep the current list fixed. Apply a strong reduction for matching future picks without muting anyone. Handle already-seen IDs separately. Offer “Stop trusting” for a trusted curator. Explain a reduction when it influenced selection.
- Group trust and reductions by scope in Library → Preferences. Show dates and available examples. Allow immediate undo and independent removal without expiry or history. Verify that resetting learned taste preserves the Library, trust and reductions.
- Verify that changing “Fewer” never changes relay filters. Alpha 18 requests public activity by trusted pubkey. Resolve whether that lookup should change before promising identical requests across trust changes.

### Reflection proposal brief

Keep recommendation tuning controls out of scope across versions. Readers shape taste through explicit actions and visible, reversible preferences. Explore an on-demand, local Library view comparing reactions and would-boosts with saves and highlights by topic, author and format. Compare sources by cards included and kept, and compare two periods only where records support it. Offer the same preference controls and explain reset. Exclude passive reading behaviour, scores, nudges and daily activity charts.

## Discovery experiments

- [x] Offer personal imports, chosen curators and bulk imports with a preview.
- [x] Reduce repeated scorecards and offer explicit, reversible feedback.
- [ ] Compare the same follows with and without a trusted curator. Check both the variety of authors and the usefulness of each explanation.
- [ ] [Relay signal source experiment](docs/proposals/signal-relay.md). Deferred until trusted curators have been tested and the experiment has separate approval.

Before implementing the relay proposal, use the then-current schema version. Its evaluation needs three distinguishable groups in Presented (relay window, other window and outside the window). A binary relay marker loses that distinction. Exclude unknown legacy origins and test lists. Count cards included in lists once, regardless of rollover or reading progress.

## Reading list performance

- [x] Measure event preparation, ranking, database writes and cache pruning separately in local build diagnostics.
- [ ] Target a first list in under ten seconds. Compare the first build after launch with consecutive builds using the same follow set.
- [ ] Compare personalised manual builds separately, targeting under ten seconds. Report awake time using uptimeMillis alongside elapsed time including sleep. Awake time includes I/O waits.
- [ ] Assign anonymous relay numbers consistently within each report. Check repeated timeouts before demoting any relay, account for overlapping requests and preserve author and curator coverage.
- [ ] Evaluate storing extracted topic words at ingestion and reading only the fields needed for ranking. Verify identical selections on fixed inputs.

## Project presentation

- [ ] Refresh the README. Open with the reading experience, show how to try the alpha, explain privacy defaults and give contributors a clear path to build and test the app.
- [ ] Add a short GitHub repository description. Suggested wording is “An Android Nostr reader with finite reading lists, private highlights and on-device recommendations.”
