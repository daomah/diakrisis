# Diakrisis

Diakrisis is an Android Nostr reader for people who contribute by choosing what to read, keep and pass on. It is under development.

Each reading list has a last page. Turn through one card at a time, highlight a passage or save an article for later. At the end, “You're caught up” shows what you kept. By default you get up to 25 cards at 07:00 and 19:00 local time. Android may delay background work to conserve battery or wait for a connection. Building early uses the next slot.

Settings → Reading schedule shows when the current list was built, whether you used a slot early and the next scheduled time. When Android delays work, returning to the app requests recovery of the latest due list. Android 12 and later can expedite this work when battery and network conditions allow. A scheduled job already in progress can finish normally. If a build fails or finds no eligible cards, your previous list stays readable. Scheduled builds retry up to twice when sources are available. “Build overdue reading list” requests the missed slot and leaves the next one available.

In alpha debug builds, once you have a reading list, Settings → Reading schedule → Build fresh test list lets you run another discovery test even after building early. Each successful test replaces the current list, skips unread carryovers and leaves your scheduled slots alone. Starting in Alpha 13, test lists have their own author rotation and never enter normal presentation history. Repeated tests can surface the same post. Test actions still contribute to taste. Earlier builds combined regular and test history, so old entries expire together. If no fresh cards are available, your current list stays in place. Private actions stay in Library.

New reading lists skip replies. If you saved a reply or have one in an older reading list, tap “Show conversation” to read the thread opener and parent when available. Missing context is requested from fallback relays when you tap.

Start with a follow pack and no account. A public identity can optionally seed your follows via npub, NIP-05 or Amber. Even “Would boost” is a private shortlist. The app never asks for a secret key, signs events or publishes your actions.

Tap an underlined author or mention in a note to see their public key. Choose “Open in Nostr app” to send that npub to a compatible app in the same Android profile, or copy it. Opening a profile leaves your local follows unchanged.

Library → Completed separates **Finished reading lists** from **Done in Later**. Reaching the recap records the ordered card IDs and list metadata on this device. Expand a list to see cached cards. Lists follow the cache retention setting (30 days by default). Test lists are labeled separately and have no effect on normal presentation history. Older versions only retained the current list, which can be recovered on upgrade if you were on the recap. Marking a saved item Done moves it out of Later and keeps the save.

Reading holds your current reading list. Library keeps your private actions. Later is a reading queue, and Lists holds the collections you name. Select text in an article to highlight it.

Each build requests fresh posts for up to 720 follows, rotating through larger lists. Relay availability and time limits affect what arrives. The reader ranks available posts locally. Diakrisis uses your private actions to find authors and topics you care about and curators who share your interests. It favors articles and original commentary and gives similar posts less space. One author can appear several times. Tap “Why this is here” for details.

## Choosing sources

Use **Add npub or NIP-05** in setup or Settings → Follow sources. Amber continues to import your own follows. With a public address you can choose among three options.

- **This is me** imports your public follows.
- **Trust their taste** checks for recent public activity. After confirmation, posts they highlight, bookmark publicly, repost or react to can enter your next list even if you have no follows or shared interests. Private bookmarks are invisible. If no public picks are available, try a pack or another curator.
- **Import their follows** shows the size of the public list and asks before copying it.

To try someone's taste instead of their existing import, tap **Trust their taste** by the source, then switch off that follow source. You can always switch it back on. Library → Curators lets you remove trust independently. Existing imports stay in place across updates.

## Private feedback

Tap **👎 Fewer** and choose a reason. Cancel leaves no signal. To see fewer puzzle results while keeping a writer’s essays, choose **Posts like this**. Similar short formats also receive less space when one has already appeared in a list. A topic lowers posts containing that term. Author feedback reduces the weight of that person's writing. Curator feedback reduces the influence of their recommendations. “I’ve seen this already” excludes that event and matching text. Available reasons depend on the card.

Each note can have one reason. Undo on the card or in Library → Feedback. Changes affect future lists. Trust and feedback are device-only preferences and never become publishable actions. Paging past a card never changes taste.

## Where a recommendation came from

Settings → Follow sources shows imported accounts, packs and counts. Expand a public key or cached matches when you need the details. Library → Follows filters people by source. A person can belong to several groups and counts once in your total. An import records a snapshot. Reimporting adds missing follows, including people you may have unfollowed locally. It leaves other follows in place.

For a baseline, choose **Use only** on your own confirmed import in Settings. This disables other direct sources for new picks. Someone in a disabled group can still appear via an enabled group, a curator or a normal unread carryover. In Settings → Recommendations, use **Reset taste history** for a fresh start without deleting anything. Only later actions and feedback influence taste until you choose **Use all actions again**. Explicitly chosen curators stay active.

Refresh updates a confirmed public list by key. Remove detaches the list. Both preserve follows shared with other confirmed sources and people you followed individually. Refresh can add someone back after a local unfollow. Neither operation updates a public list.

Versions through Alpha 8 discarded the importing account. Where possible, the app compares older follows with verified public lists already on this device. A cached match is only a clue. Those people remain in the unknown group until you import a matching source.

On new cards, “Why this is here” shows the source and applicable ranking factors at selection time. The alpha-only recency number compares publication times within the eligible posts available for that build. Two posts with the same timestamp share a rank. Carried cards retain the original explanation.

## Troubleshooting

After a build finishes, open Settings → Diagnostics → Review build report. When a job is interrupted, the report includes Android’s stop reason if available. A short interruption label carries into the next report to help diagnose recovery. The latest local report lists the app version, stage durations and up to 24 relay requests by purpose, outcome, elapsed time and event count. Request durations can overlap and include waiting for a connection. Finished means the Quartz flow closed, which can include a relay closing a subscription. Counts are before signature filtering.

Review the report before copying it. The app never uploads it. Copy report uses the system clipboard, which may sync across devices. Delete removes the local report, leaving clipboard copies and the timing summary alone. The report excludes keys, URLs, filter contents, posts and private actions.

## Privacy

Local actions live in the app's Room database. They are excluded from Android backup. Clearing app data removes them. Page position is used only to resume reading and decide which cards can carry over. Recommendations use explicit actions on this device.

Reading from the network still reveals information. Relays can observe your IP and the public keys and event IDs requested. A NIP-05 lookup contacts the named domain. Remote note images, article images and avatars are off by default. You can enable automatic images for the current reading card in setup or Settings → Privacy and media. Posts with content warnings or NSFW labels require a tap to reveal and a separate tap for images. Unmarked posts may still contain explicit material. Loading them reveals your request to their hosts. External links open outside the reader.

The reader asks before following an image redirect and shows the destination host. Permission covers images redirected to that host within the current note. An extensionless link can render as an image when the author supplies matching NIP-92 image metadata. Images over 4 MB require another tap and have a 12 MB limit. If an image fails to load, opening it externally hands its URL to another app, which handles its own privacy and download limits.

Tap “Load preview” on a note to request a title and description from the linked HTTPS site. The site can see your IP address and the URL requested. Automatic previews are a separate option in setup and Settings → Privacy and media, off by default. They cover up to two links on the current card. Sensitive posts always require a tap for previews. Previews skip redirects and external images.

## Development

Use JDK 21, Android SDK Platform 37.0 and Build Tools 37.0.0. Set `ANDROID_HOME` to your SDK root. Minimum supported Android version is API 26.

Set `KTFMT_JAR` to the ktfmt 0.64 standalone jar. Run the tests online once to cache Robolectric’s API 35 Android jar and Gradle dependencies. For subsequent runs use `./gradlew --offline testDebugUnitTest` with the same caches. Review changes to the verification metadata before accepting dependency upgrades.

```sh
java -jar "$KTFMT_JAR" --kotlinlang-style --dry-run --set-exit-if-changed $(find app/src -name "*.kt")
./gradlew testDebugUnitTest lintDebug assembleDebug
./gradlew clean assembleRelease
sha256sum app/build/outputs/apk/release/app-release-unsigned.apk
```

The release APK is unsigned. Compare hashes from clean builds before signing. No release credentials belong in the repository. CI is deferred.

Edit [packs.txt](app/src/main/assets/packs.txt) to curate starter packs. Use one NIP-19 naddr per line. The initial references are drawn from the [NDK follow-pack examples](https://github.com/nostr-dev-kit/ndk/blob/4b86acd13fe3c1284fddcb81a7f0d63e491db64a/svelte/registry/src/routes/(app)/components/follow-pack/%2Bpage.svelte). Pack contents and availability depend on their authors and relays.

See [AGENTS.md](AGENTS.md) for the v1 scope and development rules. Licensed under [GPL-3.0-or-later](LICENSE).
