package app.castbridge;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * What to cast: the chosen streams plus what the TV shows about the video.
 */
public final class MediaSpec {
    public final String id;
    public final StreamPicker.Selection streams;
    public final String title;
    public final String subtitle;
    public final String imageUrl;
    public final long durationMs;
    /** Where to start, in ms */
    public final long startPositionMs;
    /** Headers for downloading the streams (e.g. User-Agent) */
    public final Map<String, String> headers;

    public MediaSpec(String id, StreamPicker.Selection streams, String title, String subtitle, String imageUrl,
                     long durationMs, long startPositionMs, Map<String, String> headers) {
        this.id = id;
        this.streams = streams;
        this.title = title;
        this.subtitle = subtitle;
        this.imageUrl = imageUrl;
        this.durationMs = durationMs;
        this.startPositionMs = startPositionMs;
        this.headers = headers != null ? Collections.unmodifiableMap(new HashMap<>(headers)) : Collections.<String, String>emptyMap();
    }
}
