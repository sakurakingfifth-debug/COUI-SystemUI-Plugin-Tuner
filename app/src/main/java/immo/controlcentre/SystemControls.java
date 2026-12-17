package immo.controlcentre;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import java.util.List;
import java.util.function.Consumer;

final class SystemControls {
    static final String MEDIA_SPEC = "innerFake_media";
    static final String SLIDER_SPEC = "innerFake_brightness_volume";

    static class Media implements TileSource {
        private static final List<TileLayout.Span> SIZES = List.of(
                TileLayout.Span.SMALL, TileLayout.Span.WIDE, TileLayout.Span.LARGE,
                TileLayout.Span.FULL_WIDE, TileLayout.Span.FULL_LARGE);
        private final Context context;
        private final MediaSessionManager sessions;
        private final AudioManager audio;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final MediaSessionManager.OnActiveSessionsChangedListener sessionListener = this::select;
        private final MediaController.Callback callback = new MediaController.Callback() {
            @Override public void onPlaybackStateChanged(PlaybackState state) { update(); }
            @Override public void onMetadataChanged(MediaMetadata metadata) { update(); }
            @Override public void onSessionDestroyed() { refresh(); }
        };
        private Consumer<State> observer;
        private MediaController media;
        private boolean registered;
        private boolean playing;

        Media(Context context) {
            this.context = context;
            sessions = context.getSystemService(MediaSessionManager.class);
            audio = context.getSystemService(AudioManager.class);
        }

        @Override public String id() { return MEDIA_SPEC; }
        @Override public TileLayout.Span defaultSize() { return TileLayout.Span.LARGE; }
        @Override public TileLayout.Span allowedSize(TileLayout.Span proposed) {
            return proposed.equals(TileLayout.Span.TALL) ? TileLayout.Span.SMALL : proposed;
        }
        @Override public List<TileLayout.Span> resizeSizes() { return SIZES; }

        @Override public void start(Consumer<State> observer) {
            this.observer = observer;
            try {
                sessions.addOnActiveSessionsChangedListener(sessionListener, null, main);
                registered = true;
            } catch (RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Media session listener unavailable", error);
            }
            refresh();
        }

        @Override public void stop() {
            observer = null;
            if (registered) sessions.removeOnActiveSessionsChangedListener(sessionListener);
            registered = false;
            select(List.of());
        }

        private void refresh() {
            if (observer == null) return;
            try {
                select(sessions.getActiveSessions(null));
            } catch (RuntimeException error) {
                update();
            }
        }

        private void select(List<MediaController> controllers) {
            if (media != null) media.unregisterCallback(callback);
            media = controllers == null || controllers.isEmpty() ? null : controllers.get(0);
            if (media != null) media.registerCallback(callback, main);
            update();
        }

        private void update() {
            if (observer == null) return;
            PlaybackState state = media == null ? null : media.getPlaybackState();
            MediaMetadata metadata = media == null ? null : media.getMetadata();
            playing = state != null && state.getState() == PlaybackState.STATE_PLAYING;
            String title = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = metadata == null ? null : metadata.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (title == null || title.isBlank()) title = NativeTile.localized(context, "Media", "Плеер");
            if (artist == null || artist.isBlank()) artist = playing
                    ? NativeTile.localized(context, "Playing", "Воспроизведение")
                    : NativeTile.localized(context, "Not playing", "Нет воспроизведения");
            observer.accept(new State(title, artist, null, playing ? "Ⅱ" : "▶",
                    0xff2869b7, playing ? 2 : 1, false, false));
        }

        @Override public void click(View view) {
            if (media != null) {
                if (playing) media.getTransportControls().pause();
                else media.getTransportControls().play();
                return;
            }
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        }
    }
}

