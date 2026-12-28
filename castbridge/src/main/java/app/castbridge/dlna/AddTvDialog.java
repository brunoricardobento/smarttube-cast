package app.castbridge.dlna;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.ContextThemeWrapper;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.castbridge.R;

/**
 * "Add TV by IP": a private IPv4 (Samsung's description at :9197/dmr is tried), or, when that fails, the full
 * description address on the same IP. Also lists the remembered TVs, to forget them.
 */
public final class AddTvDialog {
    private static final ExecutorService CHECKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "CastBridge-addtv");
        t.setDaemon(true);
        return t;
    });

    private final Activity mActivity;
    private final ContextThemeWrapper mThemed;
    private final DlnaRouteProvider mProvider;
    private final DlnaHttp mHttp;
    private final Handler mMain = new Handler(Looper.getMainLooper());

    private AddTvDialog(Activity activity, DlnaRouteProvider provider, DlnaHttp http) {
        mActivity = activity;
        mThemed = new ContextThemeWrapper(activity, androidx.appcompat.R.style.Theme_AppCompat_DayNight_Dialog_Alert);
        mProvider = provider;
        mHttp = http;
    }

    public static void show(Activity activity, DlnaRouteProvider provider, DlnaHttp http) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        new AddTvDialog(activity, provider, http).start();
    }

    private void start() {
        final List<DlnaFinder.Tv> saved = mProvider.remembered();
        if (saved.isEmpty()) {
            askAddress(null, null, null);
            return;
        }
        String[] items = new String[saved.size() + 1];
        items[0] = mActivity.getString(R.string.castbridge_dlna_add_by_ip);
        for (int i = 0; i < saved.size(); i++) {
            DlnaFinder.Tv tv = saved.get(i);
            items[i + 1] = mActivity.getString(R.string.castbridge_dlna_forget) + ": " + tv.name + " ("
                    + DlnaAddress.hostOf(tv.url) + ")";
        }
        new AlertDialog.Builder(mThemed)
                .setTitle(R.string.castbridge_dlna_add_title)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        askAddress(null, null, null);
                    } else {
                        forget(saved.get(which - 1));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void forget(DlnaFinder.Tv tv) {
        mProvider.forget(tv.id);
        toast(mActivity.getString(R.string.castbridge_dlna_removed, tv.name));
    }

    /** A TV that is not answering was tapped: it can be forgotten */
    public static void showNotAnswering(Activity activity, DlnaRouteProvider provider, String id) {
        for (DlnaFinder.Tv tv : provider.remembered()) {
            if (tv.id.equals(id)) {
                AddTvDialog dialog = new AddTvDialog(activity, provider, null); // asks nothing
                new AlertDialog.Builder(dialog.mThemed)
                        .setTitle(tv.name)
                        .setMessage(activity.getString(R.string.castbridge_dlna_no_answer, tv.name))
                        .setPositiveButton(R.string.castbridge_dlna_forget, (d, w) -> dialog.forget(tv))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                return;
            }
        }
    }

    /**
     * @param requiredIp when set, only a full description address on this IP is accepted (Samsung's one failed)
     */
    private void askAddress(String prefill, String message, final String requiredIp) {
        final EditText input = new EditText(mThemed);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint(requiredIp == null ? mActivity.getString(R.string.castbridge_dlna_ip_hint) : "http://" + requiredIp + ":…/…");
        if (prefill != null) {
            input.setText(prefill);
            input.setSelection(prefill.length());
        }
        FrameLayout box = new FrameLayout(mThemed);
        int pad = (int) (20 * mActivity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);

        AlertDialog.Builder builder = new AlertDialog.Builder(mThemed)
                .setTitle(R.string.castbridge_dlna_add_title)
                .setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> submit(input.getText().toString().trim(), requiredIp))
                .setNegativeButton(android.R.string.cancel, null);
        if (message != null) {
            builder.setMessage(message);
        }
        builder.show();
    }

    private void submit(String text, String requiredIp) {
        if (requiredIp == null && DlnaAddress.isPrivateIpv4(text)) {
            check(DlnaAddress.samsungDescription(text), text);
            return;
        }
        String url = DlnaAddress.checkDescriptionUrl(text, requiredIp);
        if (url == null) {
            String again = mActivity.getString(R.string.castbridge_dlna_ip_invalid);
            askAddress(text, again, requiredIp);
            return;
        }
        check(url, null);
    }

    /** @param ip set when only the IP was typed: on failure the full address is asked, on the same IP */
    private void check(final String url, final String ip) {
        toast(mActivity.getString(R.string.castbridge_dlna_checking, url));
        CHECKER.execute(() -> {
            DlnaDevice device = DlnaFinder.read(mHttp, url);
            mMain.post(() -> {
                if (device != null) {
                    mProvider.add(device);
                    toast(mActivity.getString(R.string.castbridge_dlna_added, device.name));
                } else if (ip != null && !mActivity.isFinishing()) {
                    askAddress("http://" + ip + ":", mActivity.getString(R.string.castbridge_dlna_full_address, url, ip), ip);
                } else {
                    toast(mActivity.getString(R.string.castbridge_dlna_not_found, url));
                }
            });
        });
    }

    private void toast(String text) {
        Toast.makeText(mActivity.getApplicationContext(), text, Toast.LENGTH_LONG).show();
    }
}
