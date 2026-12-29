package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.app.Activity;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;

import app.castbridge.CastBridge;
import app.castbridge.QualityPreset;
import app.castbridge.StreamSession;
import app.castbridge.R;

/**
 * The quality the TV gets (a file of this fork): opened by the HQ button on the cast panel or a long press on the Cast
 * button, and asked once the first time a device is used. The MP4 / DASH mode, whether a video sent by another app
 * opens the list of TVs, then the fixed H.264 choices (the
 * Chromecast v2 one in another colour), the one this device uses ticked (remembered per Cast device). Built with
 * SmartTube's own dialogs: touch and remote work.
 */
final class CastQualityDialog {
    private static final int HIGHLIGHT = 0xFF4FC3F7;
    private static final int GREY = 0xFF9E9E9E;

    private final Activity mActivity;
    private final CastBridge mBridge;
    private final AppDialogPresenter mDialog;

    private CastQualityDialog(Activity activity, CastBridge bridge, AppDialogPresenter dialog) {
        mActivity = activity;
        mBridge = bridge;
        mDialog = dialog;
    }

    /** onChanged: after a change that affects what is being cast (the video is re-sent) */
    static void show(Activity activity, CastBridge bridge, AppDialogPresenter dialog, Runnable onChanged) {
        new CastQualityDialog(activity, bridge, dialog).showMain(onChanged);
    }

    /**
     * First time on a device: which quality, before the video is sent. Closing without a choice keeps the Chromecast
     * v2 one. onDone runs once, when the dialog closes.
     */
    static void askFirst(Activity activity, CastBridge bridge, AppDialogPresenter dialog, String device, Runnable onDone) {
        new CastQualityDialog(activity, bridge, dialog).showFirst(device, onDone);
    }

    private String device() {
        return mBridge.isConnected() ? mBridge.getDeviceName() : "";
    }

    /** Every row is a plain button (a radio list would show as one row that must be opened first) */
    private void showMain(Runnable onChanged) {
        String device = device();
        QualityPreset current = mBridge.getQualityPrefs().forDevice(device);
        boolean single = mBridge.isDlna() && mBridge.isDlnaSingleFile();

        mDialog.appendSingleSwitch(UiOptionItem.from(str(R.string.castbridge_dash_mode), option -> {
            mBridge.setMode(option.isSelected() ? StreamSession.Mode.DASH : StreamSession.Mode.MUXED_MP4);
            onChanged.run();
        }, mBridge.getMode() == StreamSession.Mode.DASH));

        if (CastPlayerUi.isHandheld(mActivity)) {
            mDialog.appendSingleSwitch(UiOptionItem.from(str(R.string.castbridge_ask_tv_for_sent),
                    option -> mBridge.getQualityPrefs().setTvAskedForSentVideo(option.isSelected()),
                    mBridge.getQualityPrefs().isTvAskedForSentVideo()));
        }

        // Separator: a row that does nothing
        mDialog.appendSingleButton(UiOptionItem.from(separator(str(R.string.castbridge_resolution)), option -> { }));

        for (QualityPreset p : mBridge.getQualityPrefs().list()) {
            mDialog.appendSingleButton(UiOptionItem.from(title(p, !single && p.id.equals(current.id)), option -> {
                mDialog.closeDialog();
                if (single || !p.id.equals(mBridge.getQualityPrefs().forDevice(device).id)) {
                    mBridge.setDlnaSingleFile(false);
                    mBridge.getQualityPrefs().setForDevice(device, p.id);
                    onChanged.run();
                }
            }));
        }

        if (mBridge.isDlna()) {
            // Test: YouTube's own file, to tell whether a TV refuses the joined MP4
            mDialog.appendSingleButton(UiOptionItem.from((single ? "✓ " : "") + "360p MP4 (TEST)", option -> {
                mDialog.closeDialog();
                if (!single) {
                    mBridge.setDlnaSingleFile(true);
                    onChanged.run();
                }
            }));
        }
        if (mBridge.getDlnaReport() != null && (mBridge.isDlna() || !mBridge.isConnected())) {
            mDialog.appendSingleButton(UiOptionItem.from(str(R.string.castbridge_report) + " (DLNA)", option -> {
                mDialog.closeDialog();
                showDlnaReport(mActivity, mBridge);
            }));
        }

        String forWhom = device.isEmpty() ? str(R.string.castbridge_next_device) : device;
        mDialog.showDialog(str(R.string.castbridge_quality_title) + " · " + forWhom);
    }

    private void showFirst(String device, Runnable onDone) {
        for (QualityPreset p : mBridge.getQualityPrefs().list()) {
            mDialog.appendSingleButton(UiOptionItem.from(title(p, false), option -> {
                mBridge.getQualityPrefs().setForDevice(device, p.id);
                mDialog.closeDialog();
            }));
        }
        mDialog.appendSingleButton(UiOptionItem.from(grey(str(R.string.castbridge_change_later)), option -> { }));
        final boolean[] done = {false};
        mDialog.showDialog(str(R.string.castbridge_quality_for, device), () -> {
            if (!done[0]) {
                done[0] = true;
                onDone.run();
            }
        });
    }

    /** "──────  Resolution  ──────", greyed */
    private static CharSequence separator(String text) {
        String line = "──────";
        return grey(line + "  " + text + "  " + line);
    }

    /** "✓ 1080p60 H.264"; the Chromecast v2 one coloured: "1080p30 ou 720p60 H.264 · Chromecast v2 (recomendado)" */
    private CharSequence title(QualityPreset p, boolean isCurrent) {
        String text = (isCurrent ? "✓ " : "") + p.ruleLabel(str(R.string.castbridge_or));
        if (p.isBuiltIn()) {
            return highlight(text + " · Chromecast v2 (" + str(R.string.castbridge_recommended) + ")");
        }
        return text;
    }

    /** What YouTube gave each client for the last video (to see why there is no HD) */
    static void showReport(Activity activity, String headline) {
        String report = CastFormatFallback.sLastReport;
        if (report != null) {
            showText(activity, (headline != null ? headline + "\n\n" : "") + report);
        }
    }

    /** What the phone and the DLNA TV said to each other */
    static void showDlnaReport(Activity activity, CastBridge bridge) {
        String report = bridge.getDlnaReport();
        if (report != null) {
            showText(activity, report);
        }
    }

    /** Where the time went until the last videos played on the Chromecast */
    static void showStartReport(Activity activity, CastBridge bridge) {
        String report = bridge.getStartReport();
        if (report != null) {
            showText(activity, report);
        }
    }

    private static void showText(Activity activity, String text) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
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

    private static CharSequence grey(String text) {
        SpannableString s = new SpannableString(text);
        s.setSpan(new ForegroundColorSpan(GREY), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private static CharSequence highlight(String text) {
        SpannableString s = new SpannableString(text);
        s.setSpan(new ForegroundColorSpan(HIGHLIGHT), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private String str(int resId, Object... args) {
        return mActivity.getString(resId, args);
    }
}
