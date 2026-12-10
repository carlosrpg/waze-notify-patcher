package com.carlosrpg.wazenotify;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Each Waze window shows its own popup for an alert (speed trap, bump, pothole, ...), and each popup, as it shows,
 *  tells Waze's native layer the alert started and to play its sound: with the cluster window open every alert was
 *  announced twice. tools/cluster_activity.py routes those native calls here; a repeat of the same call for the same
 *  alert within {@link #WINDOW_MS} is dropped, whichever window sent it. No Android types, so test/ can run it. */
public final class AlertOnce {
    static final long WINDOW_MS = 5000;
    private static final Map<String, Long> LAST = new HashMap<>();

    private AlertOnce() {}

    /** Whether the native call [kind] for the alert [id] (its AlerterId proto; null when it has none) should reach
     *  Waze at [nowMs]: not when the same call for the same alert got through less than WINDOW_MS ago. */
    static synchronized boolean first(String kind, byte[] id, long nowMs) {
        for (Iterator<Long> it = LAST.values().iterator(); it.hasNext(); ) {
            if (nowMs - it.next() >= WINDOW_MS) it.remove();
        }
        String key = kind + Arrays.toString(id);
        if (LAST.containsKey(key)) return false;
        LAST.put(key, nowMs);
        return true;
    }

    public static void onAlertStart(Object manager, byte[] id) { call(manager, "onAlertStartNTV", id); }

    public static void playSound(Object manager, byte[] id) { call(manager, "playSoundNTV", id); }

    public static void playZoneAlertExitSound(Object manager) { call(manager, "playZoneAlertExitSoundNTV", null); }

    private static void call(Object manager, String method, byte[] id) {
        if (!first(method, id, System.nanoTime() / 1_000_000)) return;
        try {
            if (id == null) manager.getClass().getMethod(method).invoke(manager);
            else manager.getClass().getMethod(method, byte[].class).invoke(manager, (Object) id);
        } catch (Throwable t) {
            System.err.println("WazeCluster: " + method + " failed: " + t);
        }
    }
}
