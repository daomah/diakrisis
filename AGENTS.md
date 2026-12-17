# Diakrisis

Read this entire handoff before writing code. Diakrisis (formerly Lurkstr) is an Android Nostr client for readers and curators. Consumption is contribution. A successful session ends with something kept. Give readers a natural stopping point. Public curation must always be a deliberate choice.

## Hard rules

1. No infinite scroll. Finite editions end with “You're caught up”.
2. No load more past that end. Search, lists, packs and profiles remain available on demand.
3. No push notifications in v1.
4. No engagement metrics for ranking. Never record dwell time, scrolling, session length or open counts. Use page position only for read state.
5. Never show reaction or like counts before the user acts on a note.
6. No analytics, telemetry, crash reporters or third-party SDKs that phone home.
7. Never accept, import or hold an nsec. Amber via NIP-55 is the only signer. In v1 request only the public key.
8. No server component. Compute recommendations on device.
9. No signing or publishing in v1. Never transmit private actions. No NIP-42 AUTH.
10. No hooks to pull people back, including streaks, badges, missed-content prompts or red dots.

Stop and ask the maintainer about any conflict, anything touching these rules, any network write for any reason, changes to edition or recommender defaults, or dependencies beyond Quartz, AndroidX, Compose, Room, WorkManager and test libraries. OkHttp 5.5.1 is approved as a direct pin of Quartz’s client. CommonMark Java 0.33.0 is approved for native Compose rendering. Commits and pushes to this repository are pre-approved.

## Git identity

Use `daomah <git@daomah.space>` for both author and committer. Verify both identities before committing. Never use an inherited identity.

## Platform

- Kotlin, Jetpack Compose, Material 3, Room/SQLite, minSdk 26 (state a reason for any adjustment), application ID `org.diakrisis.app`.
- Prefer Quartz for event models, verification, bech32/NIP-19 and pooled relay connections. Check Maven Central at project start and pin the latest exact `com.vitorpamplona.quartz:quartz` release (MIT). Upgrade deliberately in a separate commit. Record upstream gaps or bugs with minimal reproductions in UPSTREAM.md.
- GPL-3.0-or-later, GitHub hosting, Zapstore target. Reproducible builds from the outset. No proprietary dependencies or Google Play Services. CI deferred by the maintainer, including Forgejo workflows.
- No v1 publishing, pack creation, recommender tuning UI, composing, replies, zaps, DMs, notifications or encrypted sync. Design for later publication without implementing it.

## Onboarding and discovery

Offer personal import, explicit trust in a public curator, and bulk import with a size preview. Keep existing imports until explicitly changed. Trust grants immediate influence from public picks without copying follows. Store trust and reversible negative feedback as local preferences excluded from publication. Apply negative signals only to the chosen scope. Reduce repetitive short templates across a list. Never infer negative feedback from paging.

On first launch, offer account-free pack discovery, Amber, and read-only npub or NIP-05 together. Keep sample reactions optional. Allow a first edition without an account. Offer read-only npub or cached NIP-05 lookup, or Amber identification via NIP-55 intents. Use kind 3 follows and kind 10002 relays as read-only seeds. Keep local follows visibly private and separate from the imported list.

Give packs a top-level tab. Bundle a small maintainer-curated file of naddr references in the repo, never copies of content. Resolve live and support live discovery. Browse NIP-51 starter packs (39089) and follow sets (30000). Search titles and descriptions. Show title, description, creator, members and short bios. Follow all or individual members locally. Packs alone must support an edition with zero prior follows.

## Private curation

Store every action locally as an unsigned template with original created_at. No action makes a network write. In “Library” let users view, edit and delete all private actions, including local follows and unfollows. “Would boost” is the private shortlist for sharing and the first publication option planned for v2.

| Action | Event shape | Weight |
| --- | --- | --- |
| Highlight | NIP-84 kind 9802 | 4 |
| Save to list | NIP-51 | 3 |
| Would boost | kind 6/16 | 2 |
| Emoji reaction | kind 7 | 1 |

## Editions

- Choose standalone notes and articles for edition pages. Exclude replies from new pages and rollover. Offer conversation context on existing and saved replies.
- Default to 25 items at 07:00 and 19:00 local time. Make size and schedule configurable. Build fixed batches at scheduled times. An explicit early build consumes the next scheduled slot. Allow at most one edition ahead and never rebuild that slot at its scheduled time. Opening between slots returns to the current edition or end screen.
- Page through one card at a time. Paging past a card marks it seen without manual confirmation. Only never-reached cards roll over, once, ahead of new items within the size limit. A reached card cannot roll over even if the reader stops there. Keep position out of scoring.
- Aim for about 15% window items with a subtle marker. End with “You're caught up” and an edition recap of saves, highlights and reactions. No further page, recommendations or invitations to keep reading.

Temporary maintainer-approved alpha test exception to rules 1–2 only for the Settings control “Build fresh test list”. Gate it in the UI and worker to debug alpha versions. Each request replaces a finite list, never appends or offers more from the end screen. Skip rollover and keep test presentations out of normal history and schedule rotation. Remove this control before distribution beyond testing.

## Reader and media

Treat NIP-23 articles (30023) as first-class edition items. Render Markdown headings, lists, block quotes, links, images and nostr: references. Offer adjustable type, no counts in the reader and text selection for private 9802 highlights with the article address in an a tag and quoted text. Restore highlights on reopening and include them in Library. Give the finite save-for-later queue a count and an empty state.

Cache edition contents including article text for offline reading. No automatic requests to remote media hosts by default. Offer opt-in loading for the visible reading card in setup and Settings. Hide posts tagged with content-warning or NSFW until explicitly revealed and always require a separate tap for their images. Require a “Load images” tap per article. Offer text previews on demand for public HTTPS links. Keep automatic previews off by default and always require a tap for sensitive content. Generate default avatar placeholders from pubkeys and provide explicit opt-in for remote avatars.

## Storage

Use Room with these semantics. Names can vary.

- CachedEvent stores id, pubkey, kind, created_at, tags JSON, content, sig, relay_seen_on and fetched_at. Verify every event signature before storage. Reject invalid events. Prune only unreferenced events older than a configurable window (30 days by default).
- LocalAction stores local_id, kind, original created_at, tags JSON, content, target_event_id or target_address, visibility (private in v1, published reserved) and published_event_id (null in v1). Preserve templates for future Amber signing without conversion or migration. Never auto-prune.
- LocalFollow stores pubkey, source (manual, pack:<naddr> or import:kind3) and added_at.
- Edition stores id, scheduled_for, built_at, size, ordered items, slot type (taste, window, rollover) and per-card read state.
- RecScore caches local recommendation data with computed_at for invalidation.

## Recommendations and relays

Use only explicit private signals with the weights above. Compare them with public reactions, reposts, highlights and list items from follows and capped second-degree follows. Weighted Jaccard is a suitable overlap measure. Sum curator overlap times action weight per candidate, boost long-form and apply recency decay. Explain each inclusion. With no actions, use recency from follows and pack members with the long-form boost.

Alpha 8 experiments with author and topic affinity from explicit actions, topical curator overlap, stronger long-form weighting, format preferences and near-duplicate penalties. Avoid fixed author quotas.

Select window items from moderate-overlap curators (roughly 20–40% of the top score) or outside-graph authors saved by them. Never substitute global popularity.

Build only at edition time or on explicit request through WorkManager with battery and network constraints. Cap queries per build and concurrent connections. Use Quartz's pool. Use configurable bootstrap/fallback relays for packs and relay lists. Follow NIP-65 outbox routing via authors' kind 10002 write relays. Allow read-only REQ subscriptions and cached NIP-05 lookups. Skip relays requiring AUTH and log the skip locally without private data.

## kyrieterm

Use these token names. Vigil is the default dark theme.

| Token | Hex | Vigil Material 3 role |
| --- | --- | --- |
| abyss | #0A0A12 | background, onPrimary, onTertiary |
| void | #111120 | surface |
| midnight | #1A1A2E | surfaceContainer |
| fallen | #252538 | outlineVariant |
| steel | #3E4A6B | surfaceContainerHigh |
| ash | #5A5A78 | decorative outlines only |
| lamb | #E8E8F0 | onBackground, onSurface |
| theotokos | #C792EA | primary |
| deep-violet | #7B5EA7 | primaryContainer |
| firmament | #4FC3F7 | secondary |
| halo | #E8C27A | tertiary |
| antichrist | #FF4550 | error |
| martyrdom | #FF6B91 | errorContainer |

Pascha is optional light mode with lamb background, midnight text, deep-violet primary and halo fills with abyss text. Never use halo text on lamb. Reserve halo exclusively for saves, highlights, reactions, follow-from-pack and edition recaps. Reading surfaces use abyss/void with lamb text. Body text must meet 4.5:1 contrast. Lighten secondary neutrals as needed.

## Definition of done

Review all hard rules before each PR. Verify the acceptance criteria throughout this handoff. Unit-test template persistence and round trips, edition size, window share, one-slot early builds, rollover, end state, recommendation scoring, cold start and signature rejection. Verify release reproducibility and absence of proprietary dependencies. Explain the philosophy in README.md and record any Quartz issues in UPSTREAM.md.
