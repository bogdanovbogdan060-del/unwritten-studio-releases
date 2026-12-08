package studio.unwritten.app

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import studio.unwritten.app.ui.AppLanguage
import studio.unwritten.app.ui.MainActivity
import studio.unwritten.app.ui.theme.ThemeMode
import studio.unwritten.core.character.CharacterKind
import studio.unwritten.core.character.ModelOrigin
import studio.unwritten.core.model.Language
import java.io.File

/**
 * Drives the real installed app through Android's accessibility layer (UiAutomator), like a user: the app runs
 * with its normal dispatchers and lifecycle. Covers: no PIN, wizard, duplicate, voice list scrolling, interface
 * languages and theme, Character Studio, 3D viewer.
 */
@RunWith(AndroidJUnit4::class)
class AppUiTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(inst)
    private val app get() = ApplicationProvider.getApplicationContext<UnwrittenApp>()
    private val graph get() = app.graph
    private val pkg = inst.targetContext.packageName
    private val T = 20_000L

    private fun log(s: String) = android.util.Log.i("UI-TEST", s)
    private fun step(n: String) = log("step: $n")
    /** Screenshot of the real screen for visual review; collected into the device test report. */
    private fun shot(name: String) = runCatching {
        device.waitForIdle(2000); Thread.sleep(500)
        val dir = File(inst.targetContext.getExternalFilesDir(null), "shots").apply { mkdirs() }
        device.takeScreenshot(File(dir, "$name.png"))
    }.onFailure { log("screenshot $name failed: $it") }
    private fun need(sel: BySelector, timeout: Long = T): UiObject2 = device.wait(Until.findObject(sel), timeout) ?: run { dump(); throw AssertionError("not found: $sel") }
    /** Scrollable containers on screen, largest first (the page before small rows of chips). */
    private fun scrollables(): List<android.view.accessibility.AccessibilityNodeInfo> {
        val out = ArrayList<android.view.accessibility.AccessibilityNodeInfo>()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?) { n ?: return; if (n.isScrollable) out += n; for (i in 0 until n.childCount) walk(n.getChild(i)) }
        val roots = runCatching { inst.uiAutomation.windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(inst.uiAutomation.rootInActiveWindow) }
        roots.forEach { walk(it) }
        return out.sortedByDescending { val r = android.graphics.Rect(); it.getBoundsInScreen(r); r.height() }
    }

    /**
     * Brings [sel] on screen. Each scrollable container on screen (tallest first) is scrolled inside its own
     * bounds until [sel] appears or the container's end is reached, down and then back up. Gestures stay inside
     * the container, so the controls under a 3D view scroll without turning the model. Pages longer than any
     * fixed number of swipes are covered. Plain swipes are the fallback.
     */
    private fun reveal(sel: BySelector, swipes: Int = 20): UiObject2 {
        device.wait(Until.findObject(sel), 800)?.let { return it }
        repeat(2) {
            val containers = runCatching { device.findObjects(By.scrollable(true)) }.getOrDefault(emptyList())
                .filter { runCatching { val r = it.visibleBounds; r.height() > r.width() / 4 }.getOrDefault(false) }
                .sortedByDescending { runCatching { it.visibleBounds.height() }.getOrDefault(0) }
            for (cont in containers) for (dir in listOf(androidx.test.uiautomator.Direction.DOWN, androidx.test.uiautomator.Direction.UP)) {
                runCatching { cont.setGestureMarginPercentage(0.15f); cont.scrollUntil(dir, Until.findObject(sel)) }.getOrNull()?.let { return it }
                device.findObject(sel)?.let { return it }
            }
        }
        val w = device.displayWidth; val h = device.displayHeight
        repeat(swipes * 2) {
            device.wait(Until.findObject(sel), 600)?.let { return it }
            device.swipe(w / 2, (h * 0.66).toInt(), w / 2, (h * 0.46).toInt(), 100)
        }
        repeat(swipes * 3) {
            device.wait(Until.findObject(sel), 600)?.let { return it }
            device.swipe(w / 2, (h * 0.40).toInt(), w / 2, (h * 0.60).toInt(), 100)
        }
        return need(sel, 2000)
    }
    /** Taps the control with test tag [id]. */
    private fun tapTag(id: String) = retry { settledClick(reveal(By.res(id))) }
    /** Case-insensitive (also for Cyrillic) exact text, and "contains" for nodes whose texts are merged. */
    private fun exact(t: String) = By.text(java.util.regex.Pattern.compile("(?iu)" + java.util.regex.Pattern.quote(t)))
    private fun contains(t: String) = By.text(java.util.regex.Pattern.compile("(?ius).*" + java.util.regex.Pattern.quote(t) + ".*"))
    /** Scrolls to [sel], retrying until content that loads later (e.g. the voice catalog) appears. */
    private fun revealWait(sel: BySelector, timeout: Long = 30_000): UiObject2 {
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) { runCatching { return reveal(sel) }; Thread.sleep(500) }
        return reveal(sel)
    }
    // Compose exposes a control's label as a child text node; tapping the text taps the control.
    /** Taps once the screen has settled (a tap during a scroll animation only stops the scroll). */
    private fun settledClick(o: UiObject2) { device.waitForIdle(2000); Thread.sleep(400); o.click() }
    private fun tap(text: String) = retry { settledClick(reveal(exact(text))) }
    private fun tapC(text: String) = retry { settledClick(reveal(contains(text))) }
    /** The screen may recompose between finding a node and tapping it; then the node is found again. */
    private fun retry(block: () -> Unit) {
        repeat(3) { try { block(); return } catch (e: androidx.test.uiautomator.StaleObjectException) { Thread.sleep(500) } }
        block()
    }
    /** Bottom navigation item: its label is the last matching text on screen (titles come first). */
    private fun nav(label: String) { need(exact(label)); device.findObjects(exact(label)).maxByOrNull { it.visibleBounds.top }!!.click() }
    private fun dump() = runCatching {
        val out = java.io.ByteArrayOutputStream(); device.dumpWindowHierarchy(out)
        Regex("""text="([^"]+)"[^>]*?clickable="(\w+)"[^>]*?bounds="([^"]+)"""").findAll(out.toString()).map { "${it.groupValues[1]}|${it.groupValues[2]}|${it.groupValues[3]}" }
            .joinToString(" ; ").chunked(3000).forEach { android.util.Log.e("UI-TEST", "hierarchy: $it") }
    }.onFailure { android.util.Log.e("UI-TEST", "hierarchy dump failed: $it") }
    private fun logged(name: String, body: () -> Unit) = try { body() } catch (t: Throwable) {
        android.util.Log.e("UI-TEST", "FAILED $name: $t", t)
        shot("FAILED_" + name.replace(Regex("[^A-Za-z0-9]+"), "_")) // what was on screen, for the report
        throw t
    }

    private fun launch() {
        val i = Intent(inst.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        // Unrelated system apps on the emulator image can crash and leave an "app keeps stopping" dialog
        // over everything; close such dialogs and try again rather than failing on someone else's crash.
        repeat(3) {
            dismissSystemDialogs()
            inst.targetContext.startActivity(i)
            if (device.wait(Until.hasObject(By.pkg(pkg)), T / 2)) return
        }
        dismissSystemDialogs()
        inst.targetContext.startActivity(i)
        assertTrue("app started", device.wait(Until.hasObject(By.pkg(pkg)), T))
    }
    private fun dismissSystemDialogs() {
        runCatching { device.executeShellCommand("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS") }
        listOf("Close app", "Close", "Wait", "OK").forEach { label ->
            device.findObject(By.pkg("android").text(label))?.let { runCatching { it.click() } }
        }
    }

    @Before fun start() {
        graph.settings.appLanguage = AppLanguage.SYSTEM // the emulator runs in English
        launch()
        // First run shows the short introduction; then the channels open. No profile picker, no PIN.
        device.wait(Until.hasObject(By.text("Skip")), 8000)
        device.findObject(By.text("Skip"))?.click()
        need(contains("My channels"))
        assertNull("no PIN anywhere", device.findObject(By.textContains("PIN")))
    }

    /**
     * Run first, straight after installation: a completely empty application database. Every screen of the new
     * character tools opens and works without any channel or character made by the user beforehand.
     */
    @Test fun freshInstallEmptyDatabase() = logged("fresh install") {
        assertTrue("no channels on a fresh install", graph.channels.channels.value.isEmpty())
        assertTrue("no characters on a fresh install", graph.characters.library.list().isEmpty())
        need(contains("No channels yet"))
        shot("fresh_channels_empty")
        nav("Characters")
        assertTrue("characters ask for a channel first", device.wait(Until.hasObject(contains("Create a channel first")), T))
        shot("fresh_characters_no_channel")
        step("first channel and character")
        val ws = workspace("Fresh WS")
        need(contains("No characters yet"))
        tap("New 2D character")
        val field = device.wait(Until.findObject(By.clazz("android.widget.EditText")), T)!!
        field.text = "Fresh Character"
        tap("Save")
        assertTrue("character created", waitFor { graph.characters.library.list().any { it.name == "Fresh Character" && it.ownerChannelId == ws.id } })
        // the studio of a brand-new character: every section renders, including the identity and the rig
        need(contains("Fresh Character"))
        reveal(By.res("rig_section")); reveal(By.res("import_rig"))
        assertTrue("rig naming guide shown for a new character", device.hasObject(By.res("rig_guide")))
        shot("fresh_studio_rig")
        val c = graph.characters.library.list().single()
        assertNull(c.rig); assertNull(c.identity); assertTrue(c.versions.isEmpty())
        device.pressBack()
        step("done")
    }

    @Test fun wizardDuplicateAndVoiceList() = logged("wizard") {
        val name = "Wizard Channel ${System.currentTimeMillis() % 100000}"
        step("wizard")
        tap("Create channel")
        need(contains("Step 1 of 7"))
        // A channel is an internal workspace: the wizard says so and asks for no external account.
        need(By.res("channel_is_workspace"))
        // (the explanation itself mentions YouTube and Google, so only actions and credential fields are checked)
        for (word in listOf("Sign in", "Log in", "Connect", "Google", "YouTube")) assertNull("no external account action ($word)", device.findObject(By.clickable(true).textContains(word)))
        need(By.clazz("android.widget.EditText")).text = name
        for (i in 2..7) { tap("Next"); need(contains("Step $i of 7")) }
        assertNull("no YouTube action in the wizard", device.findObject(By.clickable(true).textContains("YouTube")))
        retry { settledClick(reveal(By.res("wizard_create"))) } // the screen title says "Create channel" too
        step("workspace")
        need(exact("Create new video"))
        val created = graph.channels.channels.value.first { it.name == name }
        assertEquals(created.id, graph.channels.active.value?.id)

        step("duplicate")
        nav("Channels")
        need(contains("My channels"))
        // the actions button of this channel's card (other channels, e.g. from the fresh-install test, come first)
        retry {
            val title = reveal(contains(name)).visibleBounds
            device.findObjects(By.desc("Channel actions")).minByOrNull { kotlin.math.abs(it.visibleBounds.centerY() - title.centerY()) }!!.click()
        }
        tapC("Duplicate channel")
        need(contains("$name (copy)"))
        tap("Duplicate")
        assertTrue("duplicate created", waitFor { graph.channels.channels.value.any { it.name == "$name (copy)" } })

        step("voice list")
        nav("More")
        tap("Voice Settings")
        revealWait(contains("Speech speed"))
        // Kokoro (54 voices) is installed by the test setup. The selected voice is shown by name with a short description.
        revealWait(contains("Male voice · American English"))
        tapC("Michael")
        need(By.res("voice_list"))
        // The 54 voices do not fit on screen: the list must scroll to the 51st voice.
        // A tap that lands while the list is still scrolling only stops the scroll: tap again until the choice
        // registers, which shows the bar with unsaved changes (it holds the save button on every screen size).
        var picked = false
        repeat(3) {
            if (!picked) {
                retry { settledClick(reveal(contains("Yunyang"), swipes = 60)) }
                picked = device.wait(Until.hasObject(exact("Save settings")), 5000)
            }
        }
        step("picked")
        tap("Save settings")
        assertTrue("voice saved (now ${graph.channels.active.value?.name}: ${graph.channels.active.value?.voice?.forLanguage(Language.EN)})",
            waitFor { graph.channels.active.value?.voice?.forLanguage(Language.EN)?.voiceId == "kokoro:zm_yunyang" })
        step("done")
    }

    @Test fun appLanguageAndThemeAreIndependentOfChannels() = logged("language") {
        val ch = runBlocking { graph.channels.create("Language Test", "") }
        runBlocking { graph.channels.update(ch.id) { it.copy(language = Language.DE) } }
        fun openSettings(more: String, settings: String) { nav(more); tap(settings) }
        // The bottom navigation is always on screen: its labels show the interface language.
        fun choose(option: String, apply: String, navChannels: String, lang: AppLanguage) {
            tapC(option)
            tap(apply)
            need(exact(navChannels))
            assertEquals(lang, graph.settings.appLanguage)
        }
        step("spanish")
        openSettings("More", "Settings")
        choose("Español", "Apply", "Canales", AppLanguage.ES)
        step("german"); choose("Deutsch", "Aplicar", "Kanäle", AppLanguage.DE)
        step("bulgarian"); choose("Български", "Anwenden", "Канали", AppLanguage.BG)
        step("restart")
        device.pressHome(); launch()
        need(contains("Моите канали"))
        step("english")
        openSettings("Още", "Настройки")
        choose("English", "Приложи", "Channels", AppLanguage.EN)
        assertEquals(Language.DE, graph.channels.channels.value.first { it.id == ch.id }.language)

        step("theme")
        // reopen Settings so the page starts at the top (Appearance is the first section)
        nav("Channels"); openSettings("More", "Settings")
        tap("Light theme"); assertTrue(waitFor { graph.settings.themeMode.value == ThemeMode.LIGHT })
        tap("Dark theme"); assertTrue(waitFor { graph.settings.themeMode.value == ThemeMode.DARK })
        tap("Follow system"); assertTrue(waitFor { graph.settings.themeMode.value == ThemeMode.SYSTEM })
        step("done")
    }

    /** Creates a channel and makes it the active workspace, as the switcher at the top does. */
    private fun workspace(name: String) = runBlocking { graph.channels.create(name, "").also { graph.channels.setActive(it.id) } }

    @Test fun characterStudioAnd3dViewer() = logged("characters") {
        val ws = workspace("Characters WS ${System.currentTimeMillis() % 100000}")
        step("create 2D")
        nav("Characters")
        need(contains("Characters of “${ws.name}”"))
        tap("New 2D character")
        need(By.clazz("android.widget.EditText")).text = "UI Hero"
        tap("Save")
        // The studio opened for the new character (drafts, approval and versions are covered by CharacterDeviceTest)
        need(contains("UI Hero"))
        revealWait(contains("Reference images"))
        val hero = graph.characters.items.value.first { it.name == "UI Hero" }
        assertTrue("new character has no drafts and is not approved", hero.drafts.isEmpty() && hero.activeVersion == null)
        assertEquals("a new character belongs to the active channel", ws.id, hero.ownerChannelId)

        step("3D viewer")
        val c = runBlocking { graph.characters.create("UI Model", CharacterKind.THREE_D, ws.id) }
        val f = File(inst.targetContext.cacheDir, "ui_model.glb").apply { writeBytes(CharacterDeviceTest.minimalGlb()) }
        runBlocking { graph.characters.importModel(c.id, Uri.fromFile(f)) }
        device.pressBack()
        nav("Characters")
        tapC("UI Model")
        // Opening the viewer: activated through its accessibility node (looking it up by text can miss it while
        // the screen's accessibility tree is being rebuilt), retried until the viewer is on screen.
        assertTrue("3D viewer opened", tapUntil("open_3d_viewer") { viewerShown() })
        Thread.sleep(3000) // let Filament render frames
        assertTrue("snapshot stored", tapUntil("use_this_view") { graph.characters.library.require(c.id).references.isNotEmpty() })
        val ref = graph.characters.library.require(c.id).references.single()
        log("3D snapshot ${ref.width}x${ref.height} alpha=${ref.hasAlpha}")
        assertTrue("viewer keeps most of the screen (${ref.width}x${ref.height})", ref.height >= 120)
        // Leave the viewer like a user while the app keeps running
        device.pressBack(); revealWait(contains("3D model")); Thread.sleep(1000); device.pressBack()
        need(contains("Characters of “${ws.name}”"))
        step("done")
    }

    /** Locking an approved character's identity from Character Studio, then checking its files. */
    @Test fun identityLockInStudio() = logged("identity") {
        val ws = workspace("Identity WS ${System.currentTimeMillis() % 100000}")
        val c = runBlocking {
            val c = graph.characters.create("UI Identity", CharacterKind.TWO_D, ws.id)
            val f = File(inst.targetContext.cacheDir, "ui_identity.png")
            val b = android.graphics.Bitmap.createBitmap(300, 450, android.graphics.Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(b).apply { drawColor(android.graphics.Color.WHITE); drawRect(90f, 150f, 210f, 420f, android.graphics.Paint().apply { color = android.graphics.Color.rgb(26, 26, 26) }) }
            f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            graph.characters.addReference(c.id, Uri.fromFile(f), studio.unwritten.core.channels.ReferenceView.PRIMARY)
            val d = graph.characters.generateDraft(c.id, studio.unwritten.core.character.DraftRecipe()).drafts.single()
            graph.characters.approve(c.id, d.id)
        }
        step("lock")
        nav("Characters")
        tapC("UI Identity")
        assertTrue("lock dialog shown", tapUntil("lock_identity") { device.hasObject(exact("Lock")) })
        tap("Lock")
        assertTrue("identity locked", waitFor { graph.characters.library.require(c.id).lockedVersion == 1 })
        reveal(By.res("identity_status"))
        step("verify")
        // the result appears below the button, which can be at the bottom edge of the screen: scroll to it
        assertTrue("files checked", tapUntil("verify_identity") { runCatching { reveal(By.res("identity_verify_result"), swipes = 3) }; device.hasObject(contains("identity files are unchanged")) })
        assertEquals("the version in use is unchanged", 1, graph.characters.library.require(c.id).activeVersion)
        shot("studio_identity_locked")
        step("draft quality")
        val q = reveal(By.res("image_quality"))
        assertTrue("draft made from the original: ${q.text}", q.text.contains("from the original"))
        shot("studio_draft_quality")
        reveal(By.res("export_package")); shot("studio_export_package")
        device.pressBack()
        step("done")
    }

    /** Phase D: approving a new draft of a locked identity goes through the review (checklist, palette, side by side). */
    @Test fun identityReviewBeforeApproval() = logged("identity review") {
        val ws = workspace("Review ID WS ${System.currentTimeMillis() % 100000}")
        val c = runBlocking {
            val c = graph.characters.create("UI Reviewed", CharacterKind.TWO_D, ws.id)
            val f = File(inst.targetContext.cacheDir, "ui_review.png")
            val b = android.graphics.Bitmap.createBitmap(300, 450, android.graphics.Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(b).apply { drawColor(android.graphics.Color.WHITE); drawRect(90f, 150f, 210f, 420f, android.graphics.Paint().apply { color = android.graphics.Color.rgb(212, 175, 55) }) }
            f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            graph.characters.addReference(c.id, Uri.fromFile(f), studio.unwritten.core.channels.ReferenceView.PRIMARY)
            graph.characters.approve(c.id, graph.characters.generateDraft(c.id, studio.unwritten.core.character.DraftRecipe()).drafts.single().id)
            graph.characters.lockIdentity(c.id)
            graph.characters.setPalette(c.id, listOf(studio.unwritten.core.character.PaletteColor("Gold", 0xD4AF37)))
            graph.characters.setChecklist(c.id, listOf("Gold body", "White background removed"))
            graph.characters.generateDraft(c.id, studio.unwritten.core.character.DraftRecipe(studio.unwritten.core.character.DraftStyle.STICKER))
        }
        nav("Characters")
        tapC("UI Reviewed")
        step("open review")
        // the newest draft is listed first; its Approve button opens the review
        retry { settledClick(reveal(exact("Approve"))) }
        need(By.res("identity_review"))
        assertFalse("approve disabled until the checklist is confirmed", device.findObject(By.res("review_approve")).isEnabled)
        val match = need(By.res("palette_match")).text
        assertTrue("palette checked: $match", match.contains("Gold") && match.contains("exact"))
        shot("review_dialog")
        device.findObject(By.res("review_check_0")).click(); device.findObject(By.res("review_check_1")).click()
        assertTrue("approve enabled", waitFor { device.findObject(By.res("review_approve"))?.isEnabled == true })
        device.findObject(By.res("review_approve")).click()
        assertTrue("approved with the review", waitFor { graph.characters.library.require(c.id).versions.size == 2 })
        val v = graph.characters.library.require(c.id).versions.last()
        assertEquals(listOf(true, true), v.review!!.checklist.map { it.confirmed })
        assertEquals(1, graph.characters.library.require(c.id).activeVersion)
        device.pressBack()
        need(contains("Characters of “${ws.name}”"))
        shot("library_badges")
        step("done")
    }

    /** Phase E: the cut-out rig section: import result, validation, live pose preview, and use in videos (confirmed). */
    @Test fun rigSectionInStudio() = logged("rig section") {
        val ws = workspace("Rig WS ${System.currentTimeMillis() % 100000}")
        val c = runBlocking {
            val c = graph.characters.create("UI Rigged", CharacterKind.TWO_D, ws.id)
            val f = File(inst.targetContext.cacheDir, "ui_rig_flat.png").apply { writeBytes(RigFixture.flat()) }
            graph.characters.addReference(c.id, Uri.fromFile(f), studio.unwritten.core.channels.ReferenceView.PRIMARY)
            graph.characters.approve(c.id, graph.characters.generateDraft(c.id, studio.unwritten.core.character.DraftRecipe(studio.unwritten.core.character.DraftStyle.CUTOUT)).drafts.single().id)
            graph.characters.lockIdentity(c.id)
            val ora = File(inst.targetContext.cacheDir, "ui_rig.ora").apply { writeBytes(RigFixture.ora()) }
            graph.characters.importRig(c.id, Uri.fromFile(ora), replaceConfirmed = false)
        }
        nav("Characters")
        tapC("UI Rigged")
        step("rig summary")
        val summary = reveal(By.res("rig_summary")).text
        assertTrue("summary: $summary", summary.contains("12 parts") && summary.contains("600 × 900"))
        assertTrue("silhouette match shown", device.hasObject(contains("Silhouette match")))
        assertFalse("no warnings for a matching rig", device.hasObject(By.res("rig_warning")))
        step("preview")
        val preview = reveal(By.res("rig_preview"))
        shot("rig_section_standing")
        tap("Pointing")
        Thread.sleep(1500)
        shot("rig_section_pointing")
        assertTrue("preview on screen", preview.visibleBounds.height() > 100)
        step("use in videos")
        assertFalse(graph.characters.library.require(c.id).rig!!.useInVideos)
        retry { settledClick(reveal(By.res("rig_in_videos"))) }
        need(exact("Use in videos")).click()
        assertTrue("used in videos after confirmation", waitFor { graph.characters.library.require(c.id).rig!!.useInVideos })
        assertTrue("identity unchanged", graph.characters.library.verifyIdentity(c.id).ok)
        reveal(By.res("export_rig_ora")); shot("rig_section_exports")
        device.pressBack()
        step("done")
    }

    /**
     * Colour check of the real viewer: a flat colour card (known sRGB swatches in a mipmapped PNG) is rendered by
     * Filament and read back through "Use this view". Unlit swatches must come back as authored, and a lit (PBR)
     * card must be lit, not black.
     */
    @Test fun viewerShowsTrueColours() = logged("3d colours") {
        val ws = workspace("Colour WS ${System.currentTimeMillis() % 100000}")
        val c = runBlocking { graph.characters.create("UI Colour Card", CharacterKind.THREE_D, ws.id) }
        val swatches = listOf(0xFF1A1A1A.toInt(), 0xFFD4AF37.toInt(), 0xFF808080.toInt(), 0xFFC8C8C8.toInt()) // suit black, gold, mid grey, pale
        fun snapshotOf(glb: ByteArray, name: String): android.graphics.Bitmap {
            val f = File(inst.targetContext.cacheDir, "$name.glb").apply { writeBytes(glb) }
            runBlocking { graph.characters.importModel(c.id, Uri.fromFile(f)) }
            val before = graph.characters.library.require(c.id).references.size
            nav("Characters")
            tapC("UI Colour Card")
            assertTrue("3D viewer opened", tapUntil("open_3d_viewer") { viewerShown() })
            Thread.sleep(3000) // let Filament render frames
            assertTrue("snapshot stored", tapUntil("use_this_view") { graph.characters.library.require(c.id).references.size > before })
            val ch = graph.characters.library.require(c.id)
            val ref = ch.references.last()
            device.pressBack(); revealWait(contains("3D model")); device.pressBack()
            return android.graphics.BitmapFactory.decodeFile(graph.characters.file(ch, ref.originalFile).path) ?: error("snapshot does not decode")
        }
        fun opaque(b: android.graphics.Bitmap): IntArray {
            val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
            return px.filter { (it ushr 24) > 250 }.toIntArray().also { assertTrue("the model covers the view (${it.size} of ${px.size} pixels)", it.size > px.size / 100) }
        }
        fun near(a: Int, b: Int) = (0..2).all { s -> kotlin.math.abs(((a shr (s * 8)) and 255) - ((b shr (s * 8)) and 255)) <= 12 }
        fun hex(v: Int) = "#%06X".format(v and 0xFFFFFF)

        step("unlit card")
        val unlit = opaque(snapshotOf(ColourCard.glb(swatches, lit = false), "colour_card"))
        for (w in swatches) {
            val share = unlit.count { near(it, w) }.toDouble() / unlit.size
            log("3D colour ${hex(w)}: ${"%.1f".format(share * 100)} % of the card; most common nearby ${hex(unlit.filter { p -> (0..2).all { s -> kotlin.math.abs(((p shr (s * 8)) and 255) - ((w shr (s * 8)) and 255)) <= 48 } }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0)}")
            assertTrue("swatch ${hex(w)} is shown as authored (${"%.1f".format(share * 100)} % of the card within ±12)", share > 0.15)
        }

        step("lit card")
        val lit = opaque(snapshotOf(ColourCard.glb(List(4) { 0xFFA0A0A0.toInt() }, lit = true), "colour_card_lit"))
        val median = lit.map { maxOf((it shr 16) and 255, (it shr 8) and 255, it and 255) }.sorted()[lit.size / 2]
        log("3D lit card median brightness $median")
        assertTrue("a lit model is lit, not black (median $median)", median in 50..250)
        step("done")
    }

    /**
     * Phase C review tools on the real renderer: Front and Back show the two sides of a red/blue card, an animation
     * plays (the card's size changes over time), and the model report is shown.
     */
    @Test fun viewerReviewTools() = logged("3d review") {
        val ws = workspace("Review WS ${System.currentTimeMillis() % 100000}")
        val c = runBlocking {
            val c = graph.characters.create("UI Review Card", CharacterKind.THREE_D, ws.id)
            val f = File(inst.targetContext.cacheDir, "review_card.glb").apply { writeBytes(ReviewCard.glb()) }
            graph.characters.importModel(c.id, Uri.fromFile(f))
        }
        nav("Characters")
        tapC("UI Review Card")
        reveal(By.res("model_report")); shot("studio_model_report")
        assertTrue("3D viewer opened", tapUntil("open_3d_viewer") { viewerShown() })
        Thread.sleep(3000)
        fun snap(): IntArray {
            val before = graph.characters.library.require(c.id).references.size
            assertTrue("snapshot stored", tapUntil("use_this_view") { graph.characters.library.require(c.id).references.size > before })
            val ch = graph.characters.library.require(c.id)
            val b = android.graphics.BitmapFactory.decodeFile(graph.characters.file(ch, ch.references.last().originalFile).path) ?: error("snapshot does not decode")
            return IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        }
        fun red(px: IntArray) = px.count { (it ushr 24) > 250 && (it shr 16 and 255) > 180 && (it and 255) < 80 }
        fun blue(px: IntArray) = px.count { (it ushr 24) > 250 && (it and 255) > 180 && (it shr 16 and 255) < 80 }
        step("front")
        val front = snap(); log("review front: red ${red(front)} blue ${blue(front)}")
        assertTrue("front shows the red side", red(front) > 1000 && blue(front) < red(front) / 20)
        step("back")
        tapTag("camera_BACK"); Thread.sleep(1500)
        val back = snap(); log("review back: red ${red(back)} blue ${blue(back)}")
        assertTrue("back view shows the blue side", blue(back) > 1000 && red(back) < blue(back) / 20)
        shot("viewer_back")
        tapTag("camera_FRONT"); Thread.sleep(1000)
        step("animation")
        tapUntil("animation_0") { device.hasObject(contains("❚❚")) }
        val areas = (1..4).map { Thread.sleep(450); red(snap()) }
        log("review animation red areas $areas")
        assertTrue("the animation changes the card over time: $areas", areas.max() > areas.min() * 1.3)
        reveal(By.res("model_report")); shot("viewer_report")
        device.pressBack(); revealWait(contains("3D model")); device.pressBack()
        step("done")
    }

    @Test fun characterThreeDWorkflows() = logged("3d workflows") {
        val ws = workspace("3D WS ${System.currentTimeMillis() % 100000}")
        step("library offers both 3D paths")
        nav("Characters")
        need(contains("Characters of “${ws.name}”"))
        need(exact("Import 3D model"))
        tap("3D from images")
        need(By.clazz("android.widget.EditText")).text = "UI Turnaround"
        tap("Save")
        need(contains("UI Turnaround"))
        reveal(By.res("section_3d_from_images"))
        val c = graph.characters.items.value.first { it.name == "UI Turnaround" }
        step("sheet")
        // The system photo picker cannot be driven reliably by UiAutomator: the sheet goes in through the same repository call the picker result uses.
        val sheet = File(inst.targetContext.cacheDir, "ui_sheet.png")
        run {
            val b = android.graphics.Bitmap.createBitmap(660, 420, android.graphics.Bitmap.Config.ARGB_8888)
            val cv = android.graphics.Canvas(b); cv.drawColor(android.graphics.Color.WHITE)
            val p = android.graphics.Paint().apply { color = android.graphics.Color.rgb(48, 96, 192) }
            for ((cx, half) in listOf(110f to 50f, 330f to 22f, 550f to 50f)) { cv.drawCircle(cx, 60f, 32f, p); cv.drawRect(cx - half, 90f, cx + half, 400f, p) }
            sheet.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        runBlocking { graph.characters.addModelSheet(c.id, Uri.fromFile(sheet)) }
        assertEquals("sheet split into front, side and back", setOf("FRONT", "SIDE", "BACK"),
            graph.characters.library.require(c.id).modelInputs.map { it.view.name }.toSet())
        step("generate")
        // This long screen keeps redrawing while images load, so a found node can be stale by the time it is
        // tapped: every tap below looks the target up again and taps its position, until the result is seen.
        fun drafts() = graph.characters.library.require(c.id).modelDrafts.isNotEmpty()
        val generated = tapUntil("generate_3d", wait = 30_000) { drafts() }
        if (!generated) android.util.Log.e("UI-TEST", "no draft; screen text: " + device.findObjects(By.textContains("")).joinToString(" | ") { it.text ?: "" })
        assertTrue("draft generated", generated)
        assertNull("not used automatically", graph.characters.library.require(c.id).model)
        step("preview draft")
        assertTrue("viewer opened", tapUntil("preview_model_draft") { viewerShown() })
        Thread.sleep(2500) // let Filament render the generated mesh
        assertTrue("confirmation shown", tapUntil("use_model_draft") { device.hasObject(contains("Use this 3D model?")) })
        // the dialog's confirm button is the lowest "Use this model" on screen
        for (i in 1..6) {
            if (graph.characters.library.require(c.id).model != null) break
            runCatching { device.findObjects(exact("Use this model")).maxByOrNull { it.visibleBounds.top }!!.visibleBounds }.getOrNull()
                ?.let { r -> device.click(r.centerX(), r.centerY()) }
            waitFor(5000) { graph.characters.library.require(c.id).model != null }
        }
        assertTrue("generated model approved", waitFor { graph.characters.library.require(c.id).model?.origin == ModelOrigin.GENERATED })
        // the studio's "Current 3D model" card shows where the model came from
        var shown = false
        repeat(5) { if (!shown) shown = runCatching { reveal(By.res("current_model_origin")).findObject(contains("Generated from images")) != null }.getOrDefault(false) }
        assertTrue("current model shown as generated from images", shown)
        step("done")
    }

    /**
     * Channels are separate workspaces: switching the active channel at the top changes the projects and
     * characters shown, another channel's project or character cannot be opened, and the choice survives a restart.
     */
    @Test fun channelWorkspacesAreSeparate() = logged("workspaces") {
        val tag = System.currentTimeMillis() % 100000
        val a = runBlocking { graph.channels.create("Alpha $tag", "") }
        val b = runBlocking { graph.channels.create("Beta $tag", "") }
        val ca = runBlocking { graph.characters.create("Alpha Hero $tag", CharacterKind.TWO_D, a.id) }
        val cb = runBlocking { graph.characters.create("Beta Hero $tag", CharacterKind.TWO_D, b.id) }
        // A project of channel A (made without starting a render; production is covered by the device tests)
        val pa = studio.unwritten.core.channels.ProjectFactory.create(graph.store, graph.channels.store, a.id, "Alpha topic $tag",
            graph.settings.activeUser.value ?: "owner", Language.EN, library = graph.characters.library)
        assertEquals(a.id, graph.store.loadProject(pa.id)!!.settings.channelId)

        fun switchTo(name: String, id: String) {
            retry { settledClick(need(By.res("active_channel_bar"))); settledClick(need(exact(name), 5000)) }
            assertTrue("active channel is $name", waitFor { graph.channels.active.value?.id == id })
        }
        step("alpha")
        nav("Projects"); switchTo(a.name, a.id)
        need(contains("Alpha topic $tag"))
        nav("Characters"); need(contains("Characters of “${a.name}”"))
        need(contains(ca.name)); assertNull("beta character hidden in alpha", device.findObject(contains(cb.name)))

        step("beta")
        switchTo(b.name, b.id)
        need(contains("Characters of “${b.name}”"))
        need(contains(cb.name)); assertNull("alpha character hidden in beta", device.findObject(contains(ca.name)))
        nav("Projects")
        assertFalse("alpha project hidden in beta", device.wait(Until.hasObject(contains("Alpha topic $tag")), 3000))

        step("new video goes to the active channel")
        nav("Create")
        need(contains("This video is for “${b.name}”"))

        step("persistence")
        device.pressHome(); launch()
        assertTrue(waitFor { graph.channels.active.value?.id == b.id })
        need(contains(b.name))
        step("done")
    }

    /**
     * True when the 3D viewer is on screen: its Filament TextureView (the only one in the app) is attached and shown
     * in the resumed activity. Read from the app's own view hierarchy, which does not depend on the accessibility
     * tree (on the emulator that tree intermittently reports missing children, so a lookup there can miss the viewer).
     */
    private fun viewerShown(): Boolean {
        var found = false
        inst.runOnMainSync {
            fun walk(v: android.view.View) {
                if (v is android.view.TextureView && v.isShown && v.width > 0 && v.height > 0) found = true
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).forEach { walk(it.window.decorView) }
        }
        return found
    }

    /** The accessibility node with test tag [id] (what TalkBack would activate), searched in every window. */
    private fun nodeById(id: String): android.view.accessibility.AccessibilityNodeInfo? {
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
            n ?: return null
            if (n.viewIdResourceName == id) return n
            for (i in 0 until n.childCount) walk(n.getChild(i))?.let { return it }
            return null
        }
        val roots = runCatching { inst.uiAutomation.windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(inst.uiAutomation.rootInActiveWindow) }
        for (r in roots) walk(r)?.let { return it }
        return null
    }

    /**
     * Activates the control tagged [id] until [done]. The control is brought on screen and activated with the
     * accessibility click action, which does not depend on where it is drawn (a long screen that keeps redrawing
     * made position taps land on stale or covered places); a position tap is the fallback.
     */
    private fun tapUntil(id: String, tries: Int = 6, wait: Long = 8_000, done: () -> Boolean): Boolean {
        repeat(tries) { attempt ->
            if (done()) return true
            runCatching { reveal(By.res(id)) }
            device.waitForIdle(2000)
            val n = nodeById(id)?.also { it.refresh() } // read the control's current state, not a cached copy
            val clickable = n?.let { if (it.isClickable) it else generateSequence(it) { p -> p.parent }.firstOrNull { p -> p.isClickable } }
            val acted = clickable?.isEnabled == true && clickable.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            val bounds = android.graphics.Rect().also { r -> n?.getBoundsInScreen(r) }
            android.util.Log.i("UI-TEST", "tap $id try ${attempt + 1}: node=${n != null} visible=${n?.isVisibleToUser} bounds=$bounds enabled=${clickable?.isEnabled} action=$acted studioBusy=${nodeById("studio_busy") != null}")
            if (!acted) runCatching { device.findObject(By.res(id))!!.visibleBounds }.getOrNull()?.takeIf { !it.isEmpty }?.let { r -> device.click(r.centerX(), r.centerY()) }
            if (n == null) logTree("no node $id")
            if (waitFor(wait) { done() }) return true
        }
        return done()
    }

    /** Logs every tagged or labelled node of the accessibility tree with its bounds (diagnostics). */
    private fun logTree(why: String) = runCatching {
        val out = StringBuilder()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
            n ?: return
            val r = android.graphics.Rect().also { n.getBoundsInScreen(it) }
            val label = listOfNotNull(n.viewIdResourceName?.let { "#$it" }, n.text?.toString()?.take(40), if (n.isScrollable) "[scrollable]" else null).joinToString(" ")
            if (label.isNotEmpty()) out.append("$label $r; ")
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        inst.uiAutomation.rootInActiveWindow?.let { walk(it, 0) }
        out.toString().chunked(3000).forEach { android.util.Log.i("UI-TEST", "tap tree ($why): $it") }
    }

    private fun waitFor(timeout: Long = 15_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(200) }
        return cond()
    }
}
