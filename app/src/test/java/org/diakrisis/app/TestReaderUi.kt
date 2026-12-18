package org.diakrisis.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip19Bech32.entities.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TestReaderUi {
    @get:Rule(order = 0)
    val host =
        object : org.junit.rules.ExternalResource() {
            override fun before() {
                val app = org.robolectric.RuntimeEnvironment.getApplication()
                val component =
                    android.content.ComponentName(
                        app,
                        androidx.activity.ComponentActivity::class.java,
                    )
                org.robolectric.Shadows.shadowOf(app.packageManager)
                    .addActivityIfNotPresent(component)
            }
        }
    @get:Rule(order = 1) val ui = createComposeRule()
    private val key = "ab".repeat(32)
    private val id = "cd".repeat(32)
    private val event = Event(id, key, 2, 1, emptyArray(), "An earlier prediction", "")
    private val shelf =
        Shelf(
            mapOf(id to event),
            emptySet(),
            emptyList(),
            null,
            emptyList(),
            emptyList(),
            mapOf(key to JSONObject().put("name", "Max")),
        )

    @Test
    fun chooseIdentityOrPacks() {
        var imported = ""
        var amber = false
        var packs = false
        ui.setContent {
            var step by remember { mutableStateOf("choose") }
            Welcome(
                shelf,
                step,
                { step = it },
                { packs = true },
                { amber = true },
                { imported = it },
                {},
                false,
                {},
                {},
            )
        }
        ui.onNodeWithText("Explore packs without an account").assertIsDisplayed().performClick()
        ui.onNodeWithText("Use Amber").assertIsDisplayed().performClick()
        ui.onNodeWithText("Add npub or NIP-05").assertIsDisplayed().performClick()
        ui.onNode(hasSetTextAction()).performTextInput(NPub.create(key))
        ui.onNodeWithText("This is me · Import follows").performClick()
        ui.runOnIdle {
            assertTrue(amber && packs)
            assertEquals(NPub.create(key), imported)
        }
    }

    @Test
    fun followButtonsHaveVisibleText() {
        val pack =
            Event(id, key, 1, 39089, arrayOf(arrayOf("p", key), arrayOf("d", "test")), "", "")
        var followed = false
        ui.setContent {
            Members(pack, shelf, false) { keys, _, remove ->
                followed = keys == listOf(key) && !remove
            }
        }
        ui.onNodeWithText("Follow all privately").assertIsDisplayed()
        ui.onNodeWithText("Follow").assertIsDisplayed().performClick()
        ui.runOnIdle { assertTrue(followed) }
    }

    @Test
    fun noteControlsAreLabeledAndSaveWorks() {
        var saved = ""
        ui.setContent {
            Column { NoteActions(event, emptyList(), {}) { _, _, _, list -> saved = list } }
        }
        ui.onNodeWithText("React", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Would boost").assertIsDisplayed()
        ui.onNodeWithText("Save to list").performClick()
        ui.onNodeWithText("Save").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals("Later", saved) }
    }

    @Test
    fun firstEditionWithPacksNeedsNoIdentity() {
        var built = false
        ui.setContent {
            Welcome(
                shelf.copy(packs = listOf(event)),
                "review",
                {},
                {},
                { fail("Amber should not open") },
                { fail("Identity import should not run") },
                { built = true },
                false,
                {},
                {},
            )
        }
        ui.onNodeWithText("Build my first reading list").performClick()
        ui.runOnIdle { assertTrue(built) }
    }

    @Test
    fun recapGroupsPrivateActionsByNote() {
        val actions =
            listOf(
                template(event, 7, "❤", 42),
                template(event, 6, "", 42),
                template(event, 30003, "", 42),
            )
        val end =
            shelf.copy(
                issue = Issue(42, 42, 1, 1),
                cards = listOf(Card(id, "From follows", seen = true)),
                actions = actions,
            )
        ui.setContent { Pages(end, {}, {}, { _, _, _, _ -> }, {}) }
        ui.onNodeWithText("You're caught up").assertIsDisplayed()
        ui.onNodeWithText("Saved to Later", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Would boost", substring = true).assertIsDisplayed()
        ui.onAllNodesWithText(event.content).assertCountEquals(1)
        ui.onNodeWithText("Build next reading list early").assertDoesNotExist()
    }

    @Test
    fun referencesRenderFromCacheWithoutRecursion() {
        val profile = NProfile.create(key, null)
        val quote = NEvent.create(id, key, 1, null)
        val raw = "Hello @${NPub.create(key)}, nostr:$profile!\nnostr:$quote"
        assertEquals("Hello @Max, @Max!\n↳ Max", shelf.readable(raw))
        assertEquals(
            listOf(Reference(key, true), Reference(key, true), Reference(id, false)),
            references(raw),
        )
        ui.setContent { Column { NoteBody(raw, shelf) } }
        ui.onNodeWithText("Hello @Max, @Max!").assertIsDisplayed()
        ui.onNodeWithText(event.content).assertIsDisplayed()
        ui.onNodeWithText("nevent1", substring = true).assertDoesNotExist()
    }

    @Test
    fun missingQuoteAndProfileStayCompact() {
        val missing = "00".repeat(32)
        val raw = "nostr:" + NNote.create(missing)
        assertTrue(shelf.readable(NPub.create(missing)).length < 20)
        assertEquals("ordinary text", shelf.readable("ordinary text"))
        ui.setContent { Column { NoteBody(raw, shelf) } }
        ui.onNodeWithText("Quoted note unavailable").assertIsDisplayed()
    }

    @Test
    fun replyShowsCachedParentAndRemoteMediaRequiresConsent() {
        val url = "https://cdn.example.org/image.jpg"
        val reply =
            Event(
                "ef".repeat(32),
                key,
                3,
                1,
                arrayOf(arrayOf("e", id, "", "reply")),
                "GM.\n$url",
                "",
            )
        ui.setContent {
            Column {
                Conversation(reply, shelf)
                NoteBody(reply.content, shelf)
            }
        }
        ui.onNodeWithText(event.content).assertDoesNotExist()
        ui.onNodeWithText("Reply · Show conversation").performClick()
        ui.onNodeWithText("In reply to Max").assertExists()
        ui.onNodeWithText(event.content).assertExists()
        ui.onNodeWithText("Load image · cdn.example.org").assertExists()
        ui.onNodeWithText(url, substring = true).assertDoesNotExist()
        assertEquals("GM.\n[Image]", shelf.readable(reply.content))
    }

    @Test
    fun undoTargetsIndividualPrivateEntries() {
        val actions =
            listOf(
                template(event, 7, "❤", 42),
                template(event, 6, "", 42),
                template(event, 30003, "", 42),
            )
        val removed = mutableListOf<LocalAction>()
        ui.setContent {
            var current by remember { mutableStateOf(actions) }
            Column {
                NoteActions(
                    event,
                    current,
                    {
                        removed.add(it)
                        current = current - it
                    },
                ) { _, _, _, _ ->
                }
            }
        }
        ui.onNodeWithText("Undo boost").performClick()
        ui.onNodeWithText("Would boost").assertExists()
        ui.onNodeWithText("Undo save").performClick()
        ui.onNodeWithText("Undo ❤").performClick()
        ui.runOnIdle { assertEquals(listOf(6, 30003, 7), removed.map { it.kind }) }
    }

    @Test
    fun laterAndCustomListsAreSeparate() {
        val saved =
            shelf.copy(
                actions =
                    listOf(
                        template(event, 30003, "", 42),
                        template(event, 30003, "", 42, "Research"),
                    )
            )
        ui.setContent { Column { Discernment(saved, {}, {}, {}, { _, _, _ -> }) } }
        ui.onNodeWithText("1 private entry").assertExists()
        ui.onNodeWithText("Research").assertDoesNotExist()
        ui.onNodeWithText("Lists").performClick()
        ui.onNodeWithText("1 private entry").assertExists()
        ui.onNodeWithText("Research").assertExists()
    }

    @Test
    fun importFeedbackDistinguishesResults() {
        ui.setContent {
            var success by remember { mutableStateOf(false) }
            ImportNotice(success, "Details") { success = true }
        }
        ui.onNodeWithText("Import failed").assertIsDisplayed()
        ui.onNodeWithText("Dismiss").performClick()
        ui.onNodeWithText("Import complete").assertIsDisplayed()
    }

    @Test
    fun markedPostsDoNotFetchImagesOnReveal() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        app.prefs().edit().putBoolean("noteImages", true).apply()
        val sensitive =
            Event(
                id,
                key,
                1,
                1,
                arrayOf(arrayOf("content-warning", "")),
                "Hidden text\nhttps://cdn.example.org/photo.jpg",
                "",
            )
        val current =
            shelf.copy(
                events = mapOf(id to sensitive),
                cards = listOf(Card(id, "")),
                issue = Issue(42, 42, 1),
            )
        ui.setContent { Column { Pages(current, {}, {}, { _, _, _, _ -> }, {}) } }
        ui.onNodeWithText("Hidden text").assertDoesNotExist()
        ui.onNodeWithText("Show content").performClick()
        ui.onNodeWithText("Hidden text").assertExists()
        ui.onNodeWithText("Load image · cdn.example.org").assertExists()
        ui.onNodeWithText("Hide content").performClick()
        ui.onNodeWithText("Hidden text").assertDoesNotExist()
    }

    @Test
    fun hideSensitiveQuotesAndHandleProfileLinks() {
        val sensitive = Event(id, key, 1, 1, arrayOf(arrayOf("t", "NSFW")), "Hidden quote", "")
        val current = shelf.copy(events = mapOf(id to sensitive))
        assertEquals("@Max", current.readable("https://njump.me/" + NPub.create(key)))
        val article =
            markdown("Hello nostr:" + NPub.create(key), emptyList(), 19) { current.readable(it) }
        assertEquals("Hello @Max", article.body.text.trim())
        ui.setContent { Column { NoteBody("nostr:" + NNote.create(id), current) } }
        ui.onNodeWithText("Hidden quote").assertDoesNotExist()
        ui.onNodeWithText("Show content").performClick()
        ui.onNodeWithText("Hidden quote").assertExists()
    }

    @Test
    fun noteImagesAreOptInAndPreferencePersists() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        assertFalse(app.autoImages())
        ui.setContent { Column { ImagePreference() } }
        ui.onNode(isToggleable()).assertIsOff().performClick()
        ui.runOnIdle { assertTrue(app.autoImages()) }
        ui.onNode(isToggleable()).assertIsOn().performClick()
        ui.runOnIdle { assertFalse(app.autoImages()) }
    }

    @Test
    fun previewNeedsSeparateConsentAndUsesOnlyText() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        assertFalse(app.automaticPreviews())
        val html =
            """<html><head><title>Fallback</title><meta content="Tea &amp; Coffee" property="og:title"><meta name='description' content='A short essay.'><meta property="og:image" content="https://cdn.example.org/hidden.png"></head></html>"""
        assertEquals(Preview("Tea & Coffee", "A short essay."), parsePreview(html))
        assertEquals("Fallback", parsePreview("<title>Fallback</title>")?.title)
        assertNull(parsePreview("<script>alert('x')</script>"))
        ui.setContent { Column { LinkPreviews("Go to https://example.org/story.", true, false) } }
        ui.onNodeWithText("Load preview · example.org").assertIsDisplayed()
    }

    @Test
    fun sensitivePreviewStillNeedsTapWhenAutoIsEnabled() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        app.prefs().edit().putBoolean("linkPreviews", true).apply()
        ui.setContent {
            Column {
                LinkPreviews("https://example.org/a", true, true)
                LinkPreviews("https://another.example.org/b", false, false)
            }
        }
        ui.onNodeWithText("Load preview · example.org").assertIsDisplayed()
        ui.onNodeWithText("another.example.org", substring = true).assertDoesNotExist()
    }

    @Test
    fun testListRemainsAvailableAfterBuildingAhead() {
        var requests = 0
        ui.setContent {
            Settings(
                org.robolectric.RuntimeEnvironment.getApplication(),
                Sources(),
                false,
                false,
                {},
                {},
                Issue(now() + 3600, now(), 25),
                { fail() },
                { requests++ },
                false,
                {},
                {},
                {},
            )
        }
        ui.onNodeWithText("Cards per reading list").assertDoesNotExist()
        ui.onNodeWithText("Reading schedule").performClick()
        ui.onNodeWithText("Build next reading list early").assertIsNotEnabled()
        ui.onNodeWithText("Build fresh test list").performClick().performClick()
        ui.runOnIdle { assertEquals(2, requests) }
    }

    @Test
    fun reportNeedsReviewBeforeCopyAndCanBeDeleted() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val text = "Posts · Timeout · 25 ms · 0 events"
        app.prefs().edit().putString("localReport", text).apply()
        ui.setContent { ReportButton(app, false) }
        ui.onNodeWithText("Copy report").assertDoesNotExist()
        ui.onNodeWithText("Review build report").performClick()
        ui.onNodeWithText(text).assertIsDisplayed()
        ui.onNodeWithText("Copy report").performClick()
        ui.runOnIdle {
            assertEquals(
                text,
                app.getSystemService(android.content.ClipboardManager::class.java)!!
                    .primaryClip!!
                    .getItemAt(0)
                    .text
                    .toString(),
            )
        }
        ui.onNodeWithText("Delete").performClick()
        ui.onNodeWithText("Review build report").assertDoesNotExist()
    }

    @Test
    fun useOnlyDisablesOtherSourcesReversibly() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val sources =
            Sources(
                mapOf(
                    Source("Mine", id = "mine") to setOf(key),
                    Source("Others", id = "others") to setOf(id),
                )
            )
        ui.setContent {
            Settings(app, sources, false, false, {}, {}, null, {}, {}, false, {}, {}, {})
        }
        ui.onNodeWithText("Follow sources").performClick()
        ui.onAllNodesWithText("Use only")[0].performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle {
            assertEquals(setOf("others"), app.prefs().getStringSet("disabledSources", null))
        }
        ui.onNodeWithText("Enable all sources").performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { assertTrue(app.prefs().getStringSet("disabledSources", null)!!.isEmpty()) }
    }

    @Test
    fun settingsKeepFormsAndDiagnosticsSeparate() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        app.prefs().edit().putString("localReport", "test report").apply()
        ui.setContent {
            Settings(app, Sources(), false, false, {}, {}, null, {}, {}, false, {}, {}, {})
        }
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText("Review build report").assertDoesNotExist()
        ui.onNodeWithText("Reading schedule").performClick()
        ui.onNodeWithText("Cache days").assertDoesNotExist()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("17")
        ui.onNodeWithText("Save schedule").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(17, app.prefs().getInt("size", 0))
            assertFalse(app.prefs().contains("days"))
        }
        ui.onNodeWithText("‹ Settings").performScrollTo().performClick()
        ui.onNodeWithText("17 cards", substring = true).assertExists()
        ui.onNodeWithText("Diagnostics").performScrollTo().performClick()
        ui.onNodeWithText("Review build report").assertIsDisplayed()
        ui.onNodeWithText("‹ Settings").performClick()
        ui.onNodeWithText("Follow sources").performScrollTo().performClick()
        ui.onNodeWithText("Add npub or NIP-05").performClick()
        ui.onNodeWithText("npub or NIP-05").assertExists()
        ui.onNodeWithText("‹ Follow sources").performClick()
        ui.onNodeWithText("Add npub or NIP-05").assertExists()
    }

    @Test
    fun authorOnlyHandsOffThePublicKeyAfterChoosingOpen() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val typed = profileIntent(key)
        assertEquals("nostr:" + NPub.create(key), typed.dataString)
        assertEquals(android.content.Intent.ACTION_VIEW, typed.action)
        assertNull(typed.extras)
        assertTrue(runCatching { profileIntent("nsec1bad") }.isFailure)
        ui.setContent { ProfileName(shelf, key) }
        ui.onNodeWithText("Max").performClick()
        ui.onNodeWithText("Open in Nostr app").assertIsDisplayed()
        ui.onNodeWithText("Copy npub").performClick()
        ui.runOnIdle {
            assertEquals(
                NPub.create(key),
                app.getSystemService(android.content.ClipboardManager::class.java)!!
                    .primaryClip!!
                    .getItemAt(0)
                    .text
                    .toString(),
            )
        }
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithText("Copy npub").assertDoesNotExist()
    }

    @Test
    fun mentionsUseKeysEvenWhenTwoNamesMatch() {
        val other =
            shelf.copy(
                profiles =
                    mapOf(
                        key to JSONObject().put("name", "Max"),
                        id to JSONObject().put("name", "Max"),
                    )
            )
        val text = "nostr:" + NPub.create(key) + " @" + NProfile.create(id, null)
        var body = androidx.compose.ui.text.AnnotatedString("")
        ui.setContent {
            body = profileText(other, text)
            androidx.compose.material3.Text(body)
        }
        ui.runOnIdle {
            val links = body.getLinkAnnotations(0, body.length)
            assertEquals(
                listOf(key, id),
                links.map { (it.item as androidx.compose.ui.text.LinkAnnotation.Clickable).tag },
            )
        }
    }

    @Test
    fun feedbackNeedsAReasonAndCanBeUndone() {
        ui.setContent {
            var actions by remember { mutableStateOf(emptyList<LocalAction>()) }
            FeedbackButton(
                event,
                Card(id, ""),
                shelf.copy(actions = actions),
                { actions = listOf(it) },
                { actions = emptyList() },
            )
        }
        ui.onNodeWithText("👎 Fewer").performClick()
        ui.onNodeWithText("This curator", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Cancel").performScrollTo().performClick()
        ui.onNodeWithText("👎 Fewer").performClick()
        ui.onNodeWithText("This author · Max").performScrollTo().performClick()
        ui.onNodeWithText("Undo feedback").performClick()
        ui.onNodeWithText("👎 Fewer").assertExists()
    }

    @Test
    fun previewAndTrustNeverInvokePersonalImport() {
        val choices = mutableListOf<ImportMode>()
        ui.setContent {
            Column {
                ImportOptions("ana@example.org", false, { fail() }, { _, mode -> choices += mode })
            }
        }
        ui.onNodeWithText("Trust their taste").performClick()
        ui.onNodeWithText("Import their follows · Preview size").performClick()
        assertEquals(listOf(ImportMode.Trust, ImportMode.Bulk), choices)
    }

    @Test
    fun redirectsShareConsentOnlyWithinOneNoteAndHost() {
        var loads = 0
        val gate = ImagePermissions()
        val other = ImagePermissions()
        ui.setContent {
            Column {
                repeat(2) { RedirectConsent(gate, "cdn.example.org") { loads++ } }
                RedirectConsent(gate, "elsewhere.example.org") { fail() }
            }
        }
        ui.onNodeWithText("Load images from cdn.example.org · this note only").performClick()
        ui.runOnIdle {
            assertEquals(2, loads)
            assertTrue(other.allowed.isEmpty())
        }
        ui.onNodeWithText("Load images from elsewhere.example.org · this note only").assertExists()
    }

    @Test
    fun completedShowsFinishedListsSeparatelyFromLater() {
        val current =
            shelf.copy(
                finished = listOf(FinishedList(3, 1, true, id), FinishedList(1, 1, false, id))
            )
        ui.setContent { Column { Discernment(current, {}, {}, {}, { _, _, _ -> }) } }
        ui.onNodeWithText("Completed").performClick()
        ui.onNodeWithText("Finished reading lists").assertExists()
        ui.onNodeWithText("Test list ·", substring = true).assertExists()
        ui.onNodeWithText("Reading list ·", substring = true).assertExists()
        ui.onNodeWithText("Done in Later").assertExists()
    }

    @Test
    fun interruptedReportHidesStaleTimingAndClarifiesTestSlot() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val built = now()
        val issue = Issue(built + 3600, built, 25, testList = true)
        app.prefs()
            .edit()
            .putLong("measuredBuild", built)
            .putString("buildDetails", "Old timing")
            .putString("localReport", "Scheduled build · Attempt 1\nPosts · Cancelled")
            .apply()
        ui.setContent {
            Settings(app, Sources(), false, false, {}, {}, issue, {}, {}, false, {}, {}, {})
        }
        ui.onNodeWithText("Reading schedule").performClick()
        ui.onNodeWithText("used no additional slot", substring = true).assertExists()
        ui.onNodeWithText("‹ Settings").performClick()
        ui.onNodeWithText("Diagnostics").performScrollTo().performClick()
        ui.onNodeWithText("Old timing").assertDoesNotExist()
        ui.onNodeWithText("Review build report").assertExists()
    }
}
