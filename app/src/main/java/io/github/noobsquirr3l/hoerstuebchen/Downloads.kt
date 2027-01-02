package io.github.noobsquirr3l.hoerstuebchen

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONObject

/** Heruntergeladene Folgen. Nur im Haupt-Thread benutzen. */
@OptIn(UnstableApi::class)
object Downloads {
    /** Unter dieser Kennung lassen sich alle Downloads wie ein Podcast öffnen. */
    const val SHOW_ID = "downloads"

    val network: DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
        .setUserAgent("Mozilla/5.0 (podcast client)").setAllowCrossProtocolRedirects(false)

    private var storage: SimpleCache? = null
    private var manager: DownloadManager? = null
    private val known = HashMap<String, Download>()

    fun storage(context: Context): SimpleCache = storage ?: run { manager(context); storage!! }

    fun manager(context: Context): DownloadManager = manager ?: run {
        val app = context.applicationContext
        val database = StandaloneDatabaseProvider(app)
        val cache = SimpleCache(File(app.noBackupFilesDir, "folgen"), NoOpCacheEvictor(), database)
        val created = DownloadManager(app, database, cache, network, Executors.newFixedThreadPool(2))
        created.maxParallelDownloads = 2
        applyNetworkChoice(created, Store(app).anyNetwork)
        created.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(manager: DownloadManager, download: Download, error: Exception?) {
                known[download.request.id] = download
            }

            override fun onDownloadRemoved(manager: DownloadManager, download: Download) {
                known.remove(download.request.id)
            }

            // Die Erlaubnis gilt nur, bis alles geladen ist. Danach wird neu gefragt.
            override fun onIdle(manager: DownloadManager) {
                if (Store(app).anyNetwork && known.values.none(::isUnfinished)) allowAnyNetwork(app, false)
            }
        })
        created.downloadIndex.getDownloads().use { while (it.moveToNext()) known[it.download.request.id] = it.download }
        storage = cache
        manager = created
        created
    }

    private val freeWifi = Requirements(Requirements.NETWORK_UNMETERED)

    /**
     * Mit Erlaubnis wird gar nichts geprüft, auch nicht, ob Android das Internet bestätigt hat: Eine Firewall kann
     * genau diese Prüfung stören. Dafür gibt es mehr Versuche, damit ein kurzes Funkloch nicht gleich alles abbricht.
     */
    private fun applyNetworkChoice(manager: DownloadManager, anyNetwork: Boolean) {
        manager.requirements = if (anyNetwork) Requirements(0) else freeWifi
        manager.minRetryCount = if (anyNetwork) 20 else DownloadManager.DEFAULT_MIN_RETRY_COUNT
    }

    /** Gilt für alle offenen Downloads, auch für die, die schon warten. */
    fun allowAnyNetwork(context: Context, allowed: Boolean) {
        Store(context).anyNetwork = allowed
        applyNetworkChoice(manager(context), allowed)
    }

    /** Es gibt ein Netz, aber Android hält es nicht für kostenloses WLAN. Das kann auch falsch erkannt sein. */
    fun shouldAsk(context: Context) = !freeWifi.checkRequirements(context) &&
        context.getSystemService(ConnectivityManager::class.java).activeNetwork != null

    fun isWaitingForWifi(context: Context, id: String) = isUnfinished(id) && manager(context).notMetRequirements != 0

    fun unfinished(context: Context) = episodes(context).filter { isUnfinished(it.id) }

    /** Setzt nach einem Neustart fort, was noch nicht fertig war. */
    fun resume(context: Context) {
        manager(context)
        if (known.values.any(::isUnfinished)) DownloadService.start(context, EpisodeDownloadService::class.java)
    }

    fun add(context: Context, episodes: List<Episode>) {
        val manager = manager(context)
        for (episode in episodes.filter { state(it.id).let { state -> state == null || state == Download.STATE_FAILED } }) {
            manager.addDownload(DownloadRequest.Builder(episode.id, Uri.parse(episode.stream))
                .setCustomCacheKey(episode.id).setData(episode.toJson().toString().toByteArray()).build())
        }
        DownloadService.start(context, EpisodeDownloadService::class.java)
    }

    fun remove(context: Context, ids: List<String>) = ids.filter { it in known }.forEach(manager(context)::removeDownload)

    /** Zu Ende gehört: löschen, um Platz zu sparen. Was in einer Playlist steht, bleibt. */
    fun heard(context: Context, id: String) {
        manager(context)
        if (id in known && Store(context).playlists.none { list -> list.episodes.any { it.id == id } }) {
            remove(context, listOf(id))
        }
    }

    private fun state(id: String) = known[id]?.state?.takeIf { it != Download.STATE_REMOVING }
    private fun isUnfinished(download: Download) = download.state == Download.STATE_QUEUED ||
        download.state == Download.STATE_DOWNLOADING || download.state == Download.STATE_RESTARTING

    fun isKnown(id: String) = state(id) != null
    fun isFinished(id: String) = state(id) == Download.STATE_COMPLETED
    fun isUnfinished(id: String) = known[id]?.let(::isUnfinished) == true

    /** Kurzer Text für die Folgenliste, leer ohne Download. */
    fun describe(context: Context, id: String): String {
        val manager = manager(context)
        return when (state(id)) {
            null -> ""
            Download.STATE_COMPLETED -> "✓\u00A0Geladen"
            Download.STATE_FAILED -> "Laden fehlgeschlagen"
            Download.STATE_DOWNLOADING -> {
                val percent = manager.currentDownloads.find { it.request.id == id }?.percentDownloaded ?: 0f
                "Lädt … ${percent.toInt().coerceAtLeast(0)} %"
            }
            else -> if (manager.notMetRequirements != 0) "Wartet auf WLAN" else "Wartet …"
        }
    }

    /** Alle Downloads, nach Podcast geordnet und darin in Hörreihenfolge. */
    fun episodes(context: Context): List<Episode> {
        manager(context)
        return known.values.filter { state(it.request.id) != null }
            .map { Episode.fromJson(JSONObject(String(it.request.data))) }
            .groupBy { it.show }.toSortedMap().values.flatMap(::inListeningOrder)
    }

    fun close() {
        manager?.release()
        storage?.release()
        manager = null
        storage = null
        known.clear()
    }
}

/** Lädt weiter, wenn die App nicht mehr offen ist, und zeigt so lange eine Benachrichtigung. */
@OptIn(UnstableApi::class)
class EpisodeDownloadService : DownloadService(NOTIFICATION_ID, 1000, CHANNEL, R.string.downloads, 0) {
    override fun getDownloadManager() = Downloads.manager(this)
    override fun getScheduler() = null       // nach einem Neustart geht es beim nächsten Öffnen der App weiter

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        return DownloadNotificationHelper(this, CHANNEL).buildProgressNotification(this, R.drawable.icon_download,
            openApp, null, downloads, notMetRequirements)
    }

    private companion object {
        const val NOTIFICATION_ID = 2
        const val CHANNEL = "downloads"
    }
}
