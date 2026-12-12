package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.util.Log;

import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.youtubeapi.common.helpers.AppClient;
import com.liskovsoft.youtubeapi.service.data.YouTubeMediaItemFormatInfo;
import com.liskovsoft.youtubeapi.videoinfo.V2.VideoInfoService;
import com.liskovsoft.youtubeapi.videoinfo.models.VideoInfo;

/**
 * A file of this fork. SmartTube's main (TV) client now often gets SABR streams: no plain address, only YouTube's own
 * streaming protocol, which a Chromecast cannot be given. All that is left then is the 360p single file. This asks
 * the other clients SmartTube itself falls back to, one by one, for the same video, and keeps the first whose
 * video streams have plain addresses. It also writes down what each client got, to show when none worked.
 * Runs on a background thread.
 */
final class CastFormatFallback {
    private static final String TAG = "CastFormatFallback";
    /** What the clients got for the last video cast (shown in the quality list) */
    static volatile String sLastReport;

    /** Every client SmartTube's own list has, best first for casting */
    private static final AppClient[] CLIENTS = {
            AppClient.TV_SAMSUNG, AppClient.ANDROID_VR, AppClient.TV_DOWNGRADED, AppClient.IOS,
            AppClient.WEB_SAFARI, AppClient.MWEB, AppClient.VISIONOS, AppClient.WEB_EMBED, AppClient.GEO,
    };

    static final class Result {
        final MediaItemFormatInfo info;
        /** User-Agent to download its streams with (the client's own), or null for SmartTube's default */
        final String userAgent;
        /** Which client gave it */
        final String client;
        /** No client had plain video streams: only the single file (360p) can be cast */
        final boolean sabrOnly;
        /** One line per client: what YouTube gave it */
        final String report;

        Result(MediaItemFormatInfo info, String userAgent, String client, boolean sabrOnly, String report) {
            this.info = info;
            this.userAgent = userAgent;
            this.client = client;
            this.sabrOnly = sabrOnly;
            this.report = report;
        }
    }

    private CastFormatFallback() {
    }

    /** info itself when it has plain video streams, else the first other client's that has, else info */
    static Result withPlainStreams(String videoId, MediaItemFormatInfo info) {
        StringBuilder report = new StringBuilder();
        try {
            return find(videoId, info, report);
        } finally {
            sLastReport = report.toString();
        }
    }

    private static Result find(String videoId, MediaItemFormatInfo info, StringBuilder report) {
        report.append("TV (main): ").append(describe(info)).append('\n');
        if (info == null || info.isLive() || plainVideoCount(info) > 0) {
            return new Result(info, null, "TV", false, report.toString());
        }
        for (AppClient client : CLIENTS) {
            report.append(client.name()).append(": ");
            try {
                VideoInfo videoInfo = VideoInfoService.instance().getVideoInfo(client, videoId, null);
                MediaItemFormatInfo other = videoInfo != null ? YouTubeMediaItemFormatInfo.from(videoInfo) : null;
                report.append(describe(other)).append('\n');
                if (other != null && !other.isUnplayable() && plainVideoCount(other) > 0) {
                    return new Result(other, client.userAgent, client.name(), false, report.toString());
                }
            } catch (Throwable e) {
                report.append("error ").append(e.getClass().getSimpleName()).append(": ").append(e.getMessage()).append('\n');
                Log.w(TAG, client.name() + " failed", e);
            }
        }
        Log.d(TAG, report.toString());
        return new Result(info, null, "TV", true, report.toString());
    }

    /** "SABR 24, direct 0, single file 360p, HLS yes" or "NOT playable: LOGIN_REQUIRED ..." */
    private static String describe(MediaItemFormatInfo info) {
        if (info == null) {
            return "no answer";
        }
        StringBuilder sb = new StringBuilder();
        if (info.isUnplayable()) {
            sb.append("NOT playable: ").append(info.getPlayabilityReason()).append("; ");
        }
        int sabr = 0, plain = 0, maxPlain = 0;
        if (info.getAdaptiveFormats() != null) {
            for (MediaFormat f : info.getAdaptiveFormats()) {
                if (f == null || f.getMimeType() == null || !f.getMimeType().startsWith("video/")) {
                    continue;
                }
                if (f.getFormatType() == MediaFormat.FORMAT_TYPE_DASH && f.getUrl() != null) {
                    plain++;
                    maxPlain = Math.max(maxPlain, f.getHeight());
                } else {
                    sabr++;
                }
            }
        }
        int maxSingle = 0;
        if (info.getUrlFormats() != null) {
            for (MediaFormat f : info.getUrlFormats()) {
                if (f != null && f.getUrl() != null) {
                    maxSingle = Math.max(maxSingle, f.getHeight());
                }
            }
        }
        sb.append("SABR ").append(sabr)
                .append(", direct ").append(plain).append(plain > 0 ? " (up to " + maxPlain + "p)" : "")
                .append(", single file ").append(maxSingle > 0 ? maxSingle + "p" : "no")
                .append(", HLS ").append(info.getHlsManifestUrl() != null ? "yes" : "no")
                .append(", DASH mpd ").append(info.getDashManifestUrl() != null ? "yes" : "no");
        return sb.toString();
    }

    /** Video streams with a plain address (not SABR) */
    private static int plainVideoCount(MediaItemFormatInfo info) {
        int count = 0;
        if (info.getAdaptiveFormats() == null) {
            return 0;
        }
        for (MediaFormat f : info.getAdaptiveFormats()) {
            if (f != null && f.getFormatType() == MediaFormat.FORMAT_TYPE_DASH && f.getUrl() != null
                    && f.getMimeType() != null && f.getMimeType().startsWith("video/")) {
                count++;
            }
        }
        return count;
    }
}
