package com.duo.remote.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import com.duo.remote.MainActivity
import com.duo.remote.R
import com.duo.remote.core.DuoClientHolder
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.TrackInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Pure catalog helper used by [DuoMediaBrowserService] (Google Maps / Android Auto / Bluetooth)
 * and verified directly by JVM unit tests.
 */
object DuoMediaBrowseCatalog {
    const val ROOT_ID = "duo_music_root"
    const val RECENT_ROOT_ID = "duo_music_recent"
    const val PLACEHOLDER_ID = "duo_placeholder_open"

    fun encodeMediaId(track: TrackInfo): String = "${track.source}:${track.id}"

    fun findByMediaId(tracks: List<TrackInfo>, mediaId: String?): TrackInfo? {
        if (mediaId.isNullOrBlank()) return null
        val sep = mediaId.indexOf(':')
        if (sep > 0) {
            val src = mediaId.substring(0, sep)
            val id = mediaId.substring(sep + 1)
            tracks.firstOrNull { it.source == src && it.id == id }?.let { return it }
        }
        return tracks.firstOrNull { it.id == mediaId }
    }

    fun searchTracks(tracks: List<TrackInfo>, query: String?): List<TrackInfo> {
        val q = query?.trim()?.lowercase().orEmpty()
        if (q.isEmpty()) return tracks.take(50)
        return tracks.filter {
            it.title.lowercase().contains(q) ||
                it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }.take(50)
    }

    fun formatVolumeSubtitle(volumePct: Int, muted: Boolean): String {
        val pct = volumePct.coerceIn(0, 100)
        return if (muted || pct == 0) {
            "Đã tắt tiếng (0%)"
        } else {
            "Âm lượng: $pct%"
        }
    }

    fun buildSubtitle(track: TrackInfo): String {
        val artist = track.artist.ifBlank { "DUO Studio" }
        val badge = track.formatBadge.ifBlank { "" }
        return if (badge.isNotBlank()) "$artist · $badge" else artist
    }
}

/**
 * Official Android MediaBrowserServiceCompat + MediaSessionCompat for DUO:
 * 1. Registers DUO in Google Maps "Default media app" picker & navigation media controls
 *    (as well as Android Auto, Bluetooth head units & steering-wheel controls).
 * 2. Shows lockscreen + notification-shade Music Controls (Previous, Play/Pause, Next,
 *    Volume Down, Volume Up, Mute/Unmute) whenever Host is playing music.
 */
class DuoMediaBrowserService : MediaBrowserServiceCompat() {

    companion object {
        private const val TAG = "DuoMediaBrowser"
        const val CHANNEL_ID = "duo_music_playback_v1"
        const val VOLUME_CHANNEL_ID = "duo_music_volume_bar_v1"
        const val NOTIF_ID_MEDIA = 1988
        const val NOTIF_ID_VOLUME = 1989

        const val ACTION_SYNC = "com.duo.remote.media.ACTION_SYNC"
        const val ACTION_PLAY_PAUSE = "com.duo.remote.media.ACTION_PLAY_PAUSE"
        const val ACTION_PREV = "com.duo.remote.media.ACTION_PREV"
        const val ACTION_NEXT = "com.duo.remote.media.ACTION_NEXT"
        const val ACTION_VOL_DOWN = "com.duo.remote.media.ACTION_VOL_DOWN"
        const val ACTION_VOL_UP = "com.duo.remote.media.ACTION_VOL_UP"
        const val ACTION_MUTE_TOGGLE = "com.duo.remote.media.ACTION_MUTE_TOGGLE"
        const val ACTION_STOP = "com.duo.remote.media.ACTION_STOP"

        const val CUSTOM_VOL_DOWN = "com.duo.remote.media.CUSTOM_VOL_DOWN"
        const val CUSTOM_VOL_UP = "com.duo.remote.media.CUSTOM_VOL_UP"
        const val CUSTOM_MUTE_TOGGLE = "com.duo.remote.media.CUSTOM_MUTE_TOGGLE"

        private const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        private const val CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        private const val CONTENT_STYLE_LIST_ITEM_HINT_VALUE = 1

        @Volatile
        private var instance: DuoMediaBrowserService? = null

        @Volatile
        private var lastNotifiedTrackKey: String = ""

        @Volatile
        private var lastNotifiedPlaying: Boolean = false

        @Volatile
        private var lastNotifiedVolPct: Int = -1

        @Volatile
        private var lastNotifiedMuted: Boolean = false

        @Volatile
        private var lastNotifiedPosBucket: Int = -1

        fun syncFromState(context: Context, state: DuoUiState) {
            val track = state.currentTrack
            val liveAudio = state.liveAudioDirection != "off"
            val active = track != null || liveAudio
            val appCtx = context.applicationContext
            if (!active) {
                if (instance != null) {
                    val stopIntent = Intent(appCtx, DuoMediaBrowserService::class.java).apply {
                        action = ACTION_STOP
                    }
                    runCatching { appCtx.startService(stopIntent) }
                }
                lastNotifiedTrackKey = ""
                lastNotifiedPlaying = false
                return
            }

            val isNowPlaying = state.musicPlaying || liveAudio
            val trackKey = track?.let { "${it.source}:${it.id}:${it.title}" } ?: "live:${state.liveAudioDirection}"
            val volPct = state.localSystemVolumePct.coerceIn(0, 100)
            val muted = volPct == 0
            val posBucket = (state.musicPositionMs / 3000)

            val inst = instance
            if (inst != null) {
                if (trackKey != lastNotifiedTrackKey ||
                    isNowPlaying != lastNotifiedPlaying ||
                    volPct != lastNotifiedVolPct ||
                    muted != lastNotifiedMuted ||
                    posBucket != lastNotifiedPosBucket
                ) {
                    lastNotifiedTrackKey = trackKey
                    lastNotifiedPlaying = isNowPlaying
                    lastNotifiedVolPct = volPct
                    lastNotifiedMuted = muted
                    lastNotifiedPosBucket = posBucket
                    inst.refreshFromClientState()
                }
                return
            }

            // Start the service only when music/audio is actively playing
            if (isNowPlaying) {
                lastNotifiedTrackKey = trackKey
                lastNotifiedPlaying = true
                lastNotifiedVolPct = volPct
                lastNotifiedMuted = muted
                lastNotifiedPosBucket = posBucket
                val intent = Intent(appCtx, DuoMediaBrowserService::class.java).apply {
                    action = ACTION_SYNC
                }
                runCatching { ContextCompat.startForegroundService(appCtx, intent) }
            }
        }

        fun notifyLibraryChanged() {
            instance?.let { svc ->
                runCatching {
                    svc.notifyChildrenChanged(DuoMediaBrowseCatalog.ROOT_ID)
                    svc.notifyChildrenChanged(DuoMediaBrowseCatalog.RECENT_ROOT_ID)
                }
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var mediaSession: MediaSessionCompat
    private var artworkBitmap: Bitmap? = null
    private var inForeground = false
    private var volumeReceiverRegistered = false

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == "android.media.VOLUME_CHANGED_ACTION") {
                val client = runCatching { DuoClientHolder.get(applicationContext) }.getOrNull() ?: return
                val pct = client.readLocalSystemVolumePct()
                client.syncLocalVolumePctFromSystem(pct)
                refreshFromClientState()
            }
        }
    }

    private val sessionCallback = object : MediaSessionCompat.Callback() {
        override fun onPlay() {
            val client = DuoClientHolder.get(applicationContext)
            val st = client.state.value
            if (st.currentTrack == null) {
                val all = client.getAllMusicTracks()
                if (all.isNotEmpty()) {
                    client.playTrackSyncedFromUi(all.first())
                } else {
                    serviceScope.launch {
                        runCatching { client.refreshAndroidMusicLibrary() }
                        val scanned = client.getAllMusicTracks()
                        if (scanned.isNotEmpty()) {
                            client.playTrackSyncedFromUi(scanned.first())
                        }
                    }
                }
            } else if (!st.musicPlaying) {
                client.toggleMusicPlayPause()
            }
            refreshFromClientState()
        }

        override fun onPause() {
            val client = DuoClientHolder.get(applicationContext)
            if (client.state.value.musicPlaying) {
                client.toggleMusicPlayPause()
            }
            refreshFromClientState()
        }

        override fun onSkipToNext() {
            val client = DuoClientHolder.get(applicationContext)
            client.skipTrack(+1)
            refreshFromClientState()
        }

        override fun onSkipToPrevious() {
            val client = DuoClientHolder.get(applicationContext)
            client.skipTrack(-1)
            refreshFromClientState()
        }

        override fun onStop() {
            val client = DuoClientHolder.get(applicationContext)
            if (client.state.value.musicPlaying) {
                client.toggleMusicPlayPause()
            }
            dismissNotifications(stopSelfToo = true)
        }

        override fun onSeekTo(pos: Long) {
            val client = DuoClientHolder.get(applicationContext)
            client.seekMusicFromControl(pos.toInt().coerceAtLeast(0))
            refreshFromClientState()
        }

        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            val client = DuoClientHolder.get(applicationContext)
            if (mediaId == DuoMediaBrowseCatalog.PLACEHOLDER_ID) {
                openDuoMusicTab()
                return
            }
            val match = DuoMediaBrowseCatalog.findByMediaId(client.getAllMusicTracks(), mediaId)
            if (match != null) {
                client.playTrackSyncedFromUi(match)
                refreshFromClientState()
            } else {
                onPlay()
            }
        }

        override fun onPlayFromSearch(query: String?, extras: Bundle?) {
            val client = DuoClientHolder.get(applicationContext)
            val hits = DuoMediaBrowseCatalog.searchTracks(client.getAllMusicTracks(), query)
            if (hits.isNotEmpty()) {
                client.playTrackSyncedFromUi(hits.first())
                refreshFromClientState()
            } else {
                onPlay()
            }
        }

        override fun onCustomAction(action: String?, extras: Bundle?) {
            val client = DuoClientHolder.get(applicationContext)
            when (action) {
                CUSTOM_VOL_DOWN -> client.adjustMusicVolumeStep(-1)
                CUSTOM_VOL_UP -> client.adjustMusicVolumeStep(+1)
                CUSTOM_MUTE_TOGGLE -> client.toggleLocalMusicMute()
            }
            refreshFromClientState()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannels()

        artworkBitmap = runCatching {
            BitmapFactory.decodeResource(resources, R.mipmap.ic_launcher)
        }.getOrNull()

        val mediaButtonIntent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            setClass(applicationContext, MediaButtonReceiver::class.java)
        }
        val mbrPending = PendingIntent.getBroadcast(
            applicationContext,
            19880,
            mediaButtonIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSessionCompat(this, "DuoMediaSession", null, mbrPending).apply {
            setSessionActivity(createOpenMusicPendingIntent())
            setCallback(sessionCallback)
            isActive = true
        }
        sessionToken = mediaSession.sessionToken

        runCatching {
            val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(volumeReceiver, filter, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(volumeReceiver, filter)
            }
            volumeReceiverRegistered = true
        }

        // Seed initial PlaybackState & Metadata immediately so Google Maps sees an active controller
        refreshFromClientState(postNotification = false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            MediaButtonReceiver.handleIntent(mediaSession, intent)
            val client = DuoClientHolder.get(applicationContext)
            when (intent.action) {
                ACTION_PLAY_PAUSE -> {
                    if (client.state.value.currentTrack == null) {
                        sessionCallback.onPlay()
                    } else {
                        client.toggleMusicPlayPause()
                        refreshFromClientState()
                    }
                }
                ACTION_PREV -> {
                    client.skipTrack(-1)
                    refreshFromClientState()
                }
                ACTION_NEXT -> {
                    client.skipTrack(+1)
                    refreshFromClientState()
                }
                ACTION_VOL_DOWN -> {
                    client.adjustMusicVolumeStep(-1)
                    refreshFromClientState()
                }
                ACTION_VOL_UP -> {
                    client.adjustMusicVolumeStep(+1)
                    refreshFromClientState()
                }
                ACTION_MUTE_TOGGLE -> {
                    client.toggleLocalMusicMute()
                    refreshFromClientState()
                }
                ACTION_STOP -> {
                    dismissNotifications(stopSelfToo = true)
                    return START_NOT_STICKY
                }
                ACTION_SYNC, null -> {
                    refreshFromClientState()
                }
            }
        } else {
            refreshFromClientState()
        }
        return START_STICKY
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?
    ): BrowserRoot {
        Log.i(TAG, "MediaBrowser client connected: $clientPackageName (uid=$clientUid)")
        val extras = Bundle().apply {
            putBoolean(CONTENT_STYLE_SUPPORTED, true)
            putInt(CONTENT_STYLE_BROWSABLE_HINT, CONTENT_STYLE_LIST_ITEM_HINT_VALUE)
            putInt(CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_LIST_ITEM_HINT_VALUE)
            putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
        }
        val isRecent = rootHints?.getBoolean(BrowserRoot.EXTRA_RECENT) == true
        return BrowserRoot(
            if (isRecent) DuoMediaBrowseCatalog.RECENT_ROOT_ID else DuoMediaBrowseCatalog.ROOT_ID,
            extras
        )
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>
    ) {
        val client = DuoClientHolder.get(applicationContext)
        val existing = client.getAllMusicTracks()
        if (existing.isNotEmpty()) {
            result.sendResult(buildMediaItems(parentId, existing, client.state.value.currentTrack))
            return
        }
        // Detach and scan local device audio lazily so Google Maps gets real playable tracks
        result.detach()
        serviceScope.launch {
            runCatching { client.refreshAndroidMusicLibrary() }
            val tracks = client.getAllMusicTracks()
            result.sendResult(buildMediaItems(parentId, tracks, client.state.value.currentTrack))
        }
    }

    override fun onSearch(
        query: String,
        extras: Bundle?,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>
    ) {
        val client = DuoClientHolder.get(applicationContext)
        val matches = DuoMediaBrowseCatalog.searchTracks(client.getAllMusicTracks(), query)
        result.sendResult(buildMediaItems(DuoMediaBrowseCatalog.ROOT_ID, matches, null))
    }

    override fun onDestroy() {
        instance = null
        if (volumeReceiverRegistered) {
            runCatching { unregisterReceiver(volumeReceiver) }
            volumeReceiverRegistered = false
        }
        mainHandler.removeCallbacksAndMessages(null)
        serviceScope.cancel()
        runCatching {
            mediaSession.isActive = false
            mediaSession.release()
        }
        cancelVolumeNotification()
        super.onDestroy()
    }

    private fun buildMediaItems(
        parentId: String,
        tracks: List<TrackInfo>,
        currentTrack: TrackInfo?
    ): MutableList<MediaBrowserCompat.MediaItem> {
        val list = mutableListOf<MediaBrowserCompat.MediaItem>()
        if (parentId == DuoMediaBrowseCatalog.RECENT_ROOT_ID && currentTrack != null) {
            list.add(toMediaItem(currentTrack))
            return list
        }
        val slice = tracks.take(100)
        if (slice.isEmpty()) {
            val desc = MediaDescriptionCompat.Builder()
                .setMediaId(DuoMediaBrowseCatalog.PLACEHOLDER_ID)
                .setTitle("DUO Music")
                .setSubtitle("Mở DUO để phát nhạc đồng bộ đa phòng")
                .setIconBitmap(artworkBitmap)
                .build()
            list.add(MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE))
            return list
        }
        slice.forEach { list.add(toMediaItem(it)) }
        return list
    }

    private fun toMediaItem(track: TrackInfo): MediaBrowserCompat.MediaItem {
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(DuoMediaBrowseCatalog.encodeMediaId(track))
            .setTitle(track.title.ifBlank { "DUO Track" })
            .setSubtitle(DuoMediaBrowseCatalog.buildSubtitle(track))
            .setDescription(track.album.ifBlank { "DUO Hi-Res" })
            .setIconBitmap(artworkBitmap)
            .build()
        return MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
    }

    fun refreshFromClientState(postNotification: Boolean = true) {
        mainHandler.post {
            val client = runCatching { DuoClientHolder.get(applicationContext) }.getOrNull() ?: return@post
            val st = client.state.value
            val track = st.currentTrack
            val liveAudio = st.liveAudioDirection != "off"
            val isPlaying = (st.musicPlaying && track != null) || liveAudio
            val volPct = client.readLocalSystemVolumePct()
            val isMuted = volPct == 0

            val title = track?.title?.ifBlank { "DUO Music" }
                ?: if (liveAudio) "DUO Âm thanh trực tiếp" else "DUO Music"
            val artist = track?.let { DuoMediaBrowseCatalog.buildSubtitle(it) }
                ?: if (liveAudio) "Đang phát đồng bộ từ ${st.hostName}" else "Sẵn sàng phát nhạc đa phòng"
            val album = track?.album?.ifBlank { "DUO Remote Audio" } ?: "DUO Remote Audio"
            val durationMs = maxOf(st.musicDurationMs.toLong(), track?.durationMs ?: 0L).coerceAtLeast(0L)
            val posMs = st.musicPositionMs.coerceAtLeast(0).toLong()

            val metaBuilder = MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, track?.let { DuoMediaBrowseCatalog.encodeMediaId(it) } ?: DuoMediaBrowseCatalog.PLACEHOLDER_ID)
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, durationMs)
            artworkBitmap?.let { bmp ->
                metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
                metaBuilder.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bmp)
            }
            mediaSession.setMetadata(metaBuilder.build())

            val pbState = when {
                isPlaying -> PlaybackStateCompat.STATE_PLAYING
                track != null -> PlaybackStateCompat.STATE_PAUSED
                else -> PlaybackStateCompat.STATE_STOPPED
            }
            val actions = PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SEEK_TO or
                PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or
                PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH

            val pbBuilder = PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(pbState, posMs, if (isPlaying) 1.0f else 0.0f)
                .addCustomAction(
                    PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_VOL_DOWN,
                        "Giảm âm lượng",
                        R.drawable.ic_media_vol_down
                    ).build()
                )
                .addCustomAction(
                    PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_VOL_UP,
                        "Tăng âm lượng",
                        R.drawable.ic_media_vol_up
                    ).build()
                )
                .addCustomAction(
                    PlaybackStateCompat.CustomAction.Builder(
                        CUSTOM_MUTE_TOGGLE,
                        if (isMuted) "Bật tiếng" else "Tắt tiếng",
                        if (isMuted) R.drawable.ic_media_vol_up else R.drawable.ic_media_vol_mute
                    ).build()
                )
            mediaSession.setPlaybackState(pbBuilder.build())
            mediaSession.isActive = true

            if (!postNotification || (track == null && !liveAudio)) return@post

            val mediaNotif = buildMediaStyleNotification(title, artist, isPlaying, volPct, isMuted)
            val volNotif = buildVolumeControlNotification(title, volPct, isMuted, isPlaying)
            val nm = getSystemService(NotificationManager::class.java)

            if (isPlaying) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIF_ID_MEDIA,
                            mediaNotif,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                        )
                    } else {
                        startForeground(NOTIF_ID_MEDIA, mediaNotif)
                    }
                    inForeground = true
                }.onFailure {
                    nm?.notify(NOTIF_ID_MEDIA, mediaNotif)
                }
            } else {
                if (inForeground) {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            stopForeground(STOP_FOREGROUND_DETACH)
                        } else {
                            @Suppress("DEPRECATION")
                            stopForeground(false)
                        }
                    }
                    inForeground = false
                }
                nm?.notify(NOTIF_ID_MEDIA, mediaNotif)
            }
            nm?.notify(NOTIF_ID_VOLUME, volNotif)
        }
    }

    private fun buildMediaStyleNotification(
        title: String,
        artist: String,
        isPlaying: Boolean,
        volPct: Int,
        isMuted: Boolean
    ): Notification {
        val playPauseIcon = if (isPlaying) R.drawable.ic_media_pause else R.drawable.ic_media_play
        val playPauseLabel = if (isPlaying) "Tạm dừng" else "Phát"
        val volSummary = DuoMediaBrowseCatalog.formatVolumeSubtitle(volPct, isMuted)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_duo_music_note)
            .setLargeIcon(artworkBitmap)
            .setContentTitle(title)
            .setContentText("$artist · $volSummary")
            .setSubText("DUO Music")
            .setContentIntent(createOpenMusicPendingIntent())
            .setDeleteIntent(createServicePendingIntent(ACTION_STOP, 19889))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying)
            .setShowWhen(false)
            // 5 MediaStyle actions (Android SystemUI hard-limit is 5):
            // [0] Prev, [1] Play/Pause, [2] Next, [3] Vol-, [4] Vol+
            .addAction(R.drawable.ic_media_prev, "Lùi bài", createServicePendingIntent(ACTION_PREV, 19881))
            .addAction(playPauseIcon, playPauseLabel, createServicePendingIntent(ACTION_PLAY_PAUSE, 19882))
            .addAction(R.drawable.ic_media_next, "Chuyển bài", createServicePendingIntent(ACTION_NEXT, 19883))
            .addAction(R.drawable.ic_media_vol_down, "Giảm âm lượng", createServicePendingIntent(ACTION_VOL_DOWN, 19884))
            .addAction(R.drawable.ic_media_vol_up, "Tăng âm lượng", createServicePendingIntent(ACTION_VOL_UP, 19885))
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun buildVolumeControlNotification(
        title: String,
        volPct: Int,
        isMuted: Boolean,
        isPlaying: Boolean
    ): Notification {
        val views = RemoteViews(packageName, R.layout.notif_duo_music_volume).apply {
            setTextViewText(R.id.duo_vol_track_title, title)
            setTextViewText(R.id.duo_vol_status, DuoMediaBrowseCatalog.formatVolumeSubtitle(volPct, isMuted))
            setImageViewResource(
                R.id.duo_btn_vol_mute,
                if (isMuted) R.drawable.ic_media_vol_up else R.drawable.ic_media_vol_mute
            )
            setInt(
                R.id.duo_btn_vol_mute,
                "setBackgroundColor",
                if (isMuted) 0xFFEA6526.toInt() else 0xFF282830.toInt()
            )
            setOnClickPendingIntent(R.id.duo_btn_vol_down, createServicePendingIntent(ACTION_VOL_DOWN, 19891))
            setOnClickPendingIntent(R.id.duo_btn_vol_up, createServicePendingIntent(ACTION_VOL_UP, 19892))
            setOnClickPendingIntent(R.id.duo_btn_vol_mute, createServicePendingIntent(ACTION_MUTE_TOGGLE, 19893))
        }

        return NotificationCompat.Builder(this, VOLUME_CHANNEL_ID)
            .setSmallIcon(if (isMuted) R.drawable.ic_media_vol_mute else R.drawable.ic_media_vol_up)
            .setContentTitle("Âm lượng DUO · $title")
            .setContentText(DuoMediaBrowseCatalog.formatVolumeSubtitle(volPct, isMuted))
            .setCustomContentView(views)
            .setCustomBigContentView(views)
            .setContentIntent(createOpenMusicPendingIntent())
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setOngoing(isPlaying)
            .setShowWhen(false)
            .build()
    }

    private fun dismissNotifications(stopSelfToo: Boolean) {
        mainHandler.post {
            if (inForeground) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    } else {
                        @Suppress("DEPRECATION")
                        stopForeground(true)
                    }
                }
                inForeground = false
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.cancel(NOTIF_ID_MEDIA)
            nm?.cancel(NOTIF_ID_VOLUME)
            if (stopSelfToo) {
                stopSelf()
            }
        }
    }

    private fun cancelVolumeNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID_VOLUME)
        }
    }

    private fun createServicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, DuoMediaBrowserService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createOpenMusicPendingIntent(): PendingIntent {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("open_tab", "music")
        }
        return PendingIntent.getActivity(
            this,
            19880,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openDuoMusicTab() {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("open_tab", "music")
        }
        runCatching { startActivity(openIntent) }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val musicCh = NotificationChannel(
                CHANNEL_ID,
                "DUO Trình phát nhạc",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hiển thị điều khiển nhạc DUO trên thanh thông báo và ngoài màn hình khóa"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val volCh = NotificationChannel(
                VOLUME_CHANNEL_ID,
                "DUO Âm lượng & Tắt tiếng nhanh",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Thanh tăng giảm âm lượng và tắt tiếng nhanh khi DUO phát nhạc"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(musicCh)
            nm.createNotificationChannel(volCh)
        }
    }
}
