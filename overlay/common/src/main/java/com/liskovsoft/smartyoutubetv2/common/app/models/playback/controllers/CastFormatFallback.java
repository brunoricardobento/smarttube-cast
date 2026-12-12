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
 * video streams have plain addresses. Runs on a background thread.
 */
final class CastFormatFallback {
    private static final String TAG = "CastFormatFallback";

    /** The ones SmartTube's own list notes as still giving DASH (plain) formats, best first */
    private static final AppClient[] CLIENTS = {
            AppClient.TV_SAMSUNG, AppClient.ANDROID_VR, AppClient.TV_DOWNGRADED, AppClient.IOS,
            AppClient.WEB_SAFARI, AppClient.MWEB,
    };

    static final class Result {
        final MediaItemFormatInfo info;
        /** User-Agent to download its streams with (the client's own), or null for SmartTube's default */
        final String userAgent;
        /** Which client gave it, for the log */
        final String client;
        /** No client had plain video streams: only the single file (360p) can be cast */
        final boolean sabrOnly;

        Result(MediaItemFormatInfo info, String userAgent, String client, boolean sabrOnly) {
            this.info = info;
            this.userAgent = userAgent;
            this.client = client;
            this.sabrOnly = sabrOnly;
        }
    }

    private CastFormatFallback() {
    }

    /** info itself when it has plain video streams, else the first other client's that has, else info */
    static Result withPlainStreams(String videoId, MediaItemFormatInfo info) {
        if (info == null || info.isLive() || plainVideoCount(info) > 0) {
            return new Result(info, null, "main", false);
        }
        for (AppClient client : CLIENTS) {
            try {
                VideoInfo videoInfo = VideoInfoService.instance().getVideoInfo(client, videoId, null);
                if (videoInfo == null) {
                    continue;
                }
                MediaItemFormatInfo other = YouTubeMediaItemFormatInfo.from(videoInfo);
                int count = other != null && !other.isUnplayable() ? plainVideoCount(other) : 0;
                Log.d(TAG, client.name() + ": " + count + " plain video streams");
                if (count > 0) {
                    return new Result(other, client.userAgent, client.name(), false);
                }
            } catch (Throwable e) {
                Log.w(TAG, client.name() + " failed: " + e);
            }
        }
        return new Result(info, null, "main (SABR only)", true);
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
