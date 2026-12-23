package app.castbridge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What to cast: every stream the video offers (the ones to send are picked once the device, and so its quality
 * favourite, is known), plus what the TV shows about the video.
 */
public final class MediaSpec {
    public final String id;
    /** All adaptive (separate video / audio) streams of the video */
    public final List<StreamCandidate> adaptive;
    /** All single-file streams of the video */
    public final List<StreamCandidate> progressive;
    /** The streams to send: null until picked for a device */
    public final StreamPicker.Selection streams;
    public final String title;
    public final String subtitle;
    public final String imageUrl;
    public final long durationMs;
    /** Where to start, in ms */
    public final long startPositionMs;
    /** Headers for downloading the streams (e.g. User-Agent) */
    public final Map<String, String> headers;
    /** Subtitle tracks the TV can show */
    public final List<Caption> captions;

    public MediaSpec(String id, List<StreamCandidate> adaptive, List<StreamCandidate> progressive, String title,
                     String subtitle, String imageUrl, long durationMs, long startPositionMs, Map<String, String> headers) {
        this(id, adaptive, progressive, null, title, subtitle, imageUrl, durationMs, startPositionMs, headers, null);
    }

    private MediaSpec(String id, List<StreamCandidate> adaptive, List<StreamCandidate> progressive,
                      StreamPicker.Selection streams, String title, String subtitle, String imageUrl, long durationMs,
                      long startPositionMs, Map<String, String> headers, List<Caption> captions) {
        this.id = id;
        this.adaptive = adaptive != null ? Collections.unmodifiableList(new ArrayList<>(adaptive)) : Collections.<StreamCandidate>emptyList();
        this.progressive = progressive != null ? Collections.unmodifiableList(new ArrayList<>(progressive)) : Collections.<StreamCandidate>emptyList();
        this.streams = streams;
        this.title = title;
        this.subtitle = subtitle;
        this.imageUrl = imageUrl;
        this.durationMs = durationMs;
        this.startPositionMs = startPositionMs;
        this.headers = headers != null ? Collections.unmodifiableMap(new HashMap<>(headers)) : Collections.<String, String>emptyMap();
        this.captions = captions != null ? Collections.unmodifiableList(new ArrayList<>(captions)) : Collections.<Caption>emptyList();
    }

    /** The same video with its subtitle tracks */
    public MediaSpec withCaptions(List<Caption> captions) {
        return new MediaSpec(id, adaptive, progressive, streams, title, subtitle, imageUrl, durationMs, startPositionMs, headers, captions);
    }

    /** The same video with the streams picked for a quality favourite */
    public MediaSpec pickedFor(QualityPreset preset) {
        return new MediaSpec(id, adaptive, progressive, StreamPicker.pick(adaptive, progressive, preset), title, subtitle,
                imageUrl, durationMs, startPositionMs, headers, captions);
    }

    /** The same video as YouTube's single 360p file (empty streams when there is none) */
    public MediaSpec pickedSingleFile() {
        return new MediaSpec(id, adaptive, progressive, StreamPicker.pickSingle(progressive), title, subtitle,
                imageUrl, durationMs, startPositionMs, headers, captions);
    }

    /** The same video, starting somewhere else (to re-send it in another quality from where the TV was) */
    public MediaSpec startingAt(long positionMs) {
        return new MediaSpec(id, adaptive, progressive, streams, title, subtitle, imageUrl, durationMs, Math.max(0, positionMs), headers, captions);
    }
}
