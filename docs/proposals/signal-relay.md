# Handoff: Relay signal source experiment

**Status: deferred.** Revisit after trusted curators have been tested. This replaces the preliminary note in `docs/proposals/signal-relay.md`. Updated for the Alpha 18 codebase (schema version 7, trusted curators, `Slot.curator`, local preferences).

**Needs the maintainer's approval before any code.** It changes where edition candidates come from, which AGENTS.md lists as "changes to edition or recommender defaults". The maintainer should add the AGENTS.md text in §9 first.

## 1. Goal

Find out whether worthwhile writing from outside the reader's follows, second-degree network and trusted curators can reach editions through **other people's explicit acts of keeping** (highlights and saved lists) seen on one relay the reader chooses. Do this without importing the relay's firehose and without using popularity.

**The question:** over about two weeks of normal editions, do relay-sourced cards turn into saves and highlights at least as often as other window cards?

## 2. Background and reasoning

- **Reach.** Curators come from follows, up to 60 second-degree follows and curators the reader chose to trust. Readers with small or local networks rarely see writing from outside them. Trusted curators help only when the reader already knows whom to trust.
- **Why not the firehose.** A general relay's kind 1 stream has no human judgment behind it, is mostly replies, "gm" posts, bots and spam, and would make the fetch phase slower. With no curator signal, only the topic and format boosts could rank it, and keyword matching is easy to game. AGENTS.md also says "Never substitute global popularity."
- **Why highlights and lists work.** A kind 9802 highlight is a high-effort act of keeping, and bookmark lists (10003/30003) are deliberate saves. These are the kinds the app already treats as signals (`weights` in `BuildEdition.kt`). People who highlight on a large relay are a pool of potential curators the reader's network doesn't reach.
- **Why the window.** AGENTS.md reserves about 15% of each edition for window items from "outside-graph authors saved by" moderate-overlap curators. Relay highlighters are outside the graph by definition. The experiment uses that existing space and takes nothing from the main ranking.
- **Privacy.** Requests without author filters reveal less than follow-based requests: the relay learns that the reader asked for recent highlights, not whom the reader follows. The relay still sees the reader's IP address, as with any relay.

## 3. Scope

**In scope**
- One optional "signal relay" URL in Settings, empty by default, so the feature is off.
- At build time: one bounded request to that relay for recent highlights, articles and bookmark lists, plus one bounded request to resolve what those events point at.
- Relay highlighters and list owners become **relay curators**, who can contribute **window cards only**.
- A clear label and explanation on those cards.
- Recording each presented card's origin, so the evaluation in §4.6 can come from explicit actions alone.

**Out of scope**
- Kind 1 notes from the relay as direct candidates.
- More than one signal relay, topic or community relays, or a relay browsing screen.
- Changing the 15% window share, the scoring weights or the main ranking.
- Any network write. The transport stays REQ/CLOSE only.
- Any default relay. The reader must enter one.
- Automatically trusting relay curators. The reader may choose to trust one through the existing trusted-curator flow.

## 4. Design

### 4.1 Setting
- A `signalRelay` preference holding one `wss://` URL. Default empty. Validate with `isRelay()`.
- Settings field: "Signal relay (experimental)". Help text: "Finds highlights and saved lists from people outside your network. The relay sees your IP address and that you asked for recent highlights. Off when empty."
- Show it whenever the app is an alpha build, not only in debug builds.

### 4.2 Fetch (in `Relays.fetch`)
- Only when `signalRelay` is set **and** the reader has at least one weighted private action. With no actions, affinity is zero and relay curators could never qualify, so skip the request.
- **Request A**, one REQ to the signal relay, with `since = now − 3 days`:
  - `kinds=[9802], limit=200`
  - `kinds=[30023], limit=60` (only so highlight targets resolve, never candidates by themselves)
  - `kinds=[10003, 30003], limit=60`
- **Request B**: resolve the `e` and `a` targets of Request A that aren't already cached. Ask the signal relay first, then fallback relays. Cap at 60 ids and 15 article addresses.
- Run Request A **alongside** the curator-activity phase, not after it. It must not add a sequential wait. Use the same per-relay wait as that phase. Both requests count against the existing per-build request budget.
- Record both requests in the build report under a new `Phase.Signal`, with outcome, duration and event count only (no URL), like other phases.
- Keep everything that already applies: signature checks before storage, size limits, the future-timestamp check, filter matching, skipping AUTH relays, and skipping negative reactions.

### 4.3 Relay curators (in `recommend`)
- Relay curators are pubkeys that authored events from Request A, excluding:
  - anyone already in the graph (follows plus second-degree) or already trusted, who keeps their existing role;
  - **self-promotion**: a highlight or list item whose target author is the curator themselves.
- Cap the pool at 40 relay curators, ranked by number of distinct resolved targets.
- Build their signals with `curatorSignals` exactly like other curators, then compute affinity with the existing `overlap` / `thematicOverlap`.
- Keep relay signals in a separate map from `public` so their effect can be measured.
- Existing "Fewer like this" feedback for a curator, author, topic or format applies to relay picks as it does elsewhere.

### 4.4 Selection (in `edition`)
- A relay-sourced candidate needs **at least one relay curator with affinity > 0** acting on it. Unresolved targets are dropped.
- Relay picks are **always window cards**, competing only inside the existing quota of `round(size × 0.15)`.
- **At most half the window quota, rounded down**, may be relay picks: 2 of 4 at the default size of 25. The rest of the window works as before, so each edition holds both kinds for comparison.
- Rank relay picks with the existing score, then run them through the existing variety and template-shape checks.
- **At most one relay pick per relay curator per edition.** This caps curators, not authors, so it doesn't conflict with the no-author-quota decision.
- Presentation history, reply exclusion and sensitive-content gating behave exactly as now.

### 4.5 Card origin and explanation
- Add `origin: String` to `Card`, empty by default and `"relay"` for these picks. Reuse the existing `curator` column for the relay curator.
- Add the matching `origin` column to `Presented`.
- This needs a **Room migration from version 7 to 8**: `ALTER TABLE Slot ADD COLUMN origin TEXT NOT NULL DEFAULT ''` and the same for `Presented`. Add a migration test from the real version 7 schema, like the existing version 1 test.
- Card header: `"Window · Via signal relay"`.
- "Why this is here" states only computed evidence, for example:
  > Window pick via relay.example.com. Ana highlighted this. Ana is outside your network. Her saves overlap yours on philosophy, Bitcoin.
- Offer "Trust this curator" from the explanation, using the existing trusted-curator flow.

### 4.6 Evaluation (local, explicit actions only)
- In alpha Diagnostics, show for the last 14 days:
  - relay window cards presented, and how many received a save, highlight or would-boost;
  - the same two figures for other window cards;
  - the same two figures for non-window cards.
- Compute this on the fly by joining `Presented.origin` with `LocalAction.target`. **Record nothing new**: no page position, no seen state, no time on card, no open counts (hard rule 4).
- Test lists are already excluded from `Presented`, so they don't affect the figures.

## 5. Leave unchanged
- `Transport.kt`'s REQ/CLOSE-only guard.
- No reaction or like counts anywhere. Curator activity appears only as evidence on a card ("Ana highlighted this"), never as a total.
- No new dependencies.
- Private-action template shapes and storage rules.

## 6. Suggested commits (one concern each)
1. Settings preference, validation and help text, with no effect on builds.
2. Requests A and B in `Relays.fetch`, in parallel with the curator phase, plus `Phase.Signal` in the build report.
3. Relay curator extraction, self-promotion exclusion and the 40-curator cap.
4. Window selection with the half-quota and one-per-curator caps, and the explanations.
5. The `origin` column, the version 7 to 8 migration and its test.
6. Evaluation figures in alpha Diagnostics.
7. Docs: README privacy paragraph, CHANGELOG and ROADMAP.

## 7. Tests
- **Off by default:** with an empty `signalRelay`, no extra requests and identical editions.
- **Cold start:** with no private actions, no request to the signal relay.
- **Window only:** relay picks only in window positions, never more than half the quota, at most one per relay curator.
- **No firehose:** a kind 1 note from the signal relay that no relay curator acted on is never selected.
- **Self-promotion:** a highlight of one's own note doesn't make it eligible.
- **Role precedence:** a highlighter who is a follow, second-degree follow or trusted curator keeps that role.
- **Feedback:** "Fewer like this" for a curator or author suppresses matching relay picks.
- **History:** relay picks are recorded with origin `relay`, never repeated, and roll over at most once.
- **Signatures:** relay events with bad signatures are rejected before storage.
- **Migration:** version 7 to 8 preserves saves, highlights, follows, sources, trust, feedback and history.
- **Evaluation:** figures come only from `LocalAction` and `Presented` and are correct on fixture data.

## 8. Acceptance criteria
- With the feature off, behaviour and tests are unchanged.
- With it on, list-ready time grows by **no more than about 1 s** over the current median, per the build report.
- Every relay card has a correct, evidence-based explanation and a visible label.
- Evaluation figures appear in alpha Diagnostics without new behavioural tracking.
- All hard rules still hold.

## 9. Proposed AGENTS.md addition (maintainer to approve and insert)
> **Signal relay (experiment).** The reader may name one relay as a source of curator signals. Request only recent highlights (9802), articles (30023) and bookmark lists (10003/30003) from it, with `since` and `limit` bounds. Its authors become relay curators, used only for window items, at most half of the window quota and at most one pick per curator per edition. Never use the relay's notes as direct candidates. Off by default. No default relay.

## 10. Questions for the maintainer
1. Is a 3-day lookback right, or should it match the edition interval (about 12 h)?
2. Should bookmark lists count from the start, or highlights only for a cleaner first test?
3. Which relay to test with? A large general relay stresses spam resistance. A relay where long-form writers are active may say more about quality.
4. What result means "keep it"? Suggested: relay window cards get saved or highlighted at least as often as other window cards over 14 days, with at least 20 relay cards presented.

**Main risk:** spam resistance. Highlights are harder to fake at scale than notes, but not impossible. If junk gets through, tighten §4.3 before widening anything, for example by requiring a minimum number of resolved highlights per relay curator.
