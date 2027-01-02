package io.github.noobsquirr3l.hoerstuebchen

import android.content.Context
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class Position(val episodeId: String, val title: String, val milliseconds: Long,
                    val duration: Long = 0)

/** Eine eigene Zusammenstellung von Folgen, in der Reihenfolge, in der sie laufen. */
data class Playlist(val id: String, val name: String, val episodes: List<Episode>) {
    /** Playlists und Downloads werden wie ein Podcast geöffnet und gehört, nur ohne ARD dahinter. */
    fun asShow() = Show(id, name, episodes.size, episodes.firstOrNull()?.image ?: "")

    companion object { const val PREFIX = "playlist:" }
}

/** Favoriten, Playlists und Hörpositionen, dauerhaft auf dem Handy. */
class Store(context: Context) {
    private val saved = context.getSharedPreferences("podcasts", Context.MODE_PRIVATE)

    var favourites: List<Show>
        get() {
            val all = JSONArray(saved.getString("bookmarks", "[]"))
            return (0 until all.length()).map { Show.fromJson(all.getJSONObject(it)) }
        }
        set(shows) {
            val all = JSONArray()
            shows.forEach { all.put(it.toJson()) }
            saved.edit().putString("bookmarks", all.toString()).apply()
        }

    var playlists: List<Playlist>
        get() {
            val all = JSONArray(saved.getString("playlists", "[]"))
            return (0 until all.length()).map { all.getJSONObject(it) }.map { json ->
                val episodes = json.getJSONArray("episodes")
                Playlist(json.getString("id"), json.getString("name"),
                    (0 until episodes.length()).map { Episode.fromJson(episodes.getJSONObject(it)) })
            }
        }
        set(playlists) {
            val all = JSONArray()
            for (playlist in playlists) {
                val episodes = JSONArray()
                playlist.episodes.forEach { episodes.put(it.toJson()) }
                all.put(JSONObject().put("id", playlist.id).put("name", playlist.name).put("episodes", episodes))
            }
            saved.edit().putString("playlists", all.toString()).apply()
        }

    fun addPlaylist(name: String, episodes: List<Episode>): Playlist {
        val playlist = Playlist(Playlist.PREFIX + UUID.randomUUID(), name, episodes)
        playlists = playlists + playlist
        return playlist
    }

    fun changePlaylist(id: String, change: (Playlist) -> Playlist) {
        playlists = playlists.map { if (it.id == id) change(it) else it }
    }

    fun deletePlaylist(id: String) {
        playlists = playlists.filter { it.id != id }
        forget(id)
        if (lastShow?.id == id) lastShow = null
    }

    var lastShow: Show?
        get() = saved.getString("last_show", null)?.let { Show.fromJson(JSONObject(it)) }
        set(show) = saved.edit().putString("last_show", show?.toJson()?.toString()).apply()

    /** Die Nutzerin hat erlaubt, die offenen Downloads auch ohne kostenloses WLAN zu laden. */
    var anyNetwork: Boolean
        get() = saved.getBoolean("any_network", false)
        set(allowed) = saved.edit().putBoolean("any_network", allowed).apply()

    fun position(showId: String): Position? = saved.getString("position_$showId", null)?.let {
        val json = JSONObject(it)
        Position(json.getString("episode"), json.getString("title"), json.getLong("milliseconds"),
            json.optLong("duration"))
    }

    fun remember(showId: String, position: Position) {
        val json = JSONObject().put("episode", position.episodeId).put("title", position.title)
            .put("milliseconds", position.milliseconds).put("duration", position.duration)
        saved.edit().putString("position_$showId", json.toString()).apply()
    }

    fun forget(showId: String) = saved.edit().remove("position_$showId").apply()
}
