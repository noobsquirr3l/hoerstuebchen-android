package io.github.noobsquirr3l.hoerstuebchen

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

const val SHOW_ID = "show"

/** Spielt weiter, wenn der Bildschirm aus ist, und sichert laufend die Hörposition. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaSession
    private lateinit var store: Store
    private val timer = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        val speech = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
        // Heruntergeladenes kommt vom Handy, alles andere aus dem Netz, ohne es zu speichern.
        val source = CacheDataSource.Factory().setCache(Downloads.storage(this))
            .setUpstreamDataSourceFactory(Downloads.network).setCacheWriteDataSinkFactory(null)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(source))
            .setAudioAttributes(speech, true)        // Pause bei Anrufen
            .setHandleAudioBecomingNoisy(true)       // Pause, wenn der Kopfhörer abgezogen wird
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(PositionKeeper())
        val openApp = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(openApp).setCallback(AddressRestorer()).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        timer.removeCallbacksAndMessages(null)
        savePosition()
        session.release()
        player.release()
        super.onDestroy()
    }

    private fun savePosition() {
        if (player.playbackState != Player.STATE_ENDED) {
            player.currentMediaItem?.let { savePosition(it, player.currentPosition, player.duration.coerceAtLeast(0)) }
        }
    }

    private fun savePosition(item: MediaItem, milliseconds: Long, duration: Long) {
        val showId = item.mediaMetadata.extras?.getString(SHOW_ID) ?: return
        store.remember(showId, Position(item.mediaId, "${item.mediaMetadata.title}", milliseconds, duration))
    }

    private inner class PositionKeeper : Player.Listener {
        private val saveRegularly = object : Runnable {
            override fun run() {
                savePosition()
                timer.postDelayed(this, 10_000)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            timer.removeCallbacks(saveRegularly)
            if (isPlaying) timer.post(saveRegularly) else savePosition()
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            // Eine andere Sendung wurde gestartet: die Stelle der bisherigen sichern.
            val oldItem = old.mediaItem ?: return
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) Downloads.heard(this@PlaybackService, oldItem.mediaId)
            val oldShow = oldItem.mediaMetadata.extras?.getString(SHOW_ID)
            if (oldShow != new.mediaItem?.mediaMetadata?.extras?.getString(SHOW_ID) &&
                player.playbackState != Player.STATE_ENDED) savePosition(oldItem, old.positionMs, 0)
            else if (reason == Player.DISCONTINUITY_REASON_SEEK) savePosition()       // gespult, vielleicht in der Pause
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {       // alles gehört: beim nächsten Mal wieder von oben
                val item = player.currentMediaItem ?: return
                item.mediaMetadata.extras?.getString(SHOW_ID)?.let(store::forget)
                Downloads.heard(this@PlaybackService, item.mediaId)
            }
        }
    }

    /** Media3 gibt die Tonadresse nicht direkt an den Dienst weiter, nur über die requestMetadata. */
    private class AddressRestorer : MediaSession.Callback {
        override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo,
                                     mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(
                mediaItems.map { it.buildUpon().setUri(it.requestMetadata.mediaUri).setCustomCacheKey(it.mediaId).build() }.toMutableList())
    }
}
