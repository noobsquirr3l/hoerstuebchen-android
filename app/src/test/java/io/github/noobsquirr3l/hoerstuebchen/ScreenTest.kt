package io.github.noobsquirr3l.hoerstuebchen

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/** Bedient die echte Oberfläche ohne Handy; die Antworten der ARD sind nachgestellt. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "de-w393dp-h851dp-xhdpi")
class ScreenTest {
    private val realFetch = Ard.fetch
    private var online = true

    private fun show(number: Int) = JSONObject().put("id", "$number").put("title", "Krimi am Abend $number")
        .put("numberOfElements", 3)

    private fun answer(address: String): ByteArray {
        if (!online) throw IOException("offline")
        val data = JSONObject()
        when {
            address == "https://www.ardsounds.de/" -> {
                val teasers = JSONArray((1..9).map { JSONObject("""{"target":{"pageId":"urn:ard:show:$it"}}""") })
                val widgets = JSONArray().put(JSONObject().put("widgetType", "stageTeaserWidget").put("teasers", teasers))
                val page = JSONObject().put("props", JSONObject().put("pageProps",
                    JSONObject().put("initialData", JSONObject().put("widgets", widgets))))
                return "<script id=\"__NEXT_DATA__\" type=\"application/json\">$page</script>".toByteArray()
            }
            "search/programsets" in address -> data.put("search", JSONObject().put("programSets",
                JSONObject().put("nodes", if ("leer" in address) JSONArray() else JSONArray().put(show(42)))))
            "programsets/" in address -> {
                val number = Regex("""programsets/(?:urn%3Aard%3Ashow%3A|urn:ard:show:)?(\d+)""").find(address)!!.groupValues[1].toInt()
                val audio = JSONArray().put(JSONObject().put("url", "https://example.invalid/ton.mp3"))
                val nodes = JSONArray((1..3).map {
                    JSONObject().put("id", "$number-$it").put("title", "Der Fall ($it/3)").put("duration", 1800)
                        .put("publicationStartDateAndTime", "2026-12-0${it}T10:00:00").put("audios", audio)
                }).put(JSONObject().put("id", "stumm").put("title", "Ohne Ton"))
                data.put("programSet", show(number).put("items", JSONObject().put("nodes", nodes)))
            }
            else -> throw IOException("kein Bild")
        }
        return JSONObject().put("data", data).toString().toByteArray()
    }

    @Before fun fakeNetwork() {
        Ard.fetch = ::answer
        // Den Abspieldienst gibt es hier nicht; geprüft wird nur die Oberfläche.
        shadowOf(RuntimeEnvironment.getApplication()).declareActionUnbindable("androidx.media3.session.MediaSessionService")
    }
    @After fun realNetwork() {
        Ard.fetch = realFetch
        Downloads.close()
    }

    private fun start() = Robolectric.buildActivity(MainActivity::class.java).setup().get().also { settle(it) }

    private fun settle(activity: MainActivity) = repeat(40) {
        Thread.sleep(15)
        shadowOf(Looper.getMainLooper()).idle()
    }.also { activity.hashCode() }

    private fun MainActivity.rows(): List<String> {
        val list = findViewById<ListView>(R.id.list)
        return (0 until list.adapter.count).map {
            val row = list.adapter.getView(it, null, list)
            // Enthält eine Zeile etwas Fokussierbares, ignoriert die ListView auf dem Handy jedes Antippen.
            assertFalse("Zeile $it lässt sich nicht antippen", row.hasFocusable())
            row.findViewById<TextView>(R.id.title).text.toString()
        }
    }
    private fun MainActivity.text(id: Int) = findViewById<TextView>(id).text.toString()
    private fun MainActivity.press(id: Int) { findViewById<View>(id).performClick(); settle(this) }
    private fun MainActivity.tap(row: Int) {
        val list = findViewById<ListView>(R.id.list)
        list.performItemClick(list.adapter.getView(row, null, list), row, row.toLong())
        settle(this)
    }
    private fun MainActivity.picture(name: String) {
        val page = window.decorView
        val picture = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(picture))
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Wählt im offenen Menü den Eintrag, der so beginnt. */
    private fun MainActivity.choose(start: String) {
        val menu = shadowOf(ShadowAlertDialog.getLatestDialog() as AlertDialog)
        val index = menu.items.indexOfFirst { it.startsWith(start) }
        assertTrue("$start fehlt in ${menu.items.toList()}", index >= 0)
        menu.clickOnItem(index)
        settle(this)
    }
    private fun MainActivity.answer(name: String? = null) {
        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        if (name != null) find(dialog.window!!.decorView)!!.setText(name)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        settle(this)
    }
    private fun MainActivity.waitForWifi() {
        (ShadowAlertDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        settle(this)
    }
    private fun find(view: View): EditText? = view as? EditText
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
    private fun MainActivity.episodeMenu(row: Int) {
        val list = findViewById<ListView>(R.id.list)
        list.adapter.getView(row, null, list).findViewById<View>(R.id.episode_more).performClick()
        settle(this)
    }

    @Test fun recommendationsEpisodesAndFavourite() {
        val app = start()
        assertEquals(listOf("Empfehlungen", "Krimi am Abend 1"), app.rows().take(2))
        app.picture("start")
        app.tap(1)
        assertEquals(listOf("Der Fall (1/3)", "Der Fall (2/3)", "Der Fall (3/3)"), app.rows())
        app.press(R.id.favourite)
        assertEquals("Kein Favorit mehr", app.text(R.id.favourite))
        app.picture("folgen")
        app.onBackPressedDispatcher.onBackPressed()
        settle(app)
        app.press(R.id.favourites)
        assertEquals(listOf("Krimi am Abend 1"), app.rows())
        app.picture("favoriten")
        app.tap(0)
        app.press(R.id.favourite)
        app.press(R.id.back)
        assertEquals(emptyList<String>(), app.rows())
        assertTrue(app.text(R.id.message).startsWith("Noch keine Favoriten"))
        app.onBackPressedDispatcher.onBackPressed()
        settle(app)
        assertEquals("Empfehlungen", app.rows().first())
    }

    @Test fun favouritesFromVersion1AreKept() {
        RuntimeEnvironment.getApplication().getSharedPreferences("podcasts", 0).edit()
            .putString("bookmarks", """[{"id":"5","title":"Alt","count":3,"image":""}]""").commit()
        val app = start()
        app.press(R.id.favourites)
        assertEquals(listOf("Alt"), app.rows())
    }

    @Test fun playlist() {
        val app = start()
        app.tap(1)
        for ((row, first) in listOf(2 to true, 0 to false, 0 to false)) {       // das dritte Mal steht sie schon drin
            app.episodeMenu(row)
            app.choose("Zu Playlist")
            if (first) {
                app.choose("＋")
                app.answer("Zum Einschlafen")
            } else app.choose("Zum Einschlafen")
        }
        app.press(R.id.back)
        app.press(R.id.playlists)
        assertEquals(listOf("Heruntergeladene Folgen", "Zum Einschlafen", "＋  Neue Playlist"), app.rows())
        app.picture("playlists")
        app.tap(1)
        assertEquals(listOf("Der Fall (3/3)", "Der Fall (1/3)"), app.rows())
        app.episodeMenu(1)
        app.choose("Nach oben")
        assertEquals(listOf("Der Fall (1/3)", "Der Fall (3/3)"), app.rows())
        app.episodeMenu(0)
        app.choose("Aus dieser Playlist")
        assertEquals(listOf("Der Fall (3/3)"), app.rows())
        app.press(R.id.more)
        app.choose("Umbenennen")
        app.answer("Krimis")
        assertEquals("Krimis", app.text(R.id.show_title))
        app.press(R.id.more)
        app.choose("Playlist löschen")
        app.answer()
        assertEquals(listOf("Heruntergeladene Folgen", "＋  Neue Playlist"), app.rows())
    }

    @Test fun downloadsWaitForWifiAndCanBeStopped() {
        val app = start()
        app.tap(1)
        app.episodeMenu(1)
        app.choose("Herunterladen")
        assertFalse("Vor der Antwort darf nichts laden", Downloads.isKnown("1-2"))
        app.waitForWifi()
        assertTrue(Downloads.isWaitingForWifi(app, "1-2"))
        assertEquals("Wartet auf WLAN", Downloads.describe(app, "1-2"))
        app.press(R.id.more)
        app.choose("Alle herunterladen")
        app.answer()
        app.waitForWifi()
        assertEquals(3, Downloads.episodes(app).size)
        app.press(R.id.back)
        app.press(R.id.playlists)
        app.tap(0)
        assertEquals(listOf("Der Fall (1/3)", "Der Fall (2/3)", "Der Fall (3/3)"), app.rows())
        app.press(R.id.more)
        app.choose("Laden anhalten")
        settle(app)
        assertEquals(0, Downloads.episodes(app).size)
    }

    @Test fun waitingDownloadCanUseMobileNetworkUntilAllIsDone() {
        val app = start()
        app.tap(1)
        app.episodeMenu(1)
        app.choose("Herunterladen")
        app.waitForWifi()
        app.episodeMenu(1)
        app.choose("Nicht auf WLAN warten")
        val question = shadowOf(ShadowAlertDialog.getLatestDialog() as AlertDialog)
        assertEquals("Über Handynetz / LTE herunterladen?", question.title)
        assertTrue("${question.message}", "1 Folge, etwa 30 MB" in question.message)
        app.answer()
        assertFalse(Downloads.isWaitingForWifi(app, "1-2"))
        assertEquals(0, Downloads.manager(app).requirements.requirements)
        Downloads.close()       // wie nach einem Neustart der App
        assertEquals(0, Downloads.manager(app).requirements.requirements)
        Downloads.remove(app, listOf("1-2"))
        settle(app)
        assertFalse("Die Erlaubnis muss enden, wenn nichts mehr offen ist", Store(app).anyNetwork)
        assertTrue(Downloads.manager(app).requirements.isUnmeteredNetworkRequired)
    }

    @Test fun freeWifiNeedsNoQuestion() {
        val app = start()
        val connections = app.getSystemService(ConnectivityManager::class.java)
        shadowOf(connections).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
            NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED))
        val abilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(abilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(connections).setNetworkCapabilities(connections.activeNetwork, abilities)
        assertFalse(Downloads.shouldAsk(app))
        // Kostenlos, aber Android hat das Internet nicht bestätigt, etwa wegen einer Firewall.
        shadowOf(connections).setNetworkCapabilities(connections.activeNetwork, ShadowNetworkCapabilities.newInstance())
        assertTrue(Downloads.shouldAsk(app))
    }

    @Test fun heardDownloadIsDeletedUnlessInPlaylist() {
        val app = start()
        val (kept, gone) = listOf("a", "b").map { Episode(it, it, "", 1, "", "https://example.invalid/$it.mp3", "S") }
        Store(app).addPlaylist("Liste", listOf(kept))
        Downloads.add(app, listOf(kept, gone))
        settle(app)
        Downloads.heard(app, "a")
        Downloads.heard(app, "b")
        settle(app)
        assertEquals(listOf("a"), Downloads.episodes(app).map { it.id })
    }

    @Test @Config(qualifiers = "+night")
    fun darkAndBackWhereWeWere() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle(controller.get())
        assertFalse(controller.get().resources.getBoolean(R.bool.light))
        controller.get().tap(1)
        controller.get().picture("dunkel")
        controller.recreate()                // wie beim Wechsel zwischen hell und dunkel
        settle(controller.get())
        assertEquals("Krimi am Abend 1", controller.get().text(R.id.show_title))
        assertEquals(3, controller.get().rows().size)
    }

    @Test fun seekBarMovesTheRememberedPosition() {
        val store = Store(RuntimeEnvironment.getApplication())
        val app = start()
        val bar = app.findViewById<SeekBar>(R.id.seek_bar)
        assertTrue(bar.isShown)
        assertFalse(bar.isEnabled)
        store.remember("1", Position("1-2", "Der Fall (2/3)", 600_000, 1_800_000))
        app.tap(1)
        assertTrue(bar.isEnabled)
        assertEquals(listOf(600, 1800), listOf(bar.progress, bar.max))
        assertEquals("30:00", app.text(R.id.time_total))
        app.picture("spulen")
        val drag = shadowOf(bar).onSeekBarChangeListener
        for ((goal, expected) in listOf(120 to 120, 1800 to 1790)) {       // ganz ans Ende geht es nicht
            drag.onStartTrackingTouch(bar)
            bar.progress = goal
            drag.onProgressChanged(bar, goal, true)
            drag.onStopTrackingTouch(bar)
            assertEquals(Position("1-2", "Der Fall (2/3)", expected * 1000L, 1_800_000), store.position("1"))
        }
        assertTrue(app.text(R.id.now_playing).startsWith("Weiter bei 29:50"))
    }

    @Test fun searchAndBack() {
        val app = start()
        app.findViewById<TextView>(R.id.search_text).text = "Krimi"
        app.press(R.id.search)
        assertEquals(listOf("Gefunden", "Krimi am Abend 42"), app.rows())
        app.findViewById<TextView>(R.id.search_text).text = "leer"
        app.press(R.id.search)
        assertTrue(app.text(R.id.message).startsWith("Nichts gefunden"))
        app.onBackPressedDispatcher.onBackPressed()
        settle(app)
        assertEquals("Empfehlungen", app.rows().first())
    }

    @Test fun offlineThenRetry() {
        online = false
        val app = start()
        assertTrue(app.text(R.id.message).startsWith("Keine Verbindung"))
        assertEquals(View.VISIBLE, app.findViewById<Button>(R.id.retry).visibility)
        app.picture("offline")
        online = true
        app.press(R.id.retry)
        assertEquals("Empfehlungen", app.rows().first())
        assertEquals(View.GONE, app.findViewById<Button>(R.id.retry).visibility)
    }

    @Test fun rememberedPositionIsShown() {
        val store = Store(RuntimeEnvironment.getApplication())
        store.lastShow = Show("7", "Krimi am Abend 7", 3, "")
        store.remember("7", Position("7-2", "Der Fall (2/3)", 754_000))
        val app = start()
        assertEquals("Weiter bei 12:34: Der Fall (2/3)", app.text(R.id.now_playing))
    }

    @Test @Config(fontScale = 1.5f, qualifiers = "de-w360dp-h640dp-xhdpi")
    fun hugeLettersOnSmallPhone() {
        val app = start()
        app.tap(1)
        app.picture("gross")
        assertTrue(app.findViewById<View>(R.id.list).height > 100)
    }

    @Test fun rebuiltHomePageGivesEmptyList() {
        for (page in listOf("<html>neu</html>", "<script id=\"__NEXT_DATA__\">{\"props\":{}}</script>",
            "<script id=\"__NEXT_DATA__\">kein json</script>")) {
            Ard.fetch = { page.toByteArray() }
            assertEquals(emptyList<Show>(), Ard.recommendedShows())
        }
    }
}
