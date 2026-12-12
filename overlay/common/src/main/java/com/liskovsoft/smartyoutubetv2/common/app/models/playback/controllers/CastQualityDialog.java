package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.app.Activity;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.utils.SimpleEditDialog;

import app.castbridge.CastBridge;
import app.castbridge.QualityPrefs;
import app.castbridge.QualityPreset;
import app.castbridge.QualityPreset.Codec;
import app.castbridge.StreamSession;
import app.castbridge.R;

/**
 * Long press on the Cast button (a file of this fork): the quality the TV gets. Favourites (the built-in Chromecast v2
 * one in another colour, then the user's, which can be renamed, e.g. after the TV), the one this device uses
 * (remembered per Cast device), and the MP4 / DASH mode. Built with SmartTube's own dialogs: touch and remote work.
 */
final class CastQualityDialog {
    private static final int HIGHLIGHT = 0xFF4FC3F7;

    /** What can be made into a favourite: resolution, frame rate, codec */
    /**
     * Only what was seen working on real devices. The clients that give plain addresses (needed to cast) stop at
     * 1080p, so 1440p/2160p never reached a TV; VP9 (WebM) was never seen working. Re-add here if that changes.
     */
    private static final Object[][] OPTIONS = {
            {Codec.H264, 1080, 60}, {Codec.H264, 1080, 30}, {Codec.H264, 720, 60}, {Codec.H264, 720, 30},
            {Codec.AV1, 1080, 60},
    };

    private final Activity mActivity;
    private final CastBridge mBridge;
    private final AppDialogPresenter mDialog;
    /** Called after a change that affects what is being cast (the video is re-sent) */
    private final Runnable mOnChanged;

    private CastQualityDialog(Activity activity, CastBridge bridge, AppDialogPresenter dialog, Runnable onChanged) {
        mActivity = activity;
        mBridge = bridge;
        mDialog = dialog;
        mOnChanged = onChanged;
    }

    static void show(Activity activity, CastBridge bridge, AppDialogPresenter dialog, Runnable onChanged) {
        new CastQualityDialog(activity, bridge, dialog, onChanged).showMain();
    }

    private String device() {
        return mBridge.isConnected() ? mBridge.getDeviceName() : "";
    }

    /**
     * Every row is a plain button (a radio list would show as one row that must be opened first). On top the actions
     * (new, rename, delete, DASH), then a separator line, then the favourites with the current one ticked, and last the
     * diagnostic of the last video.
     */
    private void showMain() {
        QualityPrefs prefs = mBridge.getQualityPrefs();
        String device = device();
        QualityPreset current = prefs.forDevice(device);

        mDialog.appendSingleButton(UiOptionItem.from(str(R.string.castbridge_new_favorite), option -> showNew()));
        if (prefs.list().size() > 1) {
            mDialog.appendSingleButton(UiOptionItem.from(str(R.string.castbridge_rename_favorite), option -> showRename()));
            mDialog.appendSingleButton(UiOptionItem.from(str(R.string.castbridge_delete_favorite), option -> showDelete()));
        }
        mDialog.appendSingleSwitch(UiOptionItem.from(str(R.string.castbridge_dash_mode), option -> {
            mBridge.setMode(option.isSelected() ? StreamSession.Mode.DASH : StreamSession.Mode.MUXED_MP4);
            mOnChanged.run();
        }, mBridge.getMode() == StreamSession.Mode.DASH));

        // Separator: a row that does nothing
        mDialog.appendSingleButton(UiOptionItem.from(separator(str(R.string.castbridge_favorites)), option -> { }));

        for (QualityPreset p : prefs.list()) {
            boolean isCurrent = p.id.equals(current.id);
            mDialog.appendSingleButton(UiOptionItem.from(title(p, isCurrent), option -> {
                mDialog.closeDialog();
                if (!p.id.equals(mBridge.getQualityPrefs().forDevice(device).id)) {
                    mBridge.getQualityPrefs().setForDevice(device, p.id);
                    mOnChanged.run();
                }
            }));
        }

        if (CastFormatFallback.sLastReport != null) {
            mDialog.appendSingleButton(UiOptionItem.from(str(R.string.castbridge_report), option -> {
                mDialog.closeDialog();
                showReport(mActivity, null);
            }));
        }

        String forWhom = device.isEmpty() ? str(R.string.castbridge_next_device) : device;
        mDialog.showDialog(str(R.string.castbridge_quality_title) + " · " + forWhom);
    }

    /** "──────  Favoritos  ──────", greyed */
    private static CharSequence separator(String text) {
        String line = "──────";
        String full = line + "  " + text + "  " + line;
        SpannableString s = new SpannableString(full);
        s.setSpan(new ForegroundColorSpan(0xFF9E9E9E), 0, full.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    /** New favourite: pick resolution + codec, then a name (the device's, ready to change) */
    private void showNew() {
        for (Object[] o : OPTIONS) {
            Codec codec = (Codec) o[0];
            int height = (Integer) o[1];
            int fps = (Integer) o[2];
            QualityPreset sample = new QualityPreset("", "", codec, height, fps);
            boolean chromecastV2 = codec == Codec.H264 && height == 1080 && fps == 30;
            String rule = sample.ruleLabel(str(R.string.castbridge_or));
            CharSequence title = chromecastV2 ? highlight(rule + " · Chromecast v2") : rule;
            mDialog.appendSingleButton(UiOptionItem.from(title, option -> {
                mDialog.closeDialog();
                String device = device();
                // Pre-filled with the resolution ("1080p60 H.264"): the user adds the TV's name if they want
                SimpleEditDialog.show(mActivity, str(R.string.castbridge_favorite_name), sample.qualityLabel(), name -> {
                            if (name == null || name.trim().isEmpty()) {
                                return false;
                            }
                            QualityPrefs prefs = mBridge.getQualityPrefs();
                            QualityPreset made = prefs.add(name.trim(), codec, height, fps);
                            prefs.setForDevice(device, made.id);
                            mOnChanged.run();
                            return true;
                        });
            }));
        }
        mDialog.showDialog(str(R.string.castbridge_resolution_codec));
    }

    private void showRename() {
        for (QualityPreset p : mBridge.getQualityPrefs().list()) {
            if (p.isBuiltIn()) {
                continue;
            }
            mDialog.appendSingleButton(UiOptionItem.from(title(p, false), option -> {
                mDialog.closeDialog();
                SimpleEditDialog.show(mActivity, str(R.string.castbridge_favorite_name), p.name, name -> {
                    if (name == null || name.trim().isEmpty()) {
                        return false;
                    }
                    mBridge.getQualityPrefs().rename(p.id, name.trim());
                    return true;
                });
            }));
        }
        mDialog.showDialog(str(R.string.castbridge_rename_favorite));
    }

    private void showDelete() {
        for (QualityPreset p : mBridge.getQualityPrefs().list()) {
            if (p.isBuiltIn()) {
                continue;
            }
            mDialog.appendSingleButton(UiOptionItem.from(title(p, false), option -> {
                boolean wasCurrent = mBridge.getQualityPrefs().forDevice(device()).id.equals(p.id);
                mBridge.getQualityPrefs().delete(p.id);
                mDialog.closeDialog();
                if (wasCurrent) {
                    mOnChanged.run();
                }
            }));
        }
        mDialog.showDialog(str(R.string.castbridge_delete_favorite));
    }

    /** "✓ Sala · 2160p60 VP9"; the built-in one coloured: "Chromecast v2 · 1080p30 H.264 (recommended)" */
    private CharSequence title(QualityPreset p, boolean isCurrent) {
        String rule = p.ruleLabel(str(R.string.castbridge_or));
        // A name that is just the resolution ("1080p60 H.264") is not shown twice
        boolean plainName = p.name == null || p.name.trim().isEmpty() || p.name.trim().equalsIgnoreCase(p.qualityLabel());
        String text = (isCurrent ? "✓ " : "") + (plainName ? rule : p.name + " · " + rule);
        if (p.isBuiltIn()) {
            return highlight(text + " (" + str(R.string.castbridge_recommended) + ")");
        }
        return text;
    }

    /** What YouTube gave each client for the last video (to see why there is no HD) */
    static void showReport(Activity activity, String headline) {
        String report = CastFormatFallback.sLastReport;
        if (activity == null || activity.isFinishing() || report == null) {
            return;
        }
        String text = (headline != null ? headline + "\n\n" : "") + report;
        new android.app.AlertDialog.Builder(activity)
                .setTitle(R.string.castbridge_report)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.castbridge_copy, (d, w) -> {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("cast", text));
                    }
                })
                .show();
    }

    private static CharSequence highlight(String text) {
        SpannableString s = new SpannableString(text);
        s.setSpan(new ForegroundColorSpan(HIGHLIGHT), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private String str(int resId) {
        return mActivity.getString(resId);
    }
}
