package app.castbridge.dlna;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executor;

/** A fake main thread (with a clock that only moves when told) and a fake network thread, both run by the test */
final class ManualLoop implements DlnaRenderer.Clock {
    private static final class Task {
        final long at;
        final long order;
        final Runnable r;

        Task(long at, long order, Runnable r) {
            this.at = at;
            this.order = order;
            this.r = r;
        }
    }

    private final List<Task> mTasks = new ArrayList<>();
    private final ArrayDeque<Runnable> mNet = new ArrayDeque<>();
    private long mNow = 1_000_000;
    private long mOrder;

    final Executor net = mNet::add;

    @Override
    public void post(Runnable r) {
        mTasks.add(new Task(mNow, mOrder++, r));
    }

    @Override
    public void postDelayed(Runnable r, long delayMs) {
        mTasks.add(new Task(mNow + delayMs, mOrder++, r));
    }

    @Override
    public void cancel(Runnable r) {
        for (Iterator<Task> it = mTasks.iterator(); it.hasNext(); ) {
            if (it.next().r == r) {
                it.remove();
            }
        }
    }

    @Override
    public long now() {
        return mNow;
    }

    int pendingNetwork() {
        return mNet.size();
    }

    /** Runs the network queue and what is due on the main thread, until both are idle */
    void pump() {
        boolean worked = true;
        while (worked) {
            worked = false;
            while (!mNet.isEmpty()) {
                mNet.poll().run();
                worked = true;
            }
            Task due = null;
            for (Task t : mTasks) {
                if (t.at <= mNow && (due == null || t.at < due.at || (t.at == due.at && t.order < due.order))) {
                    due = t;
                }
            }
            if (due != null) {
                mTasks.remove(due);
                due.r.run();
                worked = true;
            }
        }
    }

    /** Moves the clock by ms, 100 ms at a time, pumping at every step */
    void advance(long ms) {
        pump();
        for (long t = 0; t < ms; t += 100) {
            mNow += 100;
            pump();
        }
    }
}
