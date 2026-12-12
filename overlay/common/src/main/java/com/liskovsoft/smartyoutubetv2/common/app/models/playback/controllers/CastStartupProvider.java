package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;

import com.liskovsoft.smartyoutubetv2.common.prefs.GeneralData;

/**
 * Runs once when the app process starts (a file of this fork, declared in our flavor manifests; no SmartTube code
 * changed). On phones and tablets it turns SmartTube's "Fullscreen mode (without system bars)" off once, so Android's
 * navigation bar stays visible. The user can turn it back on in the settings: it is never forced again. TVs: untouched.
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
