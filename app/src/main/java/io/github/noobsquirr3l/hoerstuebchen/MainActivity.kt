package io.github.noobsquirr3l.hoerstuebchen

import android.app.AlertDialog
import android.content.ComponentName
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * Oben drei Seiten (Entdecken, Favoriten, Playlists); nach dem Antippen erscheinen die Folgen.
 * Playlists und Downloads verhalten sich dabei wie ein Podcast, dessen Folgen schon auf dem Handy bekannt sind.
 */
class MainActivity : ComponentActivity() {
    private lateinit var store: Store
    private lateinit var list: ListView
    private lateinit var message: TextView
    private lateinit var retry: Button
    private lateinit var nowPlaying: TextView
    private lateinit var seekBar: SeekBar
    private var seeking = false                        // der Finger ist auf der Spulleiste
    private lateinit var searchText: EditText
    private val rows = Rows()
    private val workers = Executors.newFixedThreadPool(3)
    private val mainThread = Handler(Looper.getMainLooper())

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private enum class Page(val button: Int) {
        DISCOVER(R.id.discover), FAVOURITES(R.id.favourites), PLAYLISTS(R.id.playlists)
    }

    private var page = Page.DISCOVER
    private var recommended: List<Show> = emptyList()
    private var searchResults: List<Show>? = null      // null: es wird gerade nicht gesucht
    private var openShow: Show? = null                 // null: eine der drei Seiten
    private var episodes: List<Episode> = emptyList()
    private var allEpisodesLoaded = false
    private var playWhenLoaded = false
    private var requestNumber = 0                      // verwirft Antworten auf überholte Anfragen
    private var homeScroll = 0
    private var lastAttempt: () -> Unit = {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.main)
        store = Store(this)
        list = findViewById(R.id.list)
        message = findViewById(R.id.message)
        retry = findViewById(R.id.retry)
        nowPlaying = findViewById(R.id.now_playing)
        seekBar = findViewById(R.id.seek_bar)
        seekBar.setOnSeekBarChangeListener(Seeker())
        searchText = findViewById(R.id.search_text)

        // Platz für Statusleiste, Navigationsleiste und Tastatur lassen
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { view, insets ->
            val space = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(space.left, space.top, space.right, space.bottom)
            WindowInsetsCompat.CONSUMED
        }

        list.adapter = rows
        list.setOnItemClickListener { _, _, index, _ ->
            when (val row = rows.items[index]) {
                is Show -> open(row)
                is Episode -> play(row)
                is Action -> row.run()
            }
        }
        list.setOnItemLongClickListener { _, _, index, _ ->
            (rows.items[index] as? Episode)?.let(::showEpisodeMenu) != null
        }
        for (target in Page.entries) findViewById<Button>(target.button).setOnClickListener { goTo(target) }
        findViewById<Button>(R.id.search).setOnClickListener { search() }
        searchText.setOnEditorActionListener { _, _, _ -> search(); true }
        findViewById<Button>(R.id.back).setOnClickListener { goBack() }
        findViewById<Button>(R.id.favourite).setOnClickListener { toggleFavourite() }
        findViewById<Button>(R.id.more).setOnClickListener { showMenu() }
        findViewById<Button>(R.id.play).setOnClickListener { playPressed() }
        findViewById<Button>(R.id.stop).setOnClickListener { stopPressed() }
        retry.setOnClickListener { lastAttempt() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    openShow != null || searchResults != null -> goBack()
                    page != Page.DISCOVER -> goTo(Page.DISCOVER)
                    else -> moveTaskToBack(true)
                }
            }
        })
        // Nach dem Wechsel zwischen hell und dunkel wieder dort sein, wo man war
        page = Page.entries[savedInstanceState?.getInt("page") ?: 0]
        val show = savedInstanceState?.getString("show")?.let { Show.fromJson(JSONObject(it)) }
        if (show != null) open(show) else goTo(page)
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt("page", page.ordinal)
        openShow?.let { state.putString("show", it.toJson().toString()) }
    }

    override fun onStart() {
        super.onStart()
        Downloads.resume(this)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            controller = try { future.get() } catch (_: ExecutionException) { null }
                ?: return@addListener
            controller?.addListener(PlayerWatcher())
            if (playWhenLoaded) playRemembered()
            showPlayer()
        }, { mainThread.post(it) })
        mainThread.post(refreshRegularly)
    }

    override fun onStop() {
        mainThread.removeCallbacks(refreshRegularly)
        controllerFuture?.let(MediaController::releaseFuture)
        controllerFuture = null
        controller = null
        super.onStop()
    }

    override fun onDestroy() {
        requestNumber++
        workers.shutdownNow()
        super.onDestroy()
    }

    // ---- Laden und Anzeigen

    /** Führt [work] im Hintergrund aus; das Ergebnis zählt nur, wenn inzwischen nichts Neues angefragt wurde. */
    private fun <T> load(text: String, again: () -> Unit, work: () -> T, onResult: (T) -> Unit) {
        val number = ++requestNumber
        lastAttempt = again
        say(text)
        workers.execute {
            val result = runCatching(work)
            mainThread.post {
                if (number != requestNumber) return@post
                result.onSuccess { say(""); onResult(it) }
                    .onFailure { say(NO_CONNECTION + if (Downloads.episodes(this@MainActivity).isEmpty()) "" else DOWNLOADS_HINT, canRetry = true) }
            }
        }
    }

    private fun say(text: String, canRetry: Boolean = false) {
        message.text = text
        message.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        retry.visibility = if (canRetry) View.VISIBLE else View.GONE
    }

    private fun goTo(target: Page) {
        requestNumber++                    // laufende Anfragen verwerfen
        say("")
        page = target
        homeScroll = 0
        if (target != Page.DISCOVER) {
            searchResults = null
            searchText.setText("")
        }
        showPage()
        if (target == Page.DISCOVER && recommended.isEmpty() && searchResults == null) loadRecommended()
    }

    private fun loadRecommended() {
        load("Empfehlungen werden geladen …", ::loadRecommended, Ard::recommendedShows) {
            recommended = it
            showPage()
        }
    }

    private fun search() {
        val text = searchText.text.toString().trim()
        hideKeyboard()
        if (text.isEmpty()) return
        load("Suche „$text“ …", ::search, { Ard.findShows(text) }) {
            searchResults = it
            homeScroll = 0
            showPage()
            if (it.isEmpty()) say("Nichts gefunden. Bitte ein anderes Wort versuchen.")
        }
    }

    private fun showPage() {
        openShow = null
        hideKeyboard()
        findViewById<View>(R.id.tab_bar).visibility = View.VISIBLE
        findViewById<View>(R.id.search_bar).visibility = if (page == Page.DISCOVER) View.VISIBLE else View.GONE
        findViewById<View>(R.id.show_bar).visibility = View.GONE
        for (target in Page.entries) findViewById<View>(target.button).isSelected = target == page
        val found = searchResults
        when (page) {
            Page.DISCOVER -> {
                val shows = found ?: recommended
                rows.items = if (shows.isEmpty()) emptyList()
                else listOf(if (found != null) "Gefunden" else "Empfehlungen") + shows
            }
            Page.FAVOURITES -> {
                rows.items = store.favourites
                if (rows.items.isEmpty()) say("Noch keine Favoriten. Einen Podcast öffnen und „Zu Favoriten“ antippen.")
            }
            Page.PLAYLISTS -> rows.items = listOf(downloadsShow()) + store.playlists.map { it.asShow() } +
                Action("＋  Neue Playlist") { askForName("Neue Playlist", "") { store.addPlaylist(it, emptyList()); showPage() } }
        }
        rows.notifyDataSetChanged()
        list.setSelection(homeScroll)
        showPlayer()
    }

    private fun downloadsShow(): Show {
        val episodes = Downloads.episodes(this@MainActivity)
        return Show(Downloads.SHOW_ID, "Heruntergeladene Folgen", episodes.size, episodes.firstOrNull()?.image ?: "")
    }

    private fun open(show: Show) {
        if (openShow == null) homeScroll = list.firstVisiblePosition
        hideKeyboard()
        openShow = show
        episodes = emptyList()
        allEpisodesLoaded = false
        playWhenLoaded = false
        findViewById<View>(R.id.tab_bar).visibility = View.GONE
        findViewById<View>(R.id.search_bar).visibility = View.GONE
        findViewById<View>(R.id.show_bar).visibility = View.VISIBLE
        findViewById<TextView>(R.id.show_title).text = show.title
        Covers.show(show.image, findViewById(R.id.show_cover))
        showFavouriteButton()
        rows.items = emptyList()
        rows.notifyDataSetChanged()
        if (isLocal(show)) {
            requestNumber++
            showLocalEpisodes()
            list.setSelection(0)
        } else {
            showPlayer()
            loadEpisodes(show, 0)
        }
    }

    private fun isLocal(show: Show) = show.id == Downloads.SHOW_ID || show.id.startsWith(Playlist.PREFIX)

    /** Zeigt eine Playlist oder die Downloads. */
    private fun showLocalEpisodes() {
        val show = openShow ?: return
        val playlist = store.playlists.find { it.id == show.id }
        episodes = if (show.id == Downloads.SHOW_ID) Downloads.episodes(this@MainActivity) else playlist?.episodes ?: emptyList()
        allEpisodesLoaded = true
        if (playlist != null) findViewById<TextView>(R.id.show_title).text = playlist.name
        rows.items = episodes
        rows.notifyDataSetChanged()
        say(when {
            episodes.isNotEmpty() -> ""
            show.id == Downloads.SHOW_ID -> "Noch nichts heruntergeladen. Bei einer Folge auf die drei Punkte tippen."
            else -> "Noch leer. Bei einer Folge auf die drei Punkte tippen, dann „Zu Playlist hinzufügen“."
        })
        showPlayer()
    }

    private fun loadEpisodes(show: Show, page: Int) {
        val text = if (page == 0) "Folgen werden geladen …" else "Weitere Folgen werden geladen …"
        load(text, { loadEpisodes(show, page) }, {
            val (found, more) = Ard.episodes(show, page)
            Pair(inListeningOrder((episodes + found).distinctBy { it.id }), more)
        }) { (ordered, more) ->
            episodes = ordered
            allEpisodesLoaded = !more
            rows.items = ordered
            rows.notifyDataSetChanged()
            if (page == 0) list.setSelection(0)
            if (more) loadEpisodes(show, page + 1)
            else if (ordered.isEmpty()) say("Hier gibt es gerade nichts zu hören.")
            if (playWhenLoaded) playRemembered()
            showPlayer()
        }
    }

    private fun goBack() {
        val scroll = homeScroll
        playWhenLoaded = false
        if (openShow == null) {            // zurück aus den Suchergebnissen
            searchResults = null
            searchText.setText("")
            goTo(page)
            return
        }
        requestNumber++
        say("")
        homeScroll = scroll
        showPage()
        if (page == Page.DISCOVER && recommended.isEmpty() && searchResults == null) loadRecommended()
    }

    private fun toggleFavourite() {
        val show = openShow ?: return
        val known = store.favourites
        val remove = known.any { it.id == show.id }
        store.favourites = if (remove) known.filter { it.id != show.id } else known + show
        toast(if (remove) "Aus den Favoriten entfernt" else "Steht jetzt unter „Favoriten“")
        showFavouriteButton()
    }

    private fun showFavouriteButton() {
        val show = openShow ?: return
        val button = findViewById<Button>(R.id.favourite)
        button.visibility = if (isLocal(show)) View.GONE else View.VISIBLE
        button.text = if (store.favourites.any { it.id == show.id }) "Kein Favorit mehr" else "Zu Favoriten"
    }

    // ---- Menüs

    private fun choose(title: String, choices: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(this).setTitle(title)
            .setItems(choices.map { it.first }.toTypedArray()) { _, index -> choices[index].second() }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun confirm(question: String, answer: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(question).setPositiveButton(answer) { _, _ -> onYes() }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun askForName(title: String, old: String, onName: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(old)
            setSelection(old.length)
            hint = "Name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val frame = FrameLayout(this).apply {
            val space = (20 * resources.displayMetrics.density).toInt()
            setPadding(space, space / 2, space, 0)
            addView(input)
        }
        AlertDialog.Builder(this).setTitle(title).setView(frame)
            .setPositiveButton("Fertig") { _, _ -> input.text.toString().trim().let { if (it.isNotEmpty()) onName(it) } }
            .setNegativeButton("Abbrechen", null).show()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    /** Knopf „Mehr“: alles, was die ganze Liste betrifft. */
    private fun showMenu() {
        val show = openShow ?: return
        if (!allEpisodesLoaded) {
            toast("Einen Moment, die Folgen werden noch geladen.")
            return
        }
        val choices = mutableListOf<Pair<String, () -> Unit>>()
        val missing = episodes.filter { !Downloads.isKnown(it.id) }
        val unfinished = episodes.filter { Downloads.isUnfinished(it.id) }
        val finished = episodes.filter { Downloads.isFinished(it.id) }
        if (missing.isNotEmpty()) choices += "Alle herunterladen" to { downloadAll(missing) }
        if (unfinished.any { Downloads.isWaitingForWifi(this, it.id) }) {
            choices += "Nicht auf WLAN warten" to { download(emptyList()) }
        }
        if (unfinished.isNotEmpty()) choices += "Laden anhalten" to { removeDownloads(unfinished) }
        if (finished.isNotEmpty()) choices += "Downloads löschen" to {
            confirm("${countOf(finished.size)} vom Handy löschen?", "Löschen") { removeDownloads(finished) }
        }
        if (show.id.startsWith(Playlist.PREFIX)) {
            choices += "Umbenennen" to {
                askForName("Umbenennen", findViewById<TextView>(R.id.show_title).text.toString()) { name ->
                    store.changePlaylist(show.id) { it.copy(name = name) }
                    showLocalEpisodes()
                }
            }
            choices += "Playlist löschen" to {
                confirm("Diese Playlist löschen? Heruntergeladene Folgen bleiben auf dem Handy.", "Löschen") {
                    store.deletePlaylist(show.id)
                    goBack()
                }
            }
        }
        if (choices.isEmpty()) toast("Hier gibt es noch keine Folgen.") else choose("Mehr", choices)
    }

    private fun showEpisodeMenu(episode: Episode) {
        val choices = mutableListOf<Pair<String, () -> Unit>>()
        if (Downloads.isWaitingForWifi(this, episode.id)) {
            choices += "Nicht auf WLAN warten" to { download(emptyList()) }
        }
        choices += when {
            Downloads.isFinished(episode.id) -> "Download löschen" to { removeDownloads(listOf(episode)) }
            Downloads.isUnfinished(episode.id) -> "Laden anhalten" to { removeDownloads(listOf(episode)) }
            else -> "Herunterladen" to { download(listOf(episode)) }
        }
        choices += "Zu Playlist hinzufügen" to { choosePlaylist(episode) }
        val playlist = store.playlists.find { it.id == openShow?.id }
        if (playlist != null) {
            val index = playlist.episodes.indexOfFirst { it.id == episode.id }
            if (index > 0) choices += "Nach oben" to { move(playlist, index, index - 1) }
            if (index < playlist.episodes.lastIndex) choices += "Nach unten" to { move(playlist, index, index + 1) }
            choices += "Aus dieser Playlist entfernen" to {
                store.changePlaylist(playlist.id) { it.copy(episodes = it.episodes.filter { other -> other.id != episode.id }) }
                showLocalEpisodes()
            }
        }
        choose(episode.title, choices)
    }

    private fun move(playlist: Playlist, from: Int, to: Int) {
        store.changePlaylist(playlist.id) {
            it.copy(episodes = it.episodes.toMutableList().apply { add(to, removeAt(from)) })
        }
        showLocalEpisodes()
    }

    private fun choosePlaylist(episode: Episode) {
        val existing = store.playlists.map { playlist ->
            playlist.name to {
                if (playlist.episodes.any { it.id == episode.id }) toast("Steht schon in „${playlist.name}“")
                else {
                    store.changePlaylist(playlist.id) { it.copy(episodes = it.episodes + episode) }
                    toast("Steht jetzt in „${playlist.name}“")
                }
            }
        }
        choose("Zu Playlist hinzufügen", existing + ("＋  Neue Playlist" to {
            askForName("Neue Playlist", "") {
                store.addPlaylist(it, listOf(episode))
                toast("Steht jetzt in „$it“")
            }
        }))
    }

    // ---- Herunterladen

    private fun countOf(number: Int) = if (number == 1) "1 Folge" else "$number Folgen"

    private fun sizeOf(episodes: List<Episode>): String {
        val megabytes = episodes.sumOf { it.minutes }.coerceAtLeast(1)      // ARD-Folgen brauchen etwa 1 MB je Minute
        return if (megabytes < 1000) "$megabytes MB" else String.format(Locale.GERMANY, "%.1f GB", megabytes / 1000f)
    }

    private fun downloadAll(missing: List<Episode>) {
        confirm("${countOf(missing.size)} herunterladen? Das braucht etwa ${sizeOf(missing)} Platz.", "Herunterladen") {
            download(missing)
        }
    }

    /** Lädt diese Folgen und alles, was noch wartet. Ohne kostenloses WLAN entscheidet die Nutzerin. */
    private fun download(wanted: List<Episode>) {
        val needed = wanted.sumOf { it.minutes.toLong() } * 1_000_000 + 200_000_000
        if (noBackupFilesDir.usableSpace < needed) {
            toast("Auf dem Handy ist nicht genug Platz frei.")
            return
        }
        if (!Downloads.shouldAsk(this)) {
            startDownload(wanted)
            return
        }
        // Die Erlaubnis gilt auch für schon Wartendes, also zählt es hier mit.
        val all = (Downloads.unfinished(this) + wanted).distinctBy { it.id }
        AlertDialog.Builder(this).setTitle("Über Handynetz / LTE herunterladen?")
            .setMessage("Kein kostenloses WLAN erkannt. Falls das nicht stimmt, kannst du trotzdem laden.\n\n" +
                "Insgesamt ${countOf(all.size)}, etwa ${sizeOf(all)}.")
            .setPositiveButton("Jetzt laden") { _, _ ->
                Downloads.allowAnyNetwork(this, true)
                startDownload(wanted)
            }
            .setNegativeButton("Auf WLAN warten") { _, _ ->
                Downloads.allowAnyNetwork(this, false)
                startDownload(wanted)
            }.show()
    }

    private fun startDownload(wanted: List<Episode>) {
        Downloads.add(this, wanted)
        val start = if (store.anyNetwork) "Wird heruntergeladen." else "Wird im WLAN heruntergeladen."
        toast("$start Zu finden unter „Playlists“.")
        rows.notifyDataSetChanged()
    }

    private fun removeDownloads(unwanted: List<Episode>) {
        Downloads.remove(this, unwanted.map { it.id })
        rows.notifyDataSetChanged()
    }

    /** Zeigt Fortschritt und fertige Downloads, ohne die Liste unnötig neu aufzubauen. */
    private fun showDownloads() {
        val show = openShow
        if (show?.id == Downloads.SHOW_ID && Downloads.episodes(this@MainActivity).map { it.id } != episodes.map { it.id }) {
            showLocalEpisodes()
        }
        val now = rows.items.filterIsInstance<Episode>().map { Downloads.describe(this, it.id) }
        if (now != rows.downloads) {
            rows.downloads = now
            rows.notifyDataSetChanged()
        }
    }

    private fun hideKeyboard() {
        searchText.clearFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(searchText.windowToken, 0)
    }

    // ---- Abspielen

    private fun playPressed() {
        val player = controller ?: return
        val show = openShow
        val playingShow = player.currentMediaItem?.mediaMetadata?.extras?.getString(SHOW_ID)
        if (playingShow != null && player.playbackState != Player.STATE_ENDED && (show == null || show.id == playingShow)) {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()     // nach einem Verbindungsfehler
            player.play()
            return
        }
        if (show == null) {
            val last = store.lastShow
            if (last == null) {
                say("Bitte zuerst einen Podcast antippen.")
                return
            }
            open(last)
        }
        playWhenLoaded = true
        playRemembered()
    }

    /** Spielt ab der gemerkten Stelle, sonst ab der obersten Folge. Wartet nötigenfalls, bis alles geladen ist. */
    private fun playRemembered() {
        val show = openShow ?: return
        val position = store.position(show.id)
        val remembered = episodes.find { it.id == position?.episodeId }
        if (controller == null || (remembered == null && position != null && !allEpisodesLoaded)) return
        play(remembered ?: episodes.firstOrNull() ?: return)
    }

    private fun play(episode: Episode) {
        val player = controller ?: return
        val show = openShow ?: return
        playWhenLoaded = false
        val position = store.position(show.id)?.takeIf { it.episodeId == episode.id }?.milliseconds ?: 0
        store.lastShow = show
        val extras = Bundle().apply { putString(SHOW_ID, show.id) }
        val items = episodes.drop(episodes.indexOf(episode)).take(LONGEST_QUEUE).map {
            val details = MediaMetadata.Builder().setTitle(it.title).setArtist(it.show.ifEmpty { show.title }).setExtras(extras)
                .setArtworkUri(Uri.parse(Ard.coverUrl(it.image.ifEmpty { show.image }, 448))).build()
            MediaItem.Builder().setMediaId(it.id).setMediaMetadata(details)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(it.stream)).build())
                .build()
        }
        player.setMediaItems(items, 0, position)
        player.prepare()
        player.play()
    }

    private fun stopPressed() {
        playWhenLoaded = false
        controller?.pause()                // der Dienst sichert dabei die Stelle
    }

    private inner class PlayerWatcher : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = showPlayer()

        override fun onPlayerError(error: PlaybackException) =
            say("Die Folge lässt sich nicht abspielen. Ist das Internet an? Dann noch einmal „Abspielen“ drücken.")

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && message.text.startsWith("Die Folge")) say("")
        }
    }

    // ---- Spulen

    private class Seekable(val seconds: Int, val length: Int, val jump: (Int) -> Unit)

    /** Wohin die Spulleiste gehört: zur Folge im Spieler, sonst zur gemerkten Stelle. null: nichts zu spulen. */
    private fun seekable(): Seekable? {
        val player = controller
        val item = player?.currentMediaItem
        val playingShow = item?.mediaMetadata?.extras?.getString(SHOW_ID)
        val show = openShow ?: store.lastShow
        if (player != null && item != null && player.playbackState != Player.STATE_ENDED &&
            (player.playWhenReady || show == null || show.id == playingShow)) {
            val length = player.duration.takeIf { it > 0 }
                ?: playingShow?.let(store::position)?.takeIf { it.episodeId == item.mediaId }?.duration ?: 0
            return Seekable((player.currentPosition / 1000).toInt(), (length / 1000).toInt()) {
                player.seekTo(it * 1000L)
            }
        }
        val position = store.position(show?.id ?: return null) ?: return null
        val minutes = episodes.find { it.id == position.episodeId }?.minutes ?: 0
        val length = position.duration.takeIf { it > 0 } ?: (minutes * 60_000L)
        return Seekable((position.milliseconds / 1000).toInt(), (length / 1000).toInt()) {
            store.remember(show.id, position.copy(milliseconds = it * 1000L, duration = length))
        }
    }

    private fun showSeekBar() {
        if (seeking) return                // der Finger hat Vorrang
        val now = seekable()?.takeIf { it.length > SEEK_MARGIN && !playWhenLoaded }
        seekBar.isEnabled = now != null
        seekBar.max = now?.length ?: 1
        seekBar.progress = now?.seconds ?: 0
        showTimes(now?.seconds, now?.length)
    }

    private fun showTimes(seconds: Int?, length: Int?) {
        findViewById<TextView>(R.id.time_now).text = seconds?.let { asClock(it * 1000L) } ?: "–:––"
        findViewById<TextView>(R.id.time_total).text = length?.let { asClock(it * 1000L) } ?: "–:––"
        seekBar.stateDescription(seconds?.let { "${asClock(it * 1000L)} von ${asClock((length ?: 0) * 1000L)}" })
    }

    private fun View.stateDescription(text: String?) {
        if (Build.VERSION.SDK_INT >= 30) stateDescription = text
    }

    private inner class Seeker : SeekBar.OnSeekBarChangeListener {
        override fun onStartTrackingTouch(bar: SeekBar) {
            seeking = true
        }

        override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
            if (!fromUser) return
            // Ganz am Ende gälte die Folge sofort als gehört, und ihr Download würde gelöscht.
            val goal = progress.coerceAtMost(bar.max - SEEK_MARGIN).coerceAtLeast(0)
            if (goal != progress) bar.progress = goal
            showTimes(goal, bar.max)
            if (!seeking) jumpTo(goal)     // Tastatur oder Bedienungshilfe, ohne Finger
        }

        override fun onStopTrackingTouch(bar: SeekBar) {
            seeking = false
            jumpTo(bar.progress)
        }

        private fun jumpTo(seconds: Int) {
            seekable()?.jump?.invoke(seconds)
            showPlayer()
        }
    }

    private val refreshRegularly = object : Runnable {
        override fun run() {
            showPlayer()
            showDownloads()
            mainThread.postDelayed(this, 1000)
        }
    }

    private fun showPlayer() {
        val player = controller
        val item = player?.currentMediaItem
        val show = openShow
        val remembered = (show ?: store.lastShow)?.let { store.position(it.id) }
        nowPlaying.text = when {
            playWhenLoaded -> "Startet …"
            player != null && item != null && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING ->
                "Startet: ${item.mediaMetadata.title}"
            player != null && item != null && player.isPlaying ->
                "${item.mediaMetadata.title}"
            remembered != null -> "Weiter bei ${asClock(remembered.milliseconds)}: ${remembered.title}"
            show != null -> "Eine Folge antippen oder „Abspielen“ drücken."
            else -> "Einen Podcast antippen."
        }
        showSeekBar()
        val playingId = if (player?.playWhenReady == true) item?.mediaId else null
        if (rows.playingId != playingId) {
            rows.playingId = playingId
            rows.notifyDataSetChanged()
        }
    }

    private fun asClock(milliseconds: Long): String {
        val seconds = milliseconds / 1000
        return if (seconds >= 3600) String.format(Locale.GERMANY, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        else String.format(Locale.GERMANY, "%d:%02d", seconds / 60, seconds % 60)
    }

    private class Action(val title: String, val run: () -> Unit)

    /** Zeilen der Liste: Text = Überschrift, Show = Podcast oder Playlist, Episode = Folge, Action = Knopf. */
    private inner class Rows : BaseAdapter() {
        var items: List<Any> = emptyList()
        var playingId: String? = null
        var downloads: List<String> = emptyList()

        override fun getCount() = items.size
        override fun getItem(index: Int) = items[index]
        override fun getItemId(index: Int) = index.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(index: Int) = if (items[index] is String || items[index] is Action) 0 else 1
        override fun areAllItemsEnabled() = false
        override fun isEnabled(index: Int) = items[index] !is String

        override fun getView(index: Int, old: View?, parent: ViewGroup): View {
            val item = items[index]
            val view = old ?: layoutInflater.inflate(
                if (getItemViewType(index) == 0) R.layout.row_header else R.layout.row_item, parent, false)
            val title = view.findViewById<TextView>(R.id.title)
            if (item is String || item is Action) {
                title.text = if (item is Action) item.title else "$item"
                return view
            }
            val more = view.findViewById<ImageButton>(R.id.episode_more)
            more.visibility = if (item is Episode) View.VISIBLE else View.GONE
            val detail = view.findViewById<TextView>(R.id.detail)
            val cover = view.findViewById<ImageView>(R.id.cover)
            view.setBackgroundColor(0)
            if (item is Show) {
                title.text = item.title
                detail.text = countOf(item.count)
                Covers.show(item.image, cover)
            } else if (item is Episode) {
                val playing = item.id == playingId
                val date = item.published.take(10).split("-").reversed().joinToString(".")
                title.text = item.title
                val mixed = openShow?.let(::isLocal) == true        // Folgen aus verschiedenen Podcasts
                detail.text = listOf(if (playing) "Läuft gerade" else "", if (mixed) item.show else date,
                    "${item.minutes} Min.", Downloads.describe(this@MainActivity, item.id))
                    .filter { it.isNotEmpty() }.joinToString("  ·  ")
                more.setOnClickListener { showEpisodeMenu(item) }
                if (playing) view.setBackgroundColor(getColor(R.color.playing))
                Covers.show(item.image.ifEmpty { openShow?.image ?: "" }, cover)
            }
            return view
        }
    }

    private companion object {
        const val LONGEST_QUEUE = 200
        const val SEEK_MARGIN = 10         // Sekunden, die beim Spulen bis zum Ende mindestens bleiben
        const val NO_CONNECTION = "Keine Verbindung zu ARD Sounds. Ist das Internet an?"
        const val DOWNLOADS_HINT = " Heruntergeladene Folgen stehen unter „Playlists“."
    }
}
