package com.sjr.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * The player itself: one MediaPlayer for the current track, a MediaSession so
 * the lock screen and other apps can control it, and a media notification
 * held up by a foreground service while something is playing.
 */
public class PlaybackService extends Service {

    private static final String TAG = "SjrMusic";
    private static final String CHANNEL_ID = "playback";
    private static final int NOTIF_ID = 1001;

    public static final String ACTION_CMD = "com.sjr.music.CMD";
    public static final String EXTRA_CMD = "cmd";

    /** The activity listens here for state changes and for "the track ended". */
    public interface Callback {
        void onPlaybackState();
        void onTrackCompleted();
    }

    static PlaybackService instance;

    private MediaPlayer player;
    private MediaSession session;
    private Callback callback;

    private String title = "";
    private String artist = "";
    private String album = "";
    private Bitmap art;
    private boolean prepared;
    private boolean playWhenReady;
    private boolean foreground;
    private float volume = 0.7f;

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("The track that is playing");
                ch.setShowBadge(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
        session = new MediaSession(this, "SJR Music");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { command("nexttrack"); }
            @Override public void onSkipToPrevious() { command("previoustrack"); }
            @Override public void onStop() { pause(); }
            @Override public void onSeekTo(long pos) { seekTo((int) pos); }
        });
        session.setActive(true);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CMD.equals(intent.getAction())) {
            command(intent.getStringExtra(EXTRA_CMD));
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (instance == this) { instance = null; }
        release();
        if (session != null) { session.release(); session = null; }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ api

    void setCallback(Callback c) { callback = c; }

    /** The notification's buttons and the lock screen both land here. */
    private void command(String cmd) {
        if (cmd == null) { return; }
        if ("toggle".equals(cmd)) {
            if (isPlaying()) { pause(); } else { resume(); }
            return;
        }
        MainActivity a = MainActivity.instance;
        if (a != null) { a.onMediaButton(cmd); }
    }

    void play(String uri, String t, String ar, String al, Bitmap artwork, float vol, boolean start) {
        release();
        title = t == null ? "" : t;
        artist = ar == null ? "" : ar;
        album = al == null ? "" : al;
        art = artwork;
        volume = vol;
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setDataSource(this, Uri.parse(uri));
            player.setVolume(volume, volume);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer mp) {
                    prepared = true;
                    if (playWhenReady) { mp.start(); }
                    publishState();
                    notifyState();
                }
            });
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer mp) {
                    if (callback != null) { callback.onTrackCompleted(); }
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer mp, int what, int extra) {
                    Log.w(TAG, "player error " + what + "/" + extra);
                    prepared = false;
                    notifyState();
                    return true;
                }
            });
            playWhenReady = start;
            prepared = false;
            player.prepareAsync();
            publishState();
            notifyState();
        } catch (Exception e) {
            Log.w(TAG, "play failed", e);
            player = null;
        }
    }

    void pause() {
        playWhenReady = false;
        if (player != null && prepared && player.isPlaying()) { player.pause(); }
        publishState();
        notifyState();
    }

    void resume() {
        playWhenReady = true;
        if (player != null && prepared) {
            player.start();
            publishState();
            notifyState();
        }
    }

    void stop() {
        playWhenReady = false;
        release();
        stopForeground(true);
        foreground = false;
        notifyState();
    }

    void seekTo(int ms) {
        if (player != null && prepared) {
            player.seekTo(ms);
            publishState();
            notifyState();
        }
    }

    void setVolume(float v) {
        volume = v;
        if (player != null) { player.setVolume(v, v); }
    }

    boolean isPlaying() { return player != null && prepared && player.isPlaying(); }

    int getPosition() { return player != null && prepared ? player.getCurrentPosition() : 0; }

    int getDuration() { return player != null && prepared ? player.getDuration() : 0; }

    boolean hasTrack() { return player != null; }

    void release() {
        if (player != null) {
            try { player.reset(); } catch (Exception ignored) { }
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
        prepared = false;
    }

    // ------------------------------------------------------------------ session + notification

    private void publishState() {
        if (session == null) { return; }
        MediaMetadata.Builder md = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, album);
        if (art != null) {
            md.putBitmap(MediaMetadata.METADATA_KEY_ART, art);
            md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
        }
        long dur = getDuration();
        if (dur > 0) { md.putLong(MediaMetadata.METADATA_KEY_DURATION, dur); }
        session.setMetadata(md.build());
        android.util.Log.d(TAG, "session state=" + (isPlaying() ? "PLAYING" : "PAUSED")
                + " pos=" + getPosition() + " dur=" + dur);
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        getPosition(), isPlaying() ? 1f : 0f)
                .build());
    }

    private void notifyState() {
        // the notification carries the play/pause icon, so it has to be rebuilt
        // on every change, not only when a track starts
        if (foreground || isPlaying()) { showNotification(); }
        if (callback != null) { callback.onPlaybackState(); }
    }

    /** The media notification; started as a foreground service on the first call. */
    void showNotification() {
        if (player == null) { return; }
        try {
            Notification n = build();
            if (!foreground) {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIF_ID, n);
                }
                foreground = true;
            } else {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) { nm.notify(NOTIF_ID, n); }
            }
        } catch (Exception e) {
            Log.w(TAG, "notification failed", e);
        }
    }

    private Notification.Action action(int icon, String label, String cmd) {
        Intent i = new Intent(this, PlaybackService.class)
                .setAction(ACTION_CMD)
                .putExtra(EXTRA_CMD, cmd);
        PendingIntent pi = PendingIntent.getService(this, cmd.hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, pi).build();
    }

    private Notification build() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        b.setSmallIcon(R.drawable.ic_stat_note)
                .setContentTitle(title.isEmpty() ? "SJR Music" : title)
                .setContentText(artist)
                .setContentIntent(content)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(isPlaying())
                .setShowWhen(false);

        if (art != null) { b.setLargeIcon(art); }

        b.addAction(action(R.drawable.ic_stat_prev, "Previous", "previoustrack"));
        b.addAction(isPlaying()
                ? action(R.drawable.ic_stat_pause, "Pause", "toggle")
                : action(R.drawable.ic_stat_play, "Play", "toggle"));
        b.addAction(action(R.drawable.ic_stat_next, "Next", "nexttrack"));

        Notification.MediaStyle style = new Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2);
        if (session != null) { style.setMediaSession(session.getSessionToken()); }
        b.setStyle(style);
        return b.build();
    }
}
