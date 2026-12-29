package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.app.Activity;
import android.os.SystemClock;
import android.view.KeyEvent;

import com.liskovsoft.googlecommon.common.helpers.DefaultHeaders;
import com.liskovsoft.mediaserviceinterfaces.data.MediaFormat;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemFormatInfo;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.okhttp.OkHttpManager;
import com.liskovsoft.smartyoutubetv2.common.app.models.data.Video;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerUI;
import com.liskovsoft.smartyoutubetv2.common.app.views.PlaybackView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import app.castbridge.CastBridge;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaSubtitle;
import app.castbridge.Caption;
import app.castbridge.MediaSpec;
import app.castbridge.StreamCandidate;
import app.castbridge.StreamPicker;
import app.castbridge.StreamSession;
import app.castbridge.VideoHandOff;
import app.castbridge.net.Fetcher;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.ResponseBody;

/**
 * SmartTube side of casting (a file of this fork, not of SmartTube): the Cast button, the streams of the video playing,
 * and the player's controls driving the TV while casting. The heavy part is in the castbridge module.
 * <p>
 * Registered with one line in PlaybackPresenter; the button is added with two lines in VideoPlayerGlue.
 * What it adds to the player screen (cover while casting, phone layout) is in {@link CastPlayerUi}.
 */
public class CastController extends BasePlayerController implements CastBridge.Listener {
    private static final long SYNC_THRESHOLD_MS = 3_000;
    private static final long IGNORE_SEEK_MS = 2_000;
    private static final double VOLUME_STEP = 0.05;
    /** Temporary on-screen diagnostic of the phone layout (CastPlayerUi): remove once it works */
    private static final boolean DIAGNOSTIC = false;

    private CastBridge mBridge;
    private Disposable mFormatAction;
    private boolean mCasting;
    private String mCastVideoId;
    private long mIgnoreSeekUntilMs;
    private CastPlayerUi mUi;
    private boolean mControlsShown;
    private long mRemotePositionMs = -1;
    private boolean mRemotePlaying;

    @Override
    public void onInit() {
        if (mUi == null) {
            mUi = new CastPlayerUi(getContext(), CastBridge.isAvailable(getContext()),
                    v -> onCastButton(), v -> { showQualityDialog(); return true; });
            mUi.setRemoteControls(new CastPlayerUi.RemoteControls() {
                @Override
                public void playPause() {
                    if (mBridge != null) {
                        if (mRemotePlaying) {
                            mBridge.pause();
                        } else {
                            mBridge.play();
                        }
                        mRemotePlaying = !mRemotePlaying;
                    }
                }

                @Override
                public void seekTo(long positionMs) {
                    if (mBridge != null) {
                        mBridge.seekTo(positionMs);
                    }
                }

                @Override
                public void like() {
                    clickPlayerButton(com.liskovsoft.smartyoutubetv2.common.R.id.action_thumbs_up);
                }

                @Override
                public void dislike() {
                    clickPlayerButton(com.liskovsoft.smartyoutubetv2.common.R.id.action_thumbs_down);
                }

                @Override
                public void channel() {
                    clickPlayerButton(com.liskovsoft.smartyoutubetv2.common.R.id.action_channel);
                }

                @Override
                public void quality() {
                    showQualityDialog();
                }

                @Override
                public void captions() {
                    showCaptionsDialog();
                }

                @Override
                public void previous() {
                    if (getMainController() != null) {
                        getMainController().onPreviousClicked(); // SmartTube opens it, onVideoLoaded sends it to the TV
                    }
                }

                @Override
                public void next() {
                    if (getMainController() != null) {
                        getMainController().onNextClicked();
                    }
                }

                @Override
                public void subscribe() {
                    clickPlayerButton(com.liskovsoft.smartyoutubetv2.common.R.id.action_subscribe);
                }

                @Override
                public void more() {
                    showMoreDialog();
                }
            });
        }
        if (mBridge != null || !CastBridge.isAvailable(getContext())) {
            return;
        }
        mBridge = CastBridge.get(getContext());
        if (!mBridge.init()) {
            mBridge = null;
            return;
        }
        mBridge.setListener(this);
        mBridge.setFetcher(new OkHttpFetcher());
        mCasting = mBridge.isConnected();
        if (mCasting) {
            Video video = getVideo();
            mUi.setVideoTitle(video != null ? video.title : null);
            updateCaptionsButton();
            mUi.setCasting(true, mBridge.getDeviceName(), imageFor(video));
        }
    }

    // --- the player screen (cover while casting; on phones: floating button, rows that fit) ---

    @Override
    public void onViewCreated() {
        attachUi();
    }

    @Override
    public void onViewResumed() {
        attachUi();
    }

    @Override
    public void onViewDestroyed() {
        if (mUi != null) {
            mUi.detach();
        }
    }

    @Override
    public void onControlsShown(boolean shown) {
        mControlsShown = shown;
        attachUi();
        if (mUi != null) {
            mUi.setControlsShown(shown);
            if (shown && DIAGNOSTIC) {
                // Temporary: shows what the phone layout found (after the controls had time to lay out)
                android.view.View view = playerView();
                Runnable show = () -> MessageHelpers.showMessage(getContext(), mUi.diagnose());
                if (view != null) {
                    view.postDelayed(show, 1500);
                } else {
                    show.run();
                }
            }
        }
        if (shown && mCasting) {
            syncLocal(mRemotePositionMs); // the progress bar shows where the TV is
        }
    }

    private void attachUi() {
        if (mUi != null) {
            mUi.attach(getActivity(), playerView());
        }
    }

    /** The player fragment's own view (PlaybackView is implemented by a Fragment) */
    private android.view.View playerView() {
        Object player = getPlayer();
        if (player == null) {
            return null;
        }
        try {
            Object view = player.getClass().getMethod("getView").invoke(player);
            return view instanceof android.view.View ? (android.view.View) view : null;
        } catch (Throwable e) {
            return null;
        }
    }

    // --- the button ---

    @Override
    public void onButtonClicked(int buttonId, int buttonState) {
        if (buttonId == app.castbridge.R.id.action_cast) {
            onCastButton();
        }
    }

    /**
     * The player has a video that another app sent: the list of TVs opens, as if the Cast button was pressed. While
     * casting there is nothing to ask: onVideoLoaded sends it to the TV.
     */
    private void askTvIfSent(Video item) {
        if (item == null || !VideoHandOff.get().take(item.videoId, SystemClock.elapsedRealtime())
                || mCasting || item.isLive || !CastPlayerUi.isHandheld(getContext()) || !CastBridge.isAvailable(getContext())) {
            return;
        }
        if (mBridge == null) {
            onInit();
        }
        if (mBridge != null && mBridge.getQualityPrefs().isTvAskedForSentVideo()) {
            onCastButton();
        }
    }

    private void onCastButton() {
        if (mBridge == null) {
            onInit();
        }
        if (mBridge == null) {
            message(app.castbridge.R.string.castbridge_unavailable);
            return;
        }
        Activity activity = getActivity();
        if (activity == null) {
            return;
        }
        if (mBridge.isConnected()) {
            // Device dialog: volume, "Stop casting"
            mBridge.showPicker(activity);
            return;
        }
        Video video = getVideo();
        if (video == null || video.videoId == null) {
            mBridge.showPicker(activity);
            return;
        }
        long position = getPlayer() != null ? getPlayer().getPositionMs() : 0;
        loadSpec(video, position, spec -> {
            // It can take seconds: the player may be closed, or on another video, by now
            Video now = getVideo();
            if (!activity.isFinishing() && !activity.isDestroyed() && now != null && video.videoId.equals(now.videoId)) {
                mBridge.requestCast(activity, spec);
            }
        });
    }

    /** Long press: quality on the TV (favourites per device, MP4 / DASH) */
    @Override
    public void onButtonLongClicked(int buttonId, int buttonState) {
        if (buttonId == app.castbridge.R.id.action_cast) {
            showQualityDialog();
        }
    }

    /** As if SmartTube's own button was pressed (its controllers like, dislike, open the channel) */
    private void clickPlayerButton(int buttonId) {
        PlaybackView player = getPlayer();
        if (player == null || getMainController() == null) {
            return;
        }
        getMainController().onButtonClicked(buttonId, player.getButtonState(buttonId));
        updateThumbs();
    }

    private void updateThumbs() {
        PlaybackView player = getPlayer();
        if (player != null && mUi != null) {
            mUi.setSubscribed(player.getButtonState(com.liskovsoft.smartyoutubetv2.common.R.id.action_subscribe) == PlayerUI.BUTTON_ON);
            mUi.setThumbs(player.getButtonState(com.liskovsoft.smartyoutubetv2.common.R.id.action_thumbs_up) == PlayerUI.BUTTON_ON,
                    player.getButtonState(com.liskovsoft.smartyoutubetv2.common.R.id.action_thumbs_down) == PlayerUI.BUTTON_ON);
        }
    }

    // --- ⋯: the rest of SmartTube's player buttons that make sense while casting ---

    private static final double[] SPEEDS = {0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0};

    private void showMoreDialog() {
        if (mBridge == null) {
            return;
        }
        AppDialogPresenter dialog = getAppDialogPresenter();
        android.content.Context c = getContext();
        if (mBridge.canChangeSpeed()) { // a DLNA TV plays at speed 1 only
            dialog.appendSingleButton(UiOptionItem.from(c.getString(app.castbridge.R.string.castbridge_speed,
                    speedLabel(mBridge.getPlaybackRate())), option -> {
                        dialog.closeDialog();
                        showSpeedDialog();
                    }));
        }
        // SmartTube's own playback mode list (repeat one / all / pause after each video...): applied when the TV ends
        dialog.appendSingleButton(UiOptionItem.from(c.getString(com.liskovsoft.smartyoutubetv2.common.R.string.action_repeat_mode), option -> {
            dialog.closeDialog();
            longClickPlayerButton(com.liskovsoft.smartyoutubetv2.common.R.id.action_repeat);
        }));
        boolean muted = mBridge.isMuted();
        dialog.appendSingleButton(UiOptionItem.from(c.getString(muted ? app.castbridge.R.string.castbridge_unmute_tv
                : app.castbridge.R.string.castbridge_mute_tv), option -> {
                    dialog.closeDialog();
                    mBridge.setMuted(!muted);
                }));
        boolean sponsorOn = isSponsorBlockOn(getVideo());
        dialog.appendSingleButton(UiOptionItem.from(c.getString(sponsorOn ? app.castbridge.R.string.castbridge_sponsorblock_on
                : app.castbridge.R.string.castbridge_sponsorblock_off), option -> {
                    dialog.closeDialog();
                    getSponsorBlockData().setSponsorBlockEnabled(!sponsorOn);
                    Video video = getVideo();
                    if (video != null) {
                        getSponsorBlockData().stopExcludingChannel(video.channelId);
                    }
                    mSegmentsVideoId = null; // fetched again (or cleared) at the next progress tick
                }));
        moreButton(dialog, com.liskovsoft.smartyoutubetv2.common.R.string.action_playlist_add, com.liskovsoft.smartyoutubetv2.common.R.id.action_playlist_add);
        moreButton(dialog, com.liskovsoft.smartyoutubetv2.common.R.string.action_video_info, com.liskovsoft.smartyoutubetv2.common.R.id.action_info);
        moreButton(dialog, com.liskovsoft.smartyoutubetv2.common.R.string.action_playback_queue, com.liskovsoft.smartyoutubetv2.common.R.id.action_playback_queue);
        moreButton(dialog, com.liskovsoft.smartyoutubetv2.common.R.string.share_link, com.liskovsoft.smartyoutubetv2.common.R.id.action_share);
        moreButton(dialog, com.liskovsoft.smartyoutubetv2.common.R.string.action_search, com.liskovsoft.smartyoutubetv2.common.R.id.action_search);
        if (mBridge.isDlna() && mBridge.getDlnaReport() != null) {
            Activity activity = getActivity();
            dialog.appendSingleButton(UiOptionItem.from(c.getString(app.castbridge.R.string.castbridge_report) + " (DLNA)", option -> {
                dialog.closeDialog();
                CastQualityDialog.showDlnaReport(activity, mBridge);
            }));
        } else if (!mBridge.isDlna() && mBridge.getStartReport() != null) {
            Activity activity = getActivity();
            dialog.appendSingleButton(UiOptionItem.from(c.getString(app.castbridge.R.string.castbridge_report) + " (Chromecast)", option -> {
                dialog.closeDialog();
                CastQualityDialog.showStartReport(activity, mBridge);
            }));
        }
        dialog.showDialog(c.getString(app.castbridge.R.string.castbridge_more));
    }

    private void moreButton(AppDialogPresenter dialog, int titleRes, int buttonId) {
        dialog.appendSingleButton(UiOptionItem.from(getContext().getString(titleRes), option -> {
            dialog.closeDialog();
            clickPlayerButton(buttonId);
        }));
    }

    private void showSpeedDialog() {
        AppDialogPresenter dialog = getAppDialogPresenter();
        double current = mBridge.getPlaybackRate();
        for (double speed : SPEEDS) {
            boolean selected = Math.abs(speed - current) < 0.01;
            dialog.appendSingleButton(UiOptionItem.from((selected ? "✓ " : "") + speedLabel(speed), option -> {
                dialog.closeDialog();
                mBridge.setPlaybackRate(speed);
            }));
        }
        dialog.showDialog(getContext().getString(com.liskovsoft.smartyoutubetv2.common.R.string.action_video_speed));
    }

    private static String speedLabel(double speed) {
        return (speed == Math.rint(speed) ? String.valueOf((int) speed) : String.valueOf(speed)).replace('.', ',') + "×";
    }

    private void longClickPlayerButton(int buttonId) {
        PlaybackView player = getPlayer();
        if (player != null && getMainController() != null) {
            getMainController().onButtonLongClicked(buttonId, player.getButtonState(buttonId));
        }
    }

    // --- SponsorBlock on the TV (SmartTube's own watcher moves the paused phone player, not the TV) ---

    private String mSegmentsVideoId;
    private List<com.liskovsoft.mediaserviceinterfaces.data.SponsorSegment> mSponsorSegments;
    private Disposable mSegmentsAction;

    private boolean isSponsorBlockOn(Video video) {
        com.liskovsoft.smartyoutubetv2.common.prefs.SponsorBlockData data = getSponsorBlockData();
        return data.isSponsorBlockEnabled() && video != null && !video.isLive
                && (video.channelId == null || !data.isChannelExcluded(video.channelId))
                && !data.getEnabledCategories().isEmpty();
    }

    /** Once per video on the TV: SmartTube's segments for its enabled categories */
    private void updateSegments() {
        String videoId = mCastVideoId;
        if (videoId == null || videoId.equals(mSegmentsVideoId)) {
            return;
        }
        mSegmentsVideoId = videoId;
        mSponsorSegments = null;
        if (mSegmentsAction != null) {
            mSegmentsAction.dispose();
            mSegmentsAction = null;
        }
        if (mUi != null) {
            mUi.setSegments(null);
        }
        Video video = getVideo();
        if (!isSponsorBlockOn(video)) {
            return;
        }
        mSegmentsAction = com.liskovsoft.youtubeapi.service.YouTubeServiceManager.instance().getMediaItemService()
                .getSponsorSegmentsObserve(videoId, getSponsorBlockData().getEnabledCategories())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(segments -> {
                    if (!videoId.equals(mSegmentsVideoId)) {
                        return;
                    }
                    mSponsorSegments = new ArrayList<>(segments);
                    List<CastPlayerUi.Segment> painted = new ArrayList<>();
                    for (com.liskovsoft.mediaserviceinterfaces.data.SponsorSegment seg : segments) {
                        Integer color = getSponsorBlockData().getColorRes(seg.getCategory());
                        painted.add(new CastPlayerUi.Segment(seg.getStartMs(), seg.getEndMs(), color != null
                                ? androidx.core.content.ContextCompat.getColor(getContext(), color) : 0xFF00D400));
                    }
                    if (mUi != null) {
                        mUi.setSegments(painted);
                    }
                }, error -> { /* nothing to skip in this video */ });
    }

    /** The TV is inside a segment to skip: send it to the end (once per segment, so seeking back into it stays) */
    private void skipSegments(long positionMs) {
        List<com.liskovsoft.mediaserviceinterfaces.data.SponsorSegment> segments = mSponsorSegments;
        if (segments == null || mBridge == null) {
            return;
        }
        for (com.liskovsoft.mediaserviceinterfaces.data.SponsorSegment seg : new ArrayList<>(segments)) {
            if (positionMs >= seg.getStartMs() && positionMs < seg.getEndMs() - 1000) {
                int action = getSponsorBlockData().getAction(seg.getCategory());
                if (action == com.liskovsoft.smartyoutubetv2.common.prefs.SponsorBlockData.ACTION_DO_NOTHING) {
                    continue;
                }
                segments.remove(seg);
                mBridge.seekTo(seg.getEndMs());
                if (action != com.liskovsoft.smartyoutubetv2.common.prefs.SponsorBlockData.ACTION_SKIP_ONLY) {
                    Integer name = getSponsorBlockData().getLocalizedRes(seg.getCategory());
                    MessageHelpers.showMessage(getContext(), getContext().getString(app.castbridge.R.string.castbridge_skipped,
                            name != null ? getContext().getString(name) : seg.getCategory()));
                }
                return;
            }
        }
    }

    /** Subtitles on the TV: off or one of the video's tracks; the language is kept for the next videos */
    private void showCaptionsDialog() {
        if (mBridge == null) {
            return;
        }
        List<Caption> captions = mBridge.getCaptions();
        if (captions.isEmpty()) {
            message(app.castbridge.R.string.castbridge_no_captions);
            return;
        }
        AppDialogPresenter dialog = getAppDialogPresenter();
        String current = mBridge.getCaptionLanguage();
        boolean off = current == null || current.isEmpty();
        dialog.appendSingleButton(UiOptionItem.from((off ? "✓ " : "") + getContext().getString(app.castbridge.R.string.castbridge_captions_off),
                option -> {
                    dialog.closeDialog();
                    mBridge.setCaptionLanguage("");
                    updateCaptionsButton();
                }));
        for (Caption c : captions) {
            boolean selected = !off && c.language.equalsIgnoreCase(current);
            dialog.appendSingleButton(UiOptionItem.from((selected ? "✓ " : "") + c.name, option -> {
                dialog.closeDialog();
                mBridge.setCaptionLanguage(c.language);
                updateCaptionsButton();
            }));
        }
        dialog.showDialog(getContext().getString(app.castbridge.R.string.castbridge_captions));
    }

    private void updateCaptionsButton() {
        if (mUi != null && mBridge != null) {
            String language = mBridge.getCaptionLanguage();
            mUi.setCaptionsOn(language != null && !language.isEmpty());
        }
    }

    private void showQualityDialog() {
        if (mBridge == null) {
            onInit();
        }
        Activity activity = getActivity();
        if (mBridge == null || activity == null) {
            message(app.castbridge.R.string.castbridge_unavailable);
            return;
        }
        // A change re-sends the video being cast, from where the TV is
        CastQualityDialog.show(activity, mBridge, getAppDialogPresenter(), () -> mBridge.recast());
    }

    // --- following the player while casting ---

    @Override
    public void onVideoLoaded(Video item) {
        askTvIfSent(item);
        if (!mCasting || mBridge == null || item == null || item.videoId == null) {
            return;
        }
        pauseLocal();
        attachUi();
        mUi.setVideoTitle(item.title);
        updateCaptionsButton();
        mUi.setCasting(true, mBridge.getDeviceName(), imageFor(item));
        if (!item.videoId.equals(mCastVideoId)) {
            mUi.setQuality(null); // until the new streams are picked
            // Next video in SmartTube (playlist, suggestion, autoplay): send it too
            loadSpec(item, 0, spec -> mBridge.cast(spec));
        }
    }

    @Override
    public void onPlay() {
        if (mCasting) {
            pauseLocal(); // the TV plays, not the phone
        }
    }

    @Override
    public void onPlayClicked() {
        if (mCasting && mBridge != null) {
            mBridge.play();
        }
    }

    @Override
    public void onPauseClicked() {
        if (mCasting && mBridge != null) {
            mBridge.pause();
        }
    }

    @Override
    public void onSeekEnd() {
        if (!mCasting || mBridge == null || getPlayer() == null) {
            return;
        }
        if (System.currentTimeMillis() < mIgnoreSeekUntilMs) {
            return; // our own sync from the TV's position
        }
        mBridge.seekTo(getPlayer().getPositionMs());
    }

    @Override
    public boolean onKeyDown(int keyCode) {
        if (!mCasting || mBridge == null) {
            return false;
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            mBridge.adjustVolume(VOLUME_STEP);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            mBridge.adjustVolume(-VOLUME_STEP);
            return true;
        }
        return false;
    }

    @Override
    public void onFinish() {
        if (mFormatAction != null) {
            mFormatAction.dispose();
            mFormatAction = null;
        }
    }

    // --- CastBridge.Listener ---

    @Override
    public void onCastConnected(String deviceName) {
        mCasting = true;
        mRemotePositionMs = -1;
        pauseLocal();
        if (mUi != null) {
            attachUi();
            Video video = getVideo();
            mUi.setVideoTitle(video != null ? video.title : null);
            updateCaptionsButton();
            mUi.setCasting(true, deviceName, imageFor(video));
        }
    }

    @Override
    public void onCastDisconnected(long lastPositionMs) {
        mCasting = false;
        mCastVideoId = null;
        mSegmentsVideoId = null;
        mSponsorSegments = null;
        if (mSegmentsAction != null) {
            mSegmentsAction.dispose();
            mSegmentsAction = null;
        }
        if (mUi != null) {
            mUi.setCasting(false, null, null);
        }
        long position = lastPositionMs > 0 ? lastPositionMs : mRemotePositionMs;
        mRemotePositionMs = -1;
        syncLocal(position); // the phone goes on from where the TV was
    }

    @Override
    public boolean isNextExpected() {
        return getPlayer() != null && getMainController() != null
                && com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData.instance(getContext()).getPlaybackMode()
                != com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_PAUSE;
    }

    @Override
    public void onRemoteFinished() {
        if (getPlayer() == null || getMainController() == null) {
            return;
        }
        // SmartTube's playback mode, applied to the TV
        int mode = com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData.instance(getContext()).getPlaybackMode();
        Video video = getVideo();
        if (mode == com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_ONE && mBridge != null) {
            mSegmentsVideoId = null; // skip the segments again
            mBridge.recastFrom(0);
        } else if (mode == com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_PAUSE) {
            // stop after each video: the TV stays on its last frame
        } else if (mode == com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerConstants.PLAYBACK_MODE_REVERSE_LIST
                && video != null && (video.hasPlaylist() || video.belongsToChannelUploads() || video.belongsToChannel())) {
            getMainController().onPreviousClicked();
        } else {
            getMainController().onNextClicked();
        }
    }

    @Override
    public void onRemoteProgress(boolean playing, long positionMs, long durationMs) {
        if (positionMs <= 0) {
            return;
        }
        mRemotePositionMs = positionMs;
        mRemotePlaying = playing;
        updateSegments();
        if (playing) {
            skipSegments(positionMs);
        }
        if (mUi != null) {
            mUi.setRemoteState(playing, positionMs, durationMs);
            updateThumbs();
        }
        // Second line of the cover: download speed vs what the streams need, and what is ready ahead of the TV
        if (mUi != null && mQualityLabel != null && mBridge != null) {
            String stats = mBridge.streamStats(getContext().getString(app.castbridge.R.string.castbridge_stats));
            mUi.setQuality(stats != null ? mQualityLabel + "\n" + stats : mQualityLabel);
        }
        // Moving the paused local player makes it fetch and draw frames: only while its progress bar is on screen
        if (mControlsShown) {
            syncLocal(positionMs);
        }
    }

    private void syncLocal(long positionMs) {
        PlaybackView player = getPlayer();
        if (player == null || positionMs <= 0) {
            return;
        }
        if (Math.abs(player.getPositionMs() - positionMs) > SYNC_THRESHOLD_MS) {
            mIgnoreSeekUntilMs = System.currentTimeMillis() + IGNORE_SEEK_MS;
            player.setPositionMs(positionMs);
        }
    }

    @Override
    public void onStreamsChosen(String quality) {
        mQualityLabel = quality;
        if (mUi != null) {
            mUi.setQuality(quality);
        }
    }

    /** What the TV gets, for the cover */
    private String mQualityLabel;

    @Override
    public boolean onQualityNeeded(String deviceName) {
        Activity activity = getActivity();
        if (mBridge == null || activity == null || activity.isFinishing()) {
            return false; // no screen to ask on: the Chromecast v2 choice
        }
        CastQualityDialog.askFirst(activity, mBridge, getAppDialogPresenter(), deviceName, () -> mBridge.castPending());
        return true;
    }

    @Override
    public void onCastError(String message) {
        MessageHelpers.showMessage(getContext(), getContext().getString(app.castbridge.R.string.castbridge_error, message));
    }

    @Override
    public void onCastNotice(String message) {
        MessageHelpers.showMessage(getContext(), message);
    }

    // --- streams ---

    private interface SpecCallback {
        void onSpec(MediaSpec spec);
    }

    private void loadSpec(Video video, long positionMs, SpecCallback callback) {
        if (mFormatAction != null) {
            mFormatAction.dispose();
        }
        final String videoId = video.videoId;
        final long startMs = SystemClock.elapsedRealtime();
        // Already in SmartTube's cache when the video is playing: no new request
        mFormatAction = getMediaItemService().getFormatInfoObserve(videoId)
                // SmartTube may hand the result over on the main thread: the other clients are asked in the background
                .observeOn(Schedulers.io())
                // SABR-only (no plain addresses)? Ask SmartTube's other clients for the same video
                .map(info -> CastFormatFallback.withPlainStreams(videoId, info))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(found -> {
                    if (found.sabrOnly && !mBridge.currentPreset().isSingleFile()) {
                        // only the 360p single file is left: show what each client got
                        CastQualityDialog.showReport(getActivity(), getContext().getString(app.castbridge.R.string.castbridge_sabr_only));
                    }
                    MediaSpec spec = buildSpec(video, found.info, found.userAgent, positionMs);
                    if (spec != null) {
                        mCastVideoId = videoId;
                        mBridge.noteAddresses(String.format(java.util.Locale.ROOT, "Addresses from YouTube: %.1f s before this (%s)",
                                (SystemClock.elapsedRealtime() - startMs) / 1000.0, found.client));
                        callback.onSpec(spec);
                    }
                }, error -> onCastError(error.getMessage() != null ? error.getMessage() : error.toString()));
    }

    private MediaSpec buildSpec(Video video, MediaItemFormatInfo info, String userAgent, long positionMs) {
        if (info == null) {
            message(app.castbridge.R.string.castbridge_no_stream);
            return null;
        }
        if (info.isLive()) {
            message(app.castbridge.R.string.castbridge_live_unsupported);
            return null;
        }

        List<StreamCandidate> adaptive = new ArrayList<>();
        if (info.getAdaptiveFormats() != null) {
            for (MediaFormat f : info.getAdaptiveFormats()) {
                // SABR formats have no plain URL to download
                if (f != null && f.getFormatType() == MediaFormat.FORMAT_TYPE_DASH) {
                    adaptive.add(toCandidate(f));
                }
            }
        }
        List<StreamCandidate> progressive = new ArrayList<>();
        if (info.getUrlFormats() != null) {
            for (MediaFormat f : info.getUrlFormats()) {
                if (f != null) {
                    progressive.add(toCandidate(f));
                }
            }
        }

        // Something castable at all? (the streams are picked for the device's favourite when casting)
        if (StreamPicker.pick(adaptive, progressive).isEmpty()) {
            message(app.castbridge.R.string.castbridge_no_stream);
            return null;
        }

        Map<String, String> headers = new HashMap<>();
        // The same SmartTube's player sends, or the one of the client the streams came from
        headers.put("User-Agent", userAgent != null ? userAgent : DefaultHeaders.APP_USER_AGENT);

        List<Caption> captions = new ArrayList<>();
        if (info.getSubtitles() != null) {
            for (MediaSubtitle s : info.getSubtitles()) {
                if (s != null && s.getBaseUrl() != null) {
                    captions.add(new Caption(s.getLanguageCode(), s.getName(), s.getBaseUrl(), "asr".equals(s.getType())));
                }
            }
        }

        return new MediaSpec(video.videoId, adaptive, progressive, video.title, video.getAuthor(), imageFor(video),
                info.getMediaDurationMs(), Math.max(0, positionMs), headers).withCaptions(captions);
    }

    private static String imageFor(Video video) {
        if (video == null) {
            return null;
        }
        String image = video.getBackgroundUrl() != null ? video.getBackgroundUrl() : video.cardImageUrl;
        if (image == null && video.videoId != null) {
            image = "https://i.ytimg.com/vi/" + video.videoId + "/hqdefault.jpg";
        }
        return image;
    }

    private static StreamCandidate toCandidate(MediaFormat f) {
        StreamCandidate c = new StreamCandidate();
        c.url = f.getUrl();
        c.mimeType = f.getMimeType();
        c.itag = f.getITag();
        c.width = f.getWidth();
        c.height = f.getHeight();
        c.fps = (int) StreamCandidate.parseLong(f.getFps(), 0);
        c.bitrate = StreamCandidate.parseLong(f.getBitrate(), 0);
        c.contentLength = StreamCandidate.parseLong(f.getClen(), -1);
        long[] init = StreamCandidate.parseRange(f.getInit());
        if (init != null) {
            c.initStart = init[0];
            c.initEnd = init[1];
        }
        long[] index = StreamCandidate.parseRange(f.getIndex());
        if (index != null) {
            c.indexStart = index[0];
            c.indexEnd = index[1];
        }
        c.isOtf = f.isOtf();
        c.isDrc = f.isDrc();
        c.isVb = f.isVb();
        c.xtags = f.getXtags();
        c.audioTrackId = f.getAudioTrackId();
        c.language = f.getLanguage();
        c.approxDurationMs = f.getApproxDurationMs();
        c.audioSampleRate = (int) StreamCandidate.parseLong(f.getAudioSamplingRate(), 0);
        return c;
    }

    private void pauseLocal() {
        PlaybackView player = getPlayer();
        if (player != null && player.getPlayWhenReady()) {
            player.setPlayWhenReady(false);
        }
    }

    private void message(int resId) {
        MessageHelpers.showMessage(getContext(), getContext().getString(resId));
    }

    /** Downloads with SmartTube's own OkHttp client, so its proxy and DNS settings apply */
    private static final class OkHttpFetcher implements Fetcher {
        @Override
        public Response open(String url, long start, long end, Map<String, String> headers) throws IOException {
            OkHttpClient client = OkHttpManager.instance().getClient();
            Request.Builder request = new Request.Builder().url(url)
                    .header("Range", "bytes=" + start + "-" + (end >= 0 ? end : ""))
                    .header("Accept-Encoding", "identity");
            if (headers != null) {
                for (Map.Entry<String, String> h : headers.entrySet()) {
                    request.header(h.getKey(), h.getValue());
                }
            }
            okhttp3.Response response = client.newCall(request.build()).execute();
            ResponseBody body = response.body();
            if ((response.code() != 200 && response.code() != 206) || body == null) {
                response.close();
                throw new IOException("HTTP " + response.code() + " for range " + start + "-" + end);
            }
            if (response.code() == 200 && start > 0) {
                // Range ignored: skip ourselves
                long skipped = body.byteStream().skip(start);
                if (skipped != start) {
                    response.close();
                    throw new IOException("Range not supported");
                }
            }
            long total = Fetcher.totalFromContentRange(response.header("Content-Range"));
            return new Response(body.byteStream(), total, response::close);
        }
    }
}
