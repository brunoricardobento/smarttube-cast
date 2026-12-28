package app.castbridge.cast;

import android.app.Activity;
import android.content.Context;
import android.database.DataSetObserver;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ListAdapter;
import android.widget.ListView;
import android.widget.TextView;

import androidx.mediarouter.app.MediaRouteChooserDialog;
import androidx.mediarouter.media.MediaRouter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import app.castbridge.dlna.AddTvDialog;
import app.castbridge.dlna.DlnaRouteProvider;

/**
 * Android's device list, with three changes: each Cast device once, rows that keep their place while it is open, and
 * remembered DLNA TVs that are not answering, dimmed (a tap offers to forget them).
 *
 * Android 11+ lists each Cast device twice: once from the Cast SDK (in this app) and once from the system's media
 * router (Google Play services). One per name is kept, the Cast SDK's one when there is a choice. DLNA TVs already come
 * once per UPnP device (UDN).
 */
final class DeviceListDialog extends MediaRouteChooserDialog implements DlnaRouteProvider.Visibility {
    private final Activity mActivity;
    private final DlnaRouteProvider mDlna;
    private final String mOwnPackage;

    /** dlna is null when DLNA is unavailable */
    DeviceListDialog(Context themed, Activity activity, DlnaRouteProvider dlna) {
        super(themed, 0);
        mActivity = activity;
        mDlna = dlna;
        mOwnPackage = activity.getPackageName();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ListView list = findViewById(androidx.mediarouter.R.id.mr_chooser_list);
        if (list == null || list.getAdapter() == null) {
            return;
        }
        final Rows rows = new Rows(list.getAdapter());
        final AdapterView.OnItemClickListener original = list.getOnItemClickListener();
        list.setAdapter(rows);
        list.setOnItemClickListener((parent, view, position, id) -> {
            MediaRouter.RouteInfo route = rows.getItem(position);
            if (isSilent(route)) {
                Bundle extras = route.getExtras();
                if (mDlna != null && extras != null && !mActivity.isFinishing()) {
                    AddTvDialog.showNotAnswering(mActivity, mDlna, extras.getString(DlnaRouteProvider.EXTRA_ID));
                }
            } else if (original != null) {
                original.onItemClick(parent, view, rows.original(position), id);
            }
        });
    }

    @Override
    public void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (mDlna != null) {
            mDlna.closeList(this);
        }
    }

    @Override
    public boolean isVisible() {
        Window window = getWindow();
        return isShowing() && window != null && window.getDecorView().getWindowVisibility() == View.VISIBLE;
    }

    private static boolean isDlna(MediaRouter.RouteInfo route) {
        return route.supportsControlCategory(DlnaRouteProvider.CATEGORY);
    }

    /** A remembered DLNA TV that is not answering */
    private static boolean isSilent(MediaRouter.RouteInfo route) {
        return !route.isEnabled() && isDlna(route);
    }

    @Override
    public boolean onFilterRoute(MediaRouter.RouteInfo route) {
        return super.onFilterRoute(route) || (isSilent(route) && route.matchesSelector(getRouteSelector()));
    }

    @Override
    public void onFilterRoutes(List<MediaRouter.RouteInfo> routes) {
        super.onFilterRoutes(routes);
        Map<String, MediaRouter.RouteInfo> byName = new LinkedHashMap<>();
        List<MediaRouter.RouteInfo> dlnaRoutes = new ArrayList<>();
        for (MediaRouter.RouteInfo route : routes) {
            if (isDlna(route)) {
                dlnaRoutes.add(route);
                continue;
            }
            String key = nameKey(route);
            MediaRouter.RouteInfo kept = byName.get(key);
            if (kept == null || (!isOwn(kept) && isOwn(route))) {
                byName.put(key, route);
            }
        }
        if (byName.size() + dlnaRoutes.size() < routes.size()) {
            routes.clear();
            routes.addAll(byName.values());
            routes.addAll(dlnaRoutes);
        }
    }

    private static String nameKey(MediaRouter.RouteInfo route) {
        return String.valueOf(route.getName()).trim().toLowerCase(Locale.ROOT);
    }

    private boolean isOwn(MediaRouter.RouteInfo route) {
        try {
            return mOwnPackage.equals(route.getProvider().getPackageName());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Android's own rows, in the order of {@link StableOrder} */
    private static final class Rows extends BaseAdapter {
        private final ListAdapter mOriginal;
        private final StableOrder mOrder = new StableOrder();
        private List<Integer> mPositions = new ArrayList<>();

        Rows(ListAdapter original) {
            mOriginal = original;
            sort();
            original.registerDataSetObserver(new DataSetObserver() {
                @Override
                public void onChanged() {
                    sort();
                    notifyDataSetChanged();
                }

                @Override
                public void onInvalidated() {
                    sort();
                    notifyDataSetInvalidated();
                }
            });
        }

        private void sort() {
            List<String> keys = new ArrayList<>();
            List<Boolean> last = new ArrayList<>();
            for (int i = 0; i < mOriginal.getCount(); i++) {
                MediaRouter.RouteInfo route = (MediaRouter.RouteInfo) mOriginal.getItem(i);
                keys.add(isDlna(route) ? route.getId() : "cast:" + nameKey(route));
                last.add(isSilent(route));
            }
            mPositions = mOrder.order(keys, last);
        }

        int original(int position) {
            return mPositions.get(position);
        }

        @Override
        public int getCount() {
            return mPositions.size();
        }

        @Override
        public MediaRouter.RouteInfo getItem(int position) {
            return (MediaRouter.RouteInfo) mOriginal.getItem(original(position));
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return isSilent(getItem(position)) || mOriginal.isEnabled(original(position));
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View view = mOriginal.getView(original(position), convertView, parent);
            MediaRouter.RouteInfo route = getItem(position);
            boolean silent = isSilent(route);
            view.setAlpha(silent ? 0.5f : 1f);
            TextView name = view.findViewById(androidx.mediarouter.R.id.mr_chooser_route_name);
            TextView description = view.findViewById(androidx.mediarouter.R.id.mr_chooser_route_desc);
            if (silent && name != null && description != null && !TextUtils.isEmpty(route.getDescription())) {
                name.setGravity(Gravity.BOTTOM);
                description.setVisibility(View.VISIBLE);
                description.setText(route.getDescription());
            }
            return view;
        }
    }
}
