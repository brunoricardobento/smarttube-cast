package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.core.view.ViewCompat;

import com.bumptech.glide.Glide;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * What casting adds to the player screen (a file of this fork, not of SmartTube), all from outside SmartTube's code:
 * <ul>
 *   <li>While casting: a cover (thumbnail + "Casting to ...") over the paused local video, on any device.</li>
 *   <li>On phones and tablets only (touch screen, not a TV): a Cast button floating at the top right, and the two rows
 *   of player buttons squeezed to fit the screen width (SmartTube lays them out for a 16:9 TV). In portrait the
 *   quality/clock text on the right of the first row is hidden to leave the room to the buttons.</li>
 * </ul>
 * SmartTube's views are found by their resource names, so nothing here depends on its R classes. Anything not found
 * (a future SmartTube changed its layout) is skipped: the player then looks as it does upstream.
 */
final class CastPlayerUi implements ViewTreeObserver.OnGlobalLayoutListener {
    private static final long RESCAN_MS = 300;

    private final boolean mHandheld;
    private final boolean mCastButton;
    private final View.OnClickListener mOnCastClick;
    private final View.OnLongClickListener mOnCastLongClick;

    private WeakReference<Activity> mActivity = new WeakReference<>(null);
    private ViewGroup mRoot;
    private ImageView mFloatingButton;
    private View mCover;
    private ImageView mCoverImage;
    private TextView mCoverText;
    private TextView mCoverQuality;
    /** Texts and the TV's controls: above everything, so that its buttons get the touches */
    private View mPanel;
    private ImageView mPlayPause;
    private SeekBar mSeekBar;
    private TextView mTime;
    private boolean mSeeking;
    private boolean mRemotePlaying;
    private long mRemotePositionMs = -1;
    private long mRemoteDurationMs = -1;
    private RemoteControls mRemote;

    /** The TV's own controls on the cover (SmartTube's player is paused while casting, its controls follow the phone) */
    interface RemoteControls {
        void playPause();

        void seekTo(long positionMs);

        void like();

        void dislike();

        void channel();

        /** HQ: the cast quality list */
        void quality();

        /** CC: subtitles on the TV */
        void captions();
    }

    private TextView mTitle;
    private TextView mCc;
    private boolean mCaptionsOn;
    private ImageView mLike;
    private ImageView mDislike;
    private String mVideoTitle;
    private boolean mLiked;
    private boolean mDisliked;
    /** SmartTube's own controls, hidden while casting (they follow the paused phone player): view -> its visibility */
    private final Map<View, Integer> mHidden = new WeakHashMap<>();
    private static final String[] PLAYER_CONTROLS = {"controls_card", "transport_row"};
    private String mQuality;

    private String mDiag = "ainda não procurou";
    private String mFitDiag = "";
    private boolean mControlsShown;
    private boolean mCasting;
    private String mDeviceName = "";
    private String mImageUrl;

    // Player rows, found once and kept while attached
    private final Map<Integer, String> mIdNames = new HashMap<>();
    private final List<WeakReference<View>> mDocks = new ArrayList<>();
    private final List<WeakReference<View>> mInfos = new ArrayList<>();
    private long mLastScanMs;
    private final Map<View, Integer> mDefaultMargins = new WeakHashMap<>();
    private final Map<View, Integer> mAppliedMargins = new WeakHashMap<>();

    CastPlayerUi(Context context, boolean castButton, View.OnClickListener onCastClick, View.OnLongClickListener onCastLongClick) {
        mHandheld = isHandheld(context);
        mCastButton = castButton;
        mOnCastClick = onCastClick;
        mOnCastLongClick = onCastLongClick;
    }

    /** A phone or tablet: touch screen, not a TV (Android TV and Google TV have no touch screen) */
    static boolean isHandheld(Context context) {
        if (Build.VERSION.SDK_INT < 21) {
            return false;
        }
        PackageManager pm = context.getPackageManager();
        if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) || !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) {
            return false;
        }
        UiModeManager ui = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
        return ui == null || ui.getCurrentModeType() != Configuration.UI_MODE_TYPE_TELEVISION;
    }

    // --- state from CastController ---

    void setRemoteControls(RemoteControls remote) {
        mRemote = remote;
    }

    void setVideoTitle(String title) {
        mVideoTitle = title;
        if (mTitle != null) {
            mTitle.setText(title != null ? title : "");
            mTitle.setVisibility(title != null && !title.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    void setCaptionsOn(boolean on) {
        mCaptionsOn = on;
        tintCaptions();
    }

    private void tintCaptions() {
        if (mCc != null) {
            int color = mCaptionsOn ? 0xFF4FC3F7 : Color.WHITE;
            mCc.setTextColor(color);
            android.graphics.drawable.GradientDrawable box = new android.graphics.drawable.GradientDrawable();
            box.setStroke(dp(mCc.getContext(), 2), color);
            box.setCornerRadius(dp(mCc.getContext(), 5));
            mCc.setBackground(box);
        }
    }

    /** Like / dislike as SmartTube has them for the video */
    void setThumbs(boolean liked, boolean disliked) {
        if (liked == mLiked && disliked == mDisliked) {
            return;
        }
        mLiked = liked;
        mDisliked = disliked;
        tintThumbs();
    }

    private void tintThumbs() {
        if (mLike != null) {
            mLike.setColorFilter(mLiked ? 0xFF4FC3F7 : Color.WHITE, PorterDuff.Mode.SRC_IN);
        }
        if (mDislike != null) {
            mDislike.setColorFilter(mDisliked ? 0xFF4FC3F7 : Color.WHITE, PorterDuff.Mode.SRC_IN);
        }
    }

    /** SmartTube's title card, buttons and progress bar: hidden while casting (the cover has the TV's), back after */
    private void showPlayerControls(boolean show) {
        if (show) {
            for (Map.Entry<View, Integer> e : mHidden.entrySet()) {
                e.getKey().setVisibility(e.getValue());
            }
            mHidden.clear();
            return;
        }
        if (mRoot == null) {
            return;
        }
        for (String name : PLAYER_CONTROLS) {
            List<View> found = new ArrayList<>();
            collectByName(mRoot, name, found);
            for (View v : found) {
                if (!mHidden.containsKey(v)) {
                    mHidden.put(v, v.getVisibility());
                }
                if (v.getVisibility() != View.INVISIBLE) {
                    v.setVisibility(View.INVISIBLE);
                }
            }
        }
    }

    /** What the TV is doing: shown on the cover's own progress bar and play / pause button */
    void setRemoteState(boolean playing, long positionMs, long durationMs) {
        mRemotePlaying = playing;
        mRemotePositionMs = positionMs;
        mRemoteDurationMs = durationMs;
        updateRemote();
    }

    private void updateRemote() {
        if (mPlayPause == null) {
            return;
        }
        mPlayPause.setImageResource(mRemotePlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
        if (mRemoteDurationMs > 0 && !mSeeking) {
            mSeekBar.setMax((int) (mRemoteDurationMs / 1000));
            mSeekBar.setProgress((int) (Math.max(0, mRemotePositionMs) / 1000));
        }
        long shown = mSeeking ? mSeekBar.getProgress() * 1000L : mRemotePositionMs;
        mTime.setText(mRemoteDurationMs > 0 ? time(shown) + " / " + time(mRemoteDurationMs) : "");
    }

    private static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60);
    }

    /**
     * Finds the player's views (again only when the activity or its views changed).
     * @param playerView the player fragment's own view when known, else the activity's window is searched
     */
    void attach(Activity activity, View playerView) {
        if (activity == null || activity.isFinishing()) {
            mDiag = "sem atividade";
            return;
        }
        if (mRoot != null && mActivity.get() == activity && ViewCompat.isAttachedToWindow(mRoot)) {
            return;
        }
        detach();
        View found = playerView != null ? findByName(playerView, "playback_fragment_root") : null;
        if (found == null) {
            found = findByName(activity.getWindow().getDecorView(), "playback_fragment_root");
        }
        if (found == null && playerView instanceof ViewGroup) {
            found = playerView; // the fragment's view is the root of the player screen
        }
        if (!(found instanceof ViewGroup)) {
            mDiag = "raiz não encontrada em " + activity.getClass().getSimpleName()
                    + (playerView != null ? " / " + playerView.getClass().getSimpleName() : "");
            return;
        }
        ViewGroup root = (ViewGroup) found;
        mDiag = "raiz " + idName(root) + " em " + activity.getClass().getSimpleName();
        mActivity = new WeakReference<>(activity);
        mRoot = root;
        if (mHandheld) {
            root.getViewTreeObserver().addOnGlobalLayoutListener(this);
            if (mCastButton) {
                addFloatingButton(activity, root);
            }
        }
        update();
    }

    /** What was found, for a temporary on-screen diagnostic */
    String diagnose() {
        return "CastUi: telemóvel=" + (mHandheld ? "sim" : "não") + ", " + mDiag
                + ", botão=" + (mFloatingButton != null ? "sim" : "não")
                + ", filas=" + mDocks.size() + ", info=" + mInfos.size() + (mFitDiag.isEmpty() ? "" : " | " + mFitDiag);
    }

    void detach() {
        if (mRoot != null) {
            mRoot.getViewTreeObserver().removeOnGlobalLayoutListener(this);
            removeView(mFloatingButton);
            removeView(mCover);
            removeView(mPanel);
        }
        mRoot = null;
        mFloatingButton = null;
        mCover = null;
        mCoverImage = null;
        mCoverText = null;
        mCoverQuality = null;
        showPlayerControls(true);
        mPanel = null;
        mTitle = null;
        mCc = null;
        mLike = null;
        mDislike = null;
        mPlayPause = null;
        mSeekBar = null;
        mTime = null;
        mDocks.clear();
        mInfos.clear();
        mActivity = new WeakReference<>(null);
    }

    /** What the TV receives, e.g. "1080p30 H.264 + AAC" (null: unknown yet) */
    void setQuality(String quality) {
        mQuality = quality;
        update();
    }

    void setControlsShown(boolean shown) {
        mControlsShown = shown;
        update();
    }

    void setCasting(boolean casting, String deviceName, String imageUrl) {
        boolean newImage = imageUrl != null && !imageUrl.equals(mImageUrl);
        mCasting = casting;
        mDeviceName = deviceName != null ? deviceName : "";
        mImageUrl = imageUrl;
        if (newImage && mCoverImage != null) {
            loadImage();
        }
        update();
    }

    private void update() {
        if (mRoot == null) {
            return;
        }
        if (mFloatingButton != null) {
            mFloatingButton.setVisibility(mControlsShown || mCasting ? View.VISIBLE : View.GONE);
            if (mCasting) {
                mFloatingButton.setColorFilter(0xFF4FC3F7, PorterDuff.Mode.SRC_IN); // connected: blue, as in other apps
            } else {
                mFloatingButton.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
            }
        }
        if (mCasting) {
            if (mCover == null) {
                addCover(mRoot);
            }
            Context context = mRoot.getContext();
            mCoverText.setText(mDeviceName.isEmpty() ? context.getString(app.castbridge.R.string.castbridge_cast)
                    : context.getString(app.castbridge.R.string.castbridge_casting_to, mDeviceName));
            if (mQuality != null) {
                mCoverQuality.setText(context.getString(app.castbridge.R.string.castbridge_on_tv, mQuality));
                mCoverQuality.setVisibility(View.VISIBLE);
            } else {
                mCoverQuality.setVisibility(View.GONE);
            }
            mCover.setVisibility(View.VISIBLE);
            mPanel.setVisibility(View.VISIBLE);
            updateRemote();
            showPlayerControls(false);
        } else {
            if (mCover != null) {
                mCover.setVisibility(View.GONE);
                mPanel.setVisibility(View.GONE);
            }
            showPlayerControls(true);
        }
    }

    // --- floating Cast button (phones) ---

    private void addFloatingButton(Activity activity, ViewGroup root) {
        ImageView button = new ImageView(activity);
        button.setImageResource(app.castbridge.R.drawable.action_cast);
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(activity, 14);
        button.setPadding(pad, pad, pad, pad);
        TypedValue ripple = new TypedValue();
        if (activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)) {
            button.setBackgroundResource(ripple.resourceId);
        }
        button.setContentDescription(activity.getString(app.castbridge.R.string.castbridge_cast));
        button.setOnClickListener(mOnCastClick);
        button.setOnLongClickListener(mOnCastLongClick);
        button.setFocusable(false); // d-pad focus stays in SmartTube's rows
        int size = dp(activity, 88); // a generous touch target: icon of 60dp
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        lp.topMargin = dp(activity, 6);
        lp.rightMargin = dp(activity, 6);
        root.addView(button, lp); // last child: above the controls
        mFloatingButton = button;
    }

    // --- cover while casting ---

    private void addCover(ViewGroup root) {
        Context context = root.getContext();
        FrameLayout cover = new FrameLayout(context);
        cover.setBackgroundColor(Color.BLACK);

        ImageView image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setAlpha(0.4f);
        cover.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Opaque panel: at the bottom in portrait, on the right in landscape; the rest of the screen stays for the
        // suggestions (applyPanelLayout)
        LinearLayout label = new LinearLayout(context);
        label.setOrientation(LinearLayout.VERTICAL);
        label.setGravity(Gravity.CENTER);
        label.setBackgroundColor(0xFF101010);
        label.setClickable(true); // touches on the panel do not reach the rows behind it
        int pad = dp(context, 16);
        label.setPadding(pad, dp(context, 12), pad, dp(context, 12));
        ImageView icon = new ImageView(context);
        icon.setImageResource(app.castbridge.R.drawable.action_cast);
        icon.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
        TextView title = new TextView(context);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setGravity(Gravity.CENTER);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setShadowLayer(4, 0, 1, Color.BLACK);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = dp(context, 6);
        label.addView(title, tlp);
        label.addView(icon, new LinearLayout.LayoutParams(dp(context, 36), dp(context, 36)));
        TextView text = new TextView(context);
        text.setTextColor(Color.WHITE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        text.setGravity(Gravity.CENTER);
        text.setShadowLayer(4, 0, 1, Color.BLACK);
        label.addView(text, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView quality = new TextView(context);
        quality.setTextColor(0xFFDDDDDD);
        quality.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        quality.setGravity(Gravity.CENTER);
        quality.setShadowLayer(4, 0, 1, Color.BLACK);
        label.addView(quality, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // The TV's controls: -10 s, play / pause, +10 s, then its progress bar and time
        LinearLayout buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        int big = dp(context, 64);
        ImageView back = remoteButton(context, android.R.drawable.ic_media_rew, v -> skip(-10_000));
        ImageView playPause = remoteButton(context, android.R.drawable.ic_media_play, v -> {
            if (mRemote != null) {
                mRemotePlaying = !mRemotePlaying; // answer the touch now, the TV confirms within a second
                updateRemote();
                mRemote.playPause();
            }
        });
        ImageView forward = remoteButton(context, android.R.drawable.ic_media_ff, v -> skip(10_000));
        buttons.addView(back, new LinearLayout.LayoutParams(big, big));
        buttons.addView(playPause, new LinearLayout.LayoutParams(big, big));
        buttons.addView(forward, new LinearLayout.LayoutParams(big, big));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(context, 8);
        label.addView(buttons, blp);

        SeekBar seekBar = new SeekBar(context);
        seekBar.setFocusable(false);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) {
                    updateRemote();
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                mSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                mSeeking = false;
                long target = bar.getProgress() * 1000L;
                mRemotePositionMs = target;
                updateRemote();
                if (mRemote != null) {
                    mRemote.seekTo(target);
                }
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(context, 4);
        label.addView(seekBar, slp);
        TextView time = new TextView(context);
        time.setTextColor(0xFFDDDDDD);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        time.setShadowLayer(4, 0, 1, Color.BLACK);
        label.addView(time, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Like, dislike, channel (SmartTube's own actions) and HQ (the cast quality list)
        LinearLayout extras = new LinearLayout(context);
        extras.setOrientation(LinearLayout.HORIZONTAL);
        extras.setGravity(Gravity.CENTER);
        int small = dp(context, 56);
        ImageView like = remoteButton(context, drawable(context, "lb_ic_thumb_up", android.R.drawable.btn_star_big_off), v -> {
            if (mRemote != null) {
                mRemote.like();
            }
        });
        ImageView dislike = remoteButton(context, drawable(context, "lb_ic_thumb_down", android.R.drawable.btn_star_big_off), v -> {
            if (mRemote != null) {
                mRemote.dislike();
            }
        });
        ImageView channel = remoteButton(context, drawable(context, "action_channel", android.R.drawable.ic_menu_myplaces), v -> {
            if (mRemote != null) {
                mRemote.channel();
            }
        });
        TextView hq = new TextView(context);
        hq.setText("HQ");
        hq.setTextColor(Color.WHITE);
        hq.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        hq.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        hq.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable box = new android.graphics.drawable.GradientDrawable();
        box.setStroke(dp(context, 2), Color.WHITE);
        box.setCornerRadius(dp(context, 5));
        hq.setBackground(box);
        hq.setFocusable(false);
        hq.setOnClickListener(v -> {
            if (mRemote != null) {
                mRemote.quality();
            }
        });
        extras.addView(like, new LinearLayout.LayoutParams(small, small));
        extras.addView(dislike, new LinearLayout.LayoutParams(small, small));
        extras.addView(channel, new LinearLayout.LayoutParams(small, small));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(context, 44), dp(context, 32));
        hlp.leftMargin = dp(context, 12);
        extras.addView(hq, hlp);
        TextView cc = new TextView(context);
        cc.setText("CC");
        cc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        cc.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        cc.setGravity(Gravity.CENTER);
        cc.setFocusable(false);
        cc.setOnClickListener(v -> {
            if (mRemote != null) {
                mRemote.captions();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(context, 44), dp(context, 32));
        clp.leftMargin = dp(context, 12);
        extras.addView(cc, clp);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = dp(context, 6);
        label.addView(extras, elp);

        // Right above the video surface: subtitles, controls and suggestions stay on top
        View surface = findByName(root, "surface_root");
        int index = surface != null && surface.getParent() == root ? root.indexOfChild(surface) + 1 : Math.min(1, root.getChildCount());
        root.addView(cover, index, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // The texts and buttons go on top of everything (the player's own touch handling would take the touches)
        int panelIndex = mFloatingButton != null && mFloatingButton.getParent() == root ? root.indexOfChild(mFloatingButton) : root.getChildCount();
        root.addView(label, panelIndex, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        mPanel = label;
        mPanelPortrait = null;
        applyPanelLayout(root.getHeight() >= root.getWidth());
        mTitle = title;
        mCc = cc;
        tintCaptions();
        mLike = like;
        mDislike = dislike;
        setVideoTitle(mVideoTitle);
        tintThumbs();
        mPlayPause = playPause;
        mSeekBar = seekBar;
        mTime = time;

        mCover = cover;
        mCoverImage = image;
        mCoverText = text;
        mCoverQuality = quality;
        loadImage();
    }

    private ImageView remoteButton(Context context, int icon, View.OnClickListener onClick) {
        ImageView button = new ImageView(context);
        button.setImageResource(icon);
        button.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
        button.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(context, 12);
        button.setPadding(pad, pad, pad, pad);
        TypedValue ripple = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)) {
            button.setBackgroundResource(ripple.resourceId);
        }
        button.setFocusable(false); // d-pad focus stays in SmartTube's rows
        button.setOnClickListener(onClick);
        return button;
    }

    private Boolean mPanelPortrait;

    /** Portrait: full width at the bottom. Landscape: a column on the right, below the floating Cast button. */
    private void applyPanelLayout(boolean portrait) {
        if (mPanel == null || mRoot == null || (mPanelPortrait != null && mPanelPortrait == portrait)) {
            return;
        }
        mPanelPortrait = portrait;
        Context context = mPanel.getContext();
        FrameLayout.LayoutParams lp;
        if (portrait) {
            lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        } else {
            int width = Math.max(dp(context, 300), Math.round(Math.max(mRoot.getWidth(), mRoot.getHeight()) * 0.42f));
            lp = new FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END);
        }
        mPanel.setLayoutParams(lp);
    }

    /** One of SmartTube's icons by name (they are in the app module, out of reach at compile time) */
    private static int drawable(Context context, String name, int fallback) {
        int id = context.getResources().getIdentifier(name, "drawable", context.getPackageName());
        return id != 0 ? id : fallback;
    }

    private void skip(long deltaMs) {
        if (mRemote == null || mRemotePositionMs < 0) {
            return;
        }
        long target = Math.max(0, mRemotePositionMs + deltaMs);
        if (mRemoteDurationMs > 0) {
            target = Math.min(target, mRemoteDurationMs - 1000);
        }
        mRemotePositionMs = target;
        updateRemote();
        mRemote.seekTo(target);
    }

    private void loadImage() {
        Activity activity = mActivity.get();
        if (mCoverImage == null || activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            if (mImageUrl != null) {
                Glide.with(activity).load(mImageUrl).into(mCoverImage);
            } else {
                mCoverImage.setImageDrawable(null);
            }
        } catch (RuntimeException e) {
            // No cover image: the text is enough
        }
    }

    // --- player rows that fit the screen (phones) ---

    @Override
    public void onGlobalLayout() {
        if (mRoot == null || mRoot.getWidth() == 0) {
            return;
        }
        if (mCasting) {
            showPlayerControls(false); // SmartTube may show or rebuild its rows: keep them hidden
        }
        if (needsRescan()) {
            long now = System.currentTimeMillis();
            if (now - mLastScanMs < RESCAN_MS) {
                return;
            }
            mLastScanMs = now;
            scanRows();
        }
        boolean portrait = mRoot.getHeight() > mRoot.getWidth();
        applyPanelLayout(portrait);
        for (WeakReference<View> ref : mInfos) {
            View info = ref.get();
            float alpha = portrait ? 0f : 1f; // quality + clock: hidden in portrait, the buttons need the room
            if (info != null && info.getAlpha() != alpha) {
                info.setAlpha(alpha);
            }
        }
        for (WeakReference<View> ref : mDocks) {
            View dock = ref.get();
            if (dock != null) {
                fitRow(dock);
            }
        }
    }

    private boolean needsRescan() {
        if (mDocks.size() < 2) { // the second row of buttons may be created after the first
            return true;
        }
        for (WeakReference<View> ref : mDocks) {
            View v = ref.get();
            if (v == null || !ViewCompat.isAttachedToWindow(v)) {
                return true;
            }
        }
        return false;
    }

    private void scanRows() {
        mDocks.clear();
        mInfos.clear();
        List<View> found = new ArrayList<>();
        collectByName(mRoot, "controls_dock", found);
        collectByName(mRoot, "secondary_controls_dock", found);
        for (View v : found) {
            mDocks.add(new WeakReference<>(v));
        }
        found.clear();
        collectByName(mRoot, "additional_info", found);
        for (View v : found) {
            mInfos.add(new WeakReference<>(v));
        }
    }

    /** One row: the buttons get closer (and, if still too wide, smaller) until they fit next to the text on the right */
    private void fitRow(View dock) {
        ViewGroup bar = findControlBar(dock);
        if (bar == null || !(dock.getParent() instanceof ViewGroup)) {
            mFitDiag = idName(dock) + ": sem ControlBar";
            return;
        }
        ViewGroup row = (ViewGroup) dock.getParent();
        int available = row.getWidth() - row.getPaddingLeft() - row.getPaddingRight();
        for (int i = 0; i < row.getChildCount(); i++) {
            View sibling = row.getChildAt(i);
            if (sibling != dock && sibling.getVisibility() == View.VISIBLE && sibling.getAlpha() > 0f) {
                available -= sibling.getWidth() + dp(row.getContext(), 8);
            }
        }
        int n = bar.getChildCount();
        if (n < 2 || available <= 0) {
            return;
        }
        int widest = 0;
        for (int i = 0; i < n; i++) {
            widest = Math.max(widest, bar.getChildAt(i).getMeasuredWidth());
        }
        if (widest == 0) {
            return;
        }
        Integer current = getMargin(bar);
        if (current == null) {
            mFitDiag = bar.getClass().getName() + ": margem ilegível";
            return;
        }
        Integer def = mDefaultMargins.get(bar);
        if (def == null || !current.equals(mAppliedMargins.get(bar))) {
            def = current; // SmartTube (re)set its own spacing
            mDefaultMargins.put(bar, def);
        }
        int fit = (available - widest) / (n - 1);
        int floor = Math.max(1, widest * 2 / 3); // closer than this the icons would touch
        int target = Math.max(Math.min(def, fit), floor);
        mAppliedMargins.put(bar, target);
        boolean set = target == current || setMargin(bar, target);
        if (target != current && set) {
            bar.requestLayout();
        }
        mFitDiag = idName(dock) + " n=" + n + " larg=" + available + " botão=" + widest + " margem " + current + "→" + target
                + (set ? "" : " (falhou)");
        int width = (n - 1) * target + widest;
        float scale = width > available ? available / (float) width : 1f;
        if (Math.abs(bar.getScaleX() - scale) > 0.01f) {
            bar.setPivotX(0);
            bar.setPivotY(bar.getHeight() / 2f);
            bar.setScaleX(scale);
            bar.setScaleY(scale);
        }
    }

    // --- helpers ---

    private static ViewGroup findControlBar(View view) {
        if (!(view instanceof ViewGroup)) {
            return null;
        }
        if (view instanceof LinearLayout && "ControlBar".equals(view.getClass().getSimpleName())) {
            return (ViewGroup) view;
        }
        ViewGroup group = (ViewGroup) view;
        for (int i = 0; i < group.getChildCount(); i++) {
            ViewGroup bar = findControlBar(group.getChildAt(i));
            if (bar != null) {
                return bar;
            }
        }
        return null;
    }

    private static Integer getMargin(View bar) {
        try {
            Field field = findField(bar.getClass(), "mChildMarginFromCenter");
            field.setAccessible(true);
            return field.getInt(bar);
        } catch (Throwable e) {
            return null;
        }
    }

    private static boolean setMargin(View bar, int margin) {
        try {
            Method method = bar.getClass().getMethod("setChildMarginFromCenter", int.class);
            method.setAccessible(true); // public method of a package-private class
            method.invoke(bar, margin);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                // keep looking in the parent class
            }
        }
        throw new NoSuchFieldException(name);
    }

    private View findByName(View view, String name) {
        List<View> found = new ArrayList<>();
        collectByName(view, name, found);
        return found.isEmpty() ? null : found.get(0);
    }

    private void collectByName(View view, String name, List<View> found) {
        if (name.equals(idName(view))) {
            found.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectByName(group.getChildAt(i), name, found);
            }
        }
    }

    private String idName(View view) {
        int id = view.getId();
        if (id == View.NO_ID || (id >>> 24) != 0x7f) { // only the app's own ids
            return null;
        }
        String name = mIdNames.get(id);
        if (name == null && !mIdNames.containsKey(id)) {
            try {
                name = view.getResources().getResourceEntryName(id);
            } catch (Resources.NotFoundException e) {
                name = null;
            }
            mIdNames.put(id, name);
        }
        return name;
    }

    private static void removeView(View view) {
        if (view != null && view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
    }

    private static int dp(Context context, int dp) {
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        return Math.round(dp * metrics.density);
    }
}
