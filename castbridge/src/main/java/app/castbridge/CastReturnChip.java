package app.castbridge;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/**
 * While casting, every screen of the app other than the player shows a small "Casting · back to the video" chip at
 * the bottom: one tap opens the player of the video on the TV again (as the notification does).
 */
final class CastReturnChip implements Application.ActivityLifecycleCallbacks {
    private static CastReturnChip sInstance;

    private volatile boolean mCasting;
    private volatile String mVideoId;
    private volatile String mTitle;
    private WeakReference<Activity> mResumed = new WeakReference<>(null);
    private WeakReference<View> mChip = new WeakReference<>(null);

    static synchronized void install(Context context) {
        if (sInstance != null || !(context.getApplicationContext() instanceof Application)) {
            return;
        }
        sInstance = new CastReturnChip();
        ((Application) context.getApplicationContext()).registerActivityLifecycleCallbacks(sInstance);
    }

    /** Main thread */
    static void update(boolean casting, String videoId, String title) {
        CastReturnChip chip = sInstance;
        if (chip == null) {
            return;
        }
        chip.mCasting = casting;
        if (videoId != null) {
            chip.mVideoId = videoId;
            chip.mTitle = title;
        }
        if (!casting) {
            chip.mVideoId = null;
            chip.mTitle = null;
        }
        Activity activity = chip.mResumed.get();
        if (activity != null) {
            chip.refresh(activity);
        }
    }

    private static boolean isPlayer(Activity activity) {
        return activity.getClass().getName().contains("Playback");
    }

    private void refresh(Activity activity) {
        remove();
        if (!mCasting || mVideoId == null || isPlayer(activity) || activity.isFinishing()) {
            return;
        }
        View content = activity.findViewById(android.R.id.content);
        if (!(content instanceof FrameLayout)) {
            return;
        }
        FrameLayout root = (FrameLayout) content;
        View chip = build(activity);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(activity, 24);
        root.addView(chip, lp);
        mChip = new WeakReference<>(chip);
    }

    private View build(Activity activity) {
        TextView chip = new TextView(activity);
        String title = mTitle;
        String text = activity.getString(R.string.castbridge_back_to_video);
        chip.setText(title != null && !title.isEmpty() ? text + " · " + title : text);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setMaxWidth((int) (activity.getResources().getDisplayMetrics().widthPixels * 0.9f));
        chip.setTextColor(Color.WHITE);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(activity, 18);
        int padV = dp(activity, 12);
        chip.setPadding(padH, padV, padH, padV);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEE1E1E1E);
        bg.setStroke(dp(activity, 1), 0xFF4FC3F7);
        bg.setCornerRadius(dp(activity, 28));
        chip.setBackground(bg);
        Drawable icon = activity.getResources().getDrawable(R.drawable.action_cast);
        if (icon != null) {
            icon = icon.mutate();
            int size = dp(activity, 22);
            icon.setBounds(0, 0, size, size);
            icon.setColorFilter(0xFF4FC3F7, PorterDuff.Mode.SRC_IN);
            chip.setCompoundDrawables(icon, null, null, null);
            chip.setCompoundDrawablePadding(dp(activity, 10));
        }
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            chip.setElevation(dp(activity, 6));
        }
        chip.setFocusable(false); // d-pad focus stays in the app's own rows
        chip.setOnClickListener(v -> {
            Intent open = CastKeepAliveService.openIntent(activity, mVideoId);
            if (open != null) {
                try {
                    activity.startActivity(open);
                } catch (RuntimeException e) {
                    // nothing to open it with
                }
            }
        });
        return chip;
    }

    private void remove() {
        View chip = mChip.get();
        if (chip != null && chip.getParent() instanceof ViewGroup) {
            ((ViewGroup) chip.getParent()).removeView(chip);
        }
        mChip = new WeakReference<>(null);
    }

    private static int dp(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    @Override
    public void onActivityResumed(Activity activity) {
        mResumed = new WeakReference<>(activity);
        hookVolumeKeys(activity);
        refresh(activity);
    }

    // --- volume keys: the TV's volume while casting, on every screen of the app ---

    private static final double VOLUME_STEP = 0.05;
    private Toast mVolumeToast;

    /** Wraps the window's callback (through a proxy: it keeps working whatever methods Window.Callback gains) */
    private void hookVolumeKeys(Activity activity) {
        Window window = activity.getWindow();
        Window.Callback original = window != null ? window.getCallback() : null;
        if (original == null || (Proxy.isProxyClass(original.getClass())
                && Proxy.getInvocationHandler(original) instanceof VolumeKeys)) {
            return;
        }
        window.setCallback((Window.Callback) Proxy.newProxyInstance(Window.Callback.class.getClassLoader(),
                new Class<?>[] {Window.Callback.class}, new VolumeKeys(activity, original)));
    }

    private final class VolumeKeys implements java.lang.reflect.InvocationHandler {
        private final Context mContext;
        private final Window.Callback mOriginal;

        VolumeKeys(Activity activity, Window.Callback original) {
            mContext = activity.getApplicationContext();
            mOriginal = original;
        }

        @Override
        public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) throws Throwable {
            if ("dispatchKeyEvent".equals(method.getName()) && args != null && args.length == 1
                    && args[0] instanceof KeyEvent && onVolumeKey((KeyEvent) args[0])) {
                return true;
            }
            try {
                return method.invoke(mOriginal, args);
            } catch (InvocationTargetException e) {
                throw e.getCause() != null ? e.getCause() : e;
            }
        }

        private boolean onVolumeKey(KeyEvent event) {
            int code = event.getKeyCode();
            if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
                return false;
            }
            CastBridge bridge = CastBridge.peek();
            if (bridge == null || !bridge.isConnected()) {
                return false; // not casting: the phone's own volume
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                double volume = bridge.adjustVolume(code == KeyEvent.KEYCODE_VOLUME_UP ? VOLUME_STEP : -VOLUME_STEP);
                if (volume >= 0) {
                    showVolume(mContext, volume);
                }
            }
            return true; // down and up: the phone's volume does not change
        }
    }

    private void showVolume(Context context, double volume) {
        String text = context.getString(R.string.castbridge_tv_volume, (int) Math.round(volume * 100));
        if (mVolumeToast != null) {
            mVolumeToast.cancel();
        }
        mVolumeToast = Toast.makeText(context, text, Toast.LENGTH_SHORT);
        mVolumeToast.show();
    }

    @Override
    public void onActivityPaused(Activity activity) {
        if (mResumed.get() == activity) {
            remove();
            mResumed = new WeakReference<>(null);
        }
    }

    @Override
    public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
    }

    @Override
    public void onActivityStarted(Activity activity) {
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
