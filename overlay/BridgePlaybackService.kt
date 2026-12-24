package dev.originbridge

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.service.media.MediaBrowserService
import android.support.v4.media.session.MediaSessionCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class BridgePlaybackService : MediaBrowserService() {

    private lateinit var prefs: Prefs
    private lateinit var session: MediaSession
    private var source: MediaController? = null
    private val watched = HashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private val handler = Handler(Looper.getMainLooper())
    private var silence: AudioTrack? = null
    private var shown = ""
    private val covers = HashMap<String, String>()
    private var waiting = false
    private var dead = false
    private var hidden = false
    private var current: Notification? = null

    private val update = Runnable { evaluate() }
    private val poll = object : Runnable {
        override fun run() {
            Osiris.heal(this@BridgePlaybackService)
            evaluate()
            val delay = when {
                source == null -> 10000L
                getSystemService(PowerManager::class.java).isInteractive -> 1000L
                else -> 5000L
            }
            handler.postDelayed(this, delay)
        }
    }
    private val release = Runnable {
        waiting = false
        source = null
        shown = ""
        session.isActive = false
        playSilence(false)
        foreground(idle("Нет активной музыки"))
        EventLog.add(this, "мост снял сессию: 5 секунд нет музыки")
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        session = MediaSession(this, "OriginBridge")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() { source?.transportControls?.play() }
            override fun onPause() { source?.transportControls?.pause() }
            override fun onSkipToNext() { source?.transportControls?.skipToNext() }
            override fun onSkipToPrevious() { source?.transportControls?.skipToPrevious() }
            override fun onStop() { source?.transportControls?.stop() }
            override fun onSeekTo(pos: Long) { source?.transportControls?.seekTo(pos) }
        })
        sessionToken = session.sessionToken
        EventLog.add(this, "служба запущена")
        foreground(idle("Ожидание источника"))
        handler.post(poll)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Не подменяем карточку трека: от этого островок мигал и закрывался
        foreground(current ?: idle("Мост работает"))
        handler.post(update)
        return START_STICKY
    }

    override fun onDestroy() {
        dead = true
        EventLog.add(this, "служба остановлена")
        handler.removeCallbacksAndMessages(null)
        watched.values.forEach { it.first.unregisterCallback(it.second) }
        watched.clear()
        playSilence(false)
        session.release()
        instance = null
        super.onDestroy()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        val ok = clientPackageName == packageName || clientPackageName.startsWith("com.vivo.")
        EventLog.add(this, (if (ok) "подключился " else "отклонён ") + clientPackageName)
        return if (ok) BrowserRoot("root", null) else null
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) {
        result.sendResult(mutableListOf())
    }

    private fun evaluate() {
        if (dead) return
        try {
            check()
        } catch (e: RuntimeException) {
            Osiris.error(this, "мост", e)
        }
    }

    private fun check() {
        if (!prefs.enabled && source != null) {
            handler.removeCallbacks(release)
            playSilence(false)
            release.run()
        }
        val all: List<MediaController> = if (!prefs.enabled) emptyList() else try {
            val mgr = getSystemService(MEDIA_SESSION_SERVICE) as MediaSessionManager
            mgr.getActiveSessions(ComponentName(this, SessionListenerService::class.java))
        } catch (e: SecurityException) {
            emptyList()
        }
        val allowed = prefs.allowedPackages()
        val players = all.filter {
            it.packageName != packageName && !it.packageName.startsWith("com.vivo.") &&
                (prefs.acceptAnySource || it.packageName in allowed)
        }
        watch(players)

        val best = players
            .filter { it.metadata != null || isPlaying(it) }
            .maxWithOrNull(
                compareBy<MediaController> { isPlaying(it) }
                    .thenBy { it.sessionToken == source?.sessionToken }
            )
        if (best == null) {
            playSilence(false)
            if (source != null && !waiting) {
                waiting = true
                handler.postDelayed(release, 5000)
            }
            return
        }
        handler.removeCallbacks(release)
        waiting = false
        if (source?.sessionToken != best.sessionToken) {
            EventLog.add(this, "подключён " + best.packageName)
            shown = ""
        }
        source = best
        prefs.lastSource = best.packageName
        publish(best)
    }

    /** Следим за всеми плеерами: трек может начаться позже, чем появилась сессия. */
    private fun watch(players: List<MediaController>) {
        val tokens = players.map { it.sessionToken }.toSet()
        watched.keys.filter { it !in tokens }.forEach { token ->
            watched.remove(token)?.let { it.first.unregisterCallback(it.second) }
        }
        for (player in players) {
            if (watched.containsKey(player.sessionToken)) continue
            val callback = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) { handler.post(update) }
                override fun onPlaybackStateChanged(state: PlaybackState?) { handler.post(update) }
                override fun onSessionDestroyed() { handler.post(update) }
            }
            player.registerCallback(callback, handler)
            watched[player.sessionToken] = player to callback
        }
    }

    private fun isPlaying(c: MediaController) = c.playbackState?.state == PlaybackState.STATE_PLAYING

    private fun publish(src: MediaController) {
        val md = src.metadata
        val ps = src.playbackState
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Воспроизведение"
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: KnownSources.titleOf(src.packageName)
        val art: Bitmap? = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val state = ps?.state ?: PlaybackState.STATE_PAUSED
        val artUrl = listOf(
            MediaMetadata.METADATA_KEY_ALBUM_ART_URI,
            MediaMetadata.METADATA_KEY_ART_URI,
            MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI
        ).mapNotNull { md?.getString(it) }.firstOrNull { it.startsWith("https://") }
            ?: findCover(
                md?.getString(MediaMetadata.METADATA_KEY_ARTIST),
                md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            )
        val key = listOf(title, artist, art != null, artUrl, state, ps?.position, ps?.lastPositionUpdateTime,
            md?.getLong(MediaMetadata.METADATA_KEY_DURATION)).joinToString("|")
        if (Osiris.isOnScreen(this, src.packageName)) {
            if (!hidden) {
                hidden = true
                // Мягкого отключения островку мало: гасим звук, состояние и данные трека
                playSilence(false)
                session.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_NONE, 0L, 0f).build())
                session.setMetadata(null)
                session.isActive = false
                foreground(idle("Плеер открыт, островок свёрнут"))
                EventLog.add(this, "островок свёрнут: плеер на экране")
            }
            return
        }
        if (hidden) {
            hidden = false
            shown = ""
            EventLog.add(this, "островок возвращён")
        }
        playSilence(state == PlaybackState.STATE_PLAYING)
        if (key == shown) return
        if (!shown.contains("|$state|")) EventLog.add(this, "состояние плеера: $state")
        shown = key

        if (md != null) {
            val out = MediaMetadata.Builder(md)
            if (artUrl != null) out.putString("com.spotify.music.extra.ART_HTTPS_URI", artUrl)
            if (art != null) out.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
            session.setMetadata(out.build())
        }
        val controls = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        val builder = if (ps != null) PlaybackState.Builder(ps).setActions(ps.actions or controls)
        else PlaybackState.Builder().setState(state, 0L, 1f).setActions(controls)
        session.setPlaybackState(builder.build())
        packageManager.getLaunchIntentForPackage(src.packageName)?.let {
            session.setSessionActivity(PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_IMMUTABLE))
        }
        // Активируем только после того, как данные уже заполнены
        session.isActive = true
        foreground(media(title, artist, art, src.packageName))
    }

    /** Ссылка на обложку из каталога Apple. Пустая строка: ищем или не нашли. */
    private fun findCover(artist: String?, title: String?): String? {
        if (artist.isNullOrBlank() || title.isNullOrBlank()) return null
        val id = "$artist|$title"
        covers[id]?.let { return it.ifEmpty { null } }
        if (covers.size > 100) covers.clear()
        covers[id] = ""
        Thread {
            var found: String? = null
            var failed = false
            try {
                val term = URLEncoder.encode("$artist $title", "UTF-8")
                val link = URL("https://itunes.apple.com/search?entity=song&limit=10&country=RU&term=$term")
                val conn = link.openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                val items = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    .getJSONArray("results")
                val wanted = artist.lowercase().split(",", "&", " feat", " ft.")[0].trim()
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    if (item.optString("artistName").lowercase().contains(wanted)) {
                        found = item.optString("artworkUrl100").replace("100x100bb", "600x600bb")
                        break
                    }
                }
            } catch (e: Exception) {
                failed = true
                handler.post { EventLog.add(this, "поиск обложки не удался: " + e.javaClass.simpleName) }
            }
            handler.post {
                if (failed) {
                    handler.postDelayed({ covers.remove(id) }, 15000)
                } else {
                    covers[id] = found ?: ""
                    EventLog.add(this, if (found.isNullOrEmpty()) "обложка в каталоге не найдена" else "обложка найдена")
                    shown = ""
                    evaluate()
                }
            }
        }.start()
        return null
    }

    /** Беззвучная дорожка без захвата аудиофокуса: система видит, что мост «играет». */
    private fun playSilence(on: Boolean) {
        if (!on) {
            silence?.release()
            silence = null
            return
        }
        silence?.let {
            if (it.playState == AudioTrack.PLAYSTATE_PLAYING) return
            it.release()
            silence = null
            Osiris.count(this, "repairs")
        }
        try {
            val frames = 8000
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(8000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(frames * 2)
                .build()
            track.write(ShortArray(frames), 0, frames)
            track.setLoopPoints(0, frames, -1)
            track.play()
            silence = track
        } catch (e: Exception) {
            EventLog.add(this, "тишина не запустилась: " + e.message)
        }
    }

    private fun foreground(n: Notification) {
        current = n
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: IllegalStateException) {
            EventLog.add(this, "система не дала работать в фоне")
        }
    }

    private fun base(title: String, text: String): NotificationCompat.Builder {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
    }

    private fun idle(text: String): Notification = base(getString(R.string.app_name), text).build()

    private fun media(title: String, artist: String, art: Bitmap?, player: String): Notification =
        base(title, artist)
            .apply {
                packageManager.getLaunchIntentForPackage(player)?.let {
                    setContentIntent(PendingIntent.getActivity(this@BridgePlaybackService, 2, it,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                }
            }
            .setLargeIcon(art)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setStyle(MediaStyle().setMediaSession(MediaSessionCompat.Token.fromToken(session.sessionToken)))
            .build()

    companion object {
        const val CHANNEL_ID = "origin_bridge"
        const val NOTIF_ID = 42
        const val ACTION_REFRESH = "dev.originbridge.REFRESH"

        @Volatile
        private var instance: BridgePlaybackService? = null

        fun start(context: Context, action: String = ACTION_REFRESH) {
            try {
                context.startForegroundService(
                    Intent(context, BridgePlaybackService::class.java).setAction(action)
                )
            } catch (e: IllegalStateException) {
                EventLog.add(context, "система не дала запустить службу")
            }
        }

        fun onSessionsUpdated(context: Context, controllers: List<MediaController>) {
            val running = instance
            if (running != null) running.handler.post(running.update) else start(context)
        }

        fun refresh(context: Context) = start(context)
    }
}
