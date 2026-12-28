package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.app.Activity;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;

import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;
import com.liskovsoft.smartyoutubetv2.common.utils.IntentExtractor;

import app.castbridge.VideoHandOff;

/**
 * Runs once when the app process starts (a file of this fork, declared in our flavor manifests; no SmartTube code
 * changed). On phones and tablets it turns SmartTube's "Fullscreen mode (without system bars)" off once, so Android's
 * navigation bar stays visible. The user can turn it back on in the settings: it is never forced again. TVs: untouched.
 * It also notices when another app opens this one with a video (CastController then opens the list of TVs).
 */
public class CastStartupProvider extends ContentProvider {
    private static final String PREFS = "smarttube_cast";
    private static final String KEY_SYSTEM_BARS_DONE = "system_bars_default_done";

    @Override
    public boolean onCreate() {
        Context context = getContext();
        if (context == null) {
            return true;
        }
        if (context.getApplicationContext() instanceof Application) {
            ((Application) context.getApplicationContext()).registerActivityLifecycleCallbacks(new IncomingVideos());
        }
        try {
            SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_SYSTEM_BARS_DONE, false)) {
                if (CastPlayerUi.isHandheld(context)) {
                    GeneralData.instance(context).setFullscreenModeEnabled(false);
                }
                prefs.edit().putBoolean(KEY_SYSTEM_BARS_DONE, true).apply();
            }
        } catch (RuntimeException e) {
            // never block the app start for this
        }
        return true;
    }

    /** Sees the intent each screen is opened with, before SmartTube acts on it */
    private static final class IncomingVideos implements Application.ActivityLifecycleCallbacks {
        @Override
        public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
            Intent intent = activity.getIntent();
            String action = intent != null ? intent.getAction() : null;
            if (Intent.ACTION_MAIN.equals(action)) {
                VideoHandOff.get().arrived(null, 0); // opened by its icon
                return;
            }
            boolean video = Intent.ACTION_SEND.equals(action) || Intent.ACTION_VIEW.equals(action);
            if (!video || savedInstanceState != null
                    || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
                return;
            }
            try {
                if (!intent.getBooleanExtra(VideoHandOff.EXTRA_OWN, false) && !IntentExtractor.isRestartIntent(intent)
                        && !IntentExtractor.isATVIntent(intent)) {
                    VideoHandOff.get().arrived(IntentExtractor.extractVideoId(intent), SystemClock.elapsedRealtime());
                }
            } catch (RuntimeException e) {
                // a text without a usable link
            }
        }

        @Override
        public void onActivityStarted(Activity activity) {
        }

        @Override
        public void onActivityResumed(Activity activity) {
        }

        @Override
        public void onActivityPaused(Activity activity) {
        }

        @Override
        public void onActivityStopped(Activity activity) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
