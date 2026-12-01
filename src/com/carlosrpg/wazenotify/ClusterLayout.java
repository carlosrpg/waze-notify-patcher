package com.carlosrpg.wazenotify;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Our part of Waze's instrument-cluster layout, on top of the ported JConfig patches (tools/port_jconfig.py), which
 * own the rest (ETA box, alert overlay, phone UI). When a Waze window is on a landscape display other than the
 * default one (the cluster), only a central ellipse of it is visible; there this shrinks Waze's turn-by-turn box and
 * moves it to the ellipse's north-west, puts the car marker just above the ETA box and moves Waze's speedometer
 * (with its speed-limit sign) to the car's right. Back on the centre display the turn box and speedometer are restored.
 *
 * Positions are fractions of the cluster window, matched to the car's 1920x720 cluster.
 */
public final class ClusterLayout implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "WazeCluster";

    private static final float navX = 0.4f, navTop = 0.3f, navScale = 0.8f;
    // car marker (JConfig's own height is 0.8; lower = higher on screen). The alert state has its own height (car.y.alert),
    // kept from when Waze's ETA changed shape during alerts. car.y puts the car where the speedometer sits, just
    // above the ETA box (emulator cluster at the car's 1920x720); speed.dx then moves the speedometer right, clear of it.
    private static final float carX = 0.5f, carY = 0.71f, carYAlert = 0.71f, speedDx = 0.03f, speedScale = 1.4f;

    /** True while a Waze window is on the cluster. */
    private static volatile boolean clusterActive;

    static final Handler MAIN = new Handler(Looper.getMainLooper());
    static Application app;
    private static View currentRoot;

    /** Called from NavNotifier.install (first thing in Application.onCreate). */
    static void install(Application application) {
        app = application;
        application.registerActivityLifecycleCallbacks(new ClusterLayout());
    }

    // ---- two windows: Waze's own moved to the cluster (the map), a second one on the centre display ---------------
    // QuickSettings moves Waze's window to the cluster, then opens a second one on the centre display.

    /** After the last centre window really closes, the cluster window waits this long, then closes too. */
    private static final long ORPHAN_MS = 2000;

    /** The Waze activity resumed on the centre display, while it stays resumed. */
    private static WeakReference<Activity> centre = new WeakReference<>(null);

    /** Every live Waze activity. */
    private static final List<WeakReference<Activity>> WINDOWS = new ArrayList<>();

    @Override public void onActivityCreated(Activity a, Bundle b) {
        WINDOWS.add(new WeakReference<>(a));
        attach(a);
    }
    @Override public void onActivityResumed(Activity a) {
        if (displayId(a) == Display.DEFAULT_DISPLAY) centre = new WeakReference<>(a);
        attach(a);
        Updater.onResume(a);
    }
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityPaused(Activity a) { if (centre.get() == a) centre = new WeakReference<>(null); }
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(final Activity a) {
        for (Iterator<WeakReference<Activity>> it = WINDOWS.iterator(); it.hasNext(); ) {
            Activity w = it.next().get();
            if (w == null || w == a) it.remove();
        }
        // closed while on the cluster: no window is left there, so the floating button goes too
        if (a.getWindow().getDecorView() == currentRoot) { currentRoot = null; clusterActive = false; }
        // Waze closed on the centre display (not recreated): the map on the cluster would stay without data
        if (a.isFinishing() && displayId(a) == Display.DEFAULT_DISPLAY) {
            MAIN.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!live(a.getClass(), true).isEmpty()) return;
                    for (Activity w : live(a.getClass(), false)) {
                        Log.i(TAG, "Waze closed on the centre display: closing its cluster window");
                        w.finish();
                    }
                }
            }, ORPHAN_MS);
        }
    }

    /** Live, not finishing windows of [kind], on the centre display or (false) on another one. */
    private static List<Activity> live(Class<?> kind, boolean onCentre) {
        List<Activity> out = new ArrayList<>();
        for (WeakReference<Activity> ref : WINDOWS) {
            Activity w = ref.get();
            if (w != null && w.getClass() == kind && !w.isFinishing() && !w.isDestroyed()
                    && (displayId(w) == Display.DEFAULT_DISPLAY) == onCentre) out.add(w);
        }
        return out;
    }

    /** Tasks with a Waze window on the cluster (main thread only). */
    private static final java.util.Set<Integer> CLUSTER_TASKS = new java.util.HashSet<>();

    /** The window from the cluster came back to the centre display (a bring-back, or a launcher reopening Waze picked
     *  its task) while the second Waze window is there too: two windows on one screen only stack. The second one
     *  closes and this one stays: it is Waze's own task, the one a launcher and the next send to the cluster find
     *  (the second window's task, opened as an extra one, is never reused). */
    private static void closeIfDuplicate(final Activity back) {
        if (otherCentreWindow(back) == null) return;
        Log.i(TAG, "window back from the cluster next to the second one: closing the second");
        MAIN.post(new Runnable() {
            @Override public void run() {
                if (back.isFinishing() || displayId(back) != Display.DEFAULT_DISPLAY) return;
                Activity second = otherCentreWindow(back);
                if (second != null) second.finish();
            }
        });
    }

    /** Another live window of [a]'s kind, in another task, on the centre display, or null. */
    private static Activity otherCentreWindow(Activity a) {
        for (Activity w : live(a.getClass(), true)) if (w.getTaskId() != a.getTaskId()) return w;
        return null;
    }

    /** Waze opens its other screens (trip overview, settings, ...) over the activity resumed last. Hooked into Waze's
     *  activity manager (tools/port_jconfig.py): a window resuming on the cluster while another is resumed on the
     *  centre display reports the centre one, so those screens open where they can be touched. */
    public static Activity activeActivity(Activity resumed) {
        Activity c = centre.get();
        return c != null && c != resumed && !c.isFinishing() && displayId(resumed) != Display.DEFAULT_DISPLAY ? c : resumed;
    }

    private static int displayId(Activity a) {
        try {
            return a.getWindowManager().getDefaultDisplay().getDisplayId();
        } catch (Throwable t) {
            return Display.DEFAULT_DISPLAY;
        }
    }

    /** Hooked at the start of Waze's activity manager's onActivityCreated (tools/port_jconfig.py). The manager keeps the
     *  last created main activity as the one its screens and dialogs go to; a window created on the cluster must not
     *  take that from the centre one, which is handed back to it after the manager has run. */
    public static void onWazeActivityCreated(final Object manager, final Activity created) {
        if (!(manager instanceof Application.ActivityLifecycleCallbacks) || displayId(created) == Display.DEFAULT_DISPLAY) return;
        MAIN.post(new Runnable() {
            @Override public void run() {
                List<Activity> c = live(created.getClass(), true);
                if (!c.isEmpty()) ((Application.ActivityLifecycleCallbacks) manager).onActivityCreated(c.get(0), null);
            }
        });
    }

    /** Hooked at the start of Waze's activity manager's onActivityDestroyed (tools/port_jconfig.py), which then
     *  forgets its main activity; with another window alive (the centre one first), that one is handed to the manager
     *  as just created, after the manager has run. */
    public static void onWazeActivityDestroyed(final Object manager, final Activity gone) {
        if (!(manager instanceof Application.ActivityLifecycleCallbacks)) return;
        MAIN.post(new Runnable() {
            @Override public void run() {
                List<Activity> c = live(gone.getClass(), true);
                if (c.isEmpty()) c = live(gone.getClass(), false);
                c.remove(gone);
                if (!c.isEmpty()) ((Application.ActivityLifecycleCallbacks) manager).onActivityCreated(c.get(0), null);
            }
        });
    }

    /** One layout listener per window; it re-checks the display on every pass, so a move between displays is seen. */
    private static void attach(final Activity a) {
        try {
            final View root = a.getWindow().getDecorView();
            if (root.getTag(R_LISTENER) != null) return;
            ViewTreeObserver.OnGlobalLayoutListener l = new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() { apply(a, root); }
            };
            root.setTag(R_LISTENER, l);
            root.getViewTreeObserver().addOnGlobalLayoutListener(l);
        } catch (Throwable t) {
            Log.w(TAG, "attach failed", t);
        }
    }

    // A tag key needs a resource-id-shaped int; these are in the app package range and unused by Waze.
    private static final int R_LISTENER = 0x7f5a7e01;
    private static final int R_ON_CLUSTER = 0x7f5a7e02;

    static boolean onCluster() { return clusterActive; }

    private static boolean onCluster(View root) {
        Display d = root.getDisplay();
        return d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY && root.getWidth() > root.getHeight();
    }

    private static void apply(Activity a, View root) {
        try {
            boolean cluster = onCluster(root);
            boolean was = Boolean.TRUE.equals(root.getTag(R_ON_CLUSTER));
            root.setTag(R_ON_CLUSTER, cluster);
            trackMap(root, cluster);
            // A move between displays recreates the activity (the density changes), so the task is what remembers it.
            if (cluster) CLUSTER_TASKS.add(a.getTaskId());
            else if (root.getDisplay() != null && root.getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY
                    && CLUSTER_TASKS.remove(a.getTaskId())) closeIfDuplicate(a);
            View nav = navBox(root);
            View speed = byName(root, "Speedometer");   // holds the dial and the speed-limit sign
            if (cluster) {
                currentRoot = root;
                clusterActive = true;
                if (nav != null) placeNav(root, nav);
                if (speed != null) {
                    // the shifted view leaves its (dial-sized) parents, which would clip it
                    for (ViewParent p = speed.getParent(); p instanceof ViewGroup && p != root; p = p.getParent()) {
                        if (((ViewGroup) p).getClipChildren()) ((ViewGroup) p).setClipChildren(false);
                    }
                    // grow from the left edge, away from the car
                    speed.setPivotX(0f);
                    speed.setPivotY(speed.getHeight() / 2f);
                    speed.setScaleX(speedScale);
                    speed.setScaleY(speedScale);
                    float tx = speedDx * root.getWidth();
                    if (Math.abs(tx - speed.getTranslationX()) > 0.5f) speed.setTranslationX(tx);
                }
                startReanchor();
            } else if (was) {
                if (nav != null) { nav.setScaleX(1f); nav.setScaleY(1f); nav.setTranslationX(0f); nav.setTranslationY(0f); }
                if (speed != null) { speed.setScaleX(1f); speed.setScaleY(1f); speed.setTranslationX(0f); }
                if (currentRoot == root) { currentRoot = null; clusterActive = false; }
            }
        } catch (Throwable t) {
            Log.w(TAG, "apply failed", t);
        }
    }

    /** Waze's turn-by-turn box: the parent of its lane-guidance view (resource names survive obfuscation). */
    private static View navBox(View root) {
        View lane = byName(root, "laneGuidanceView");
        return lane != null && lane.getParent() instanceof View ? (View) lane.getParent() : null;
    }

    private static View byName(View root, String idName) {
        int id = root.getResources().getIdentifier(idName, "id", root.getContext().getPackageName());
        return id == 0 ? null : root.findViewById(id);
    }

    /** Scale about the top-left corner, then put the box's top centre at (navX, navTop) of the window. */
    private static void placeNav(View root, View nav) {
        if (nav.getWidth() == 0) return;
        nav.setPivotX(0f);
        nav.setPivotY(0f);
        nav.setScaleX(navScale);
        nav.setScaleY(navScale);
        int[] loc = new int[2];
        nav.getLocationInWindow(loc);   // with pivot (0,0) this is the laid-out corner plus the current translation
        float baseX = loc[0] - nav.getTranslationX(), baseY = loc[1] - nav.getTranslationY();
        float tx = navX * root.getWidth() - navScale * nav.getWidth() / 2f - baseX;
        float ty = navTop * root.getHeight() - baseY;
        if (Math.abs(tx - nav.getTranslationX()) > 0.5f) nav.setTranslationX(tx);
        if (Math.abs(ty - nav.getTranslationY()) > 0.5f) nav.setTranslationY(ty);
    }

    /** Compose's size-animation clip (tools/port_jconfig.py routes it here): off on the cluster, where it would cut
     *  the enlarged speedometer back to its own box on every speed update. */
    public static boolean sizeClip(boolean compose) { return compose && !clusterActive; }

    // ---- ETA box ----------------------------------------------------------------------------------------------
    // While an alert shows, Waze hides its ETA drawer (the centred box on the cluster) and shows a full-width compact
    // bar instead. tools/port_jconfig.py routes both visibility flags here: on the cluster the box always stays.

    public static boolean etaDrawerVisible(boolean waze) { return clusterActive || waze; }

    public static boolean compactEtaVisible(boolean waze) { return !clusterActive && waze; }

    // ---- car marker -----------------------------------------------------------------------------------------
    // Waze can show a window on the cluster and another on the centre display at once (QuickSettings opens a second
    // one), each with its own native map. So the car position and viewport are decided per map, at the two native
    // calls that carry the map id (tools/port_jconfig.py routes them here): a map whose window is on the cluster gets
    // the whole window as viewport and the car at (car.x, car.y); any other map keeps Waze's own values.

    /** Map id -> whether its window is on the cluster; written on the main thread by each window's layout pass,
     *  read from Waze's map threads. */
    private static final Map<String, Boolean> CLUSTER_MAPS = new ConcurrentHashMap<>();

    static boolean mapOnCluster(String mapId) { return mapId != null && Boolean.TRUE.equals(CLUSTER_MAPS.get(mapId)); }

    /** Records which display window [root]'s map is on. */
    private static void trackMap(View root, boolean cluster) {
        View map = byName(root, "wazeMapAndroidView");
        String id = map == null ? null : mapIdOf(map);
        if (id == null) return;
        Boolean was = CLUSTER_MAPS.put(id, cluster);
        if (!Boolean.valueOf(cluster).equals(was)) Log.i(TAG, "map " + id + (cluster ? " on the cluster" : " on the centre display"));
        // A map new on the cluster may have placed its car before this pass knew where it is: re-anchor it from now on.
        Object manager = MANAGERS.get(id);
        if (cluster && !Boolean.TRUE.equals(was) && manager != null) {
            mapManager = manager;
            mapId = id;
            // and its bounds again, now with the whole window as viewport
            byte[] last = LAST_BOUNDS.get(id);
            if (last != null) {
                try {
                    Method m = manager.getClass().getDeclaredMethod("nativeUpdateMapBounds", String.class, byte[].class);
                    m.setAccessible(true);
                    m.invoke(manager, id, bounds(id, last));
                } catch (Throwable t) {
                    Log.w(TAG, "re-sending the cluster map's bounds failed", t);
                }
            }
        }
    }

    /** Map id -> the last MapBounds Waze sent for it, as Waze built them. */
    private static final Map<String, byte[]> LAST_BOUNDS = new ConcurrentHashMap<>();

    /** Map id -> the WazeMapNativeManager that addresses it (see rememberMap). */
    private static final Map<String, Object> MANAGERS = new ConcurrentHashMap<>();

    /** The id of the native map a map view draws: the mapId of the NativeMapTouchController the view holds. */
    private static String mapIdOf(View map) {
        for (Class<?> c = map.getClass(); c != null && c != View.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getType().isPrimitive()) continue;
                try {
                    f.setAccessible(true);
                    Object o = f.get(map);
                    if (o == null || !"com.waze.map.NativeMapTouchController".equals(o.getClass().getName())) continue;
                    Field id = o.getClass().getDeclaredField("mapId");
                    id.setAccessible(true);
                    return (String) id.get(o);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** The car's x for map [mapId] (hooked before Waze's nativeSetUserLocationOffset). */
    public static float offsetX(String mapId, float x, float y, boolean animate) {
        JconfigBridge.offsetX(mapId, x, y, animate);   // JConfig's rule keeps its own state current; its value is not used
        return mapOnCluster(mapId) ? carX : x;
    }

    /** The car's y for map [mapId] (hooked before Waze's nativeSetUserLocationOffset). */
    public static float offsetY(String mapId, float x, float y, boolean animate) {
        return mapOnCluster(mapId) ? carYNow() : y;
    }

    /** Map [mapId]'s serialized MapBounds (hooked before Waze's nativeUpdateMapBounds): on the cluster the whole
     *  window is the viewport and the car sits at (car.x, car.y). Waze otherwise sometimes leaves room in the
     *  viewport for the ETA drawer and sometimes not, which put the car at two different heights. */
    public static byte[] bounds(String mapId, byte[] bytes) {
        if (mapId != null && bytes != null) LAST_BOUNDS.put(mapId, bytes);
        if (!mapOnCluster(mapId)) return bytes;
        try {
            Class<?> mb = Class.forName("com.waze.jni.protos.map.MapBounds");
            Object b = builder(mb, mb.getMethod("parseFrom", byte[].class).invoke(null, (Object) bytes));
            if ((Boolean) call(b, "hasViewPort")) {
                Class<?> vp = Class.forName("com.waze.jni.protos.map.RelativeViewPort");
                Object v = builder(vp, call(b, "getViewPort"));
                for (String s : new String[] {"setWidth", "setHeight"}) v.getClass().getMethod(s, float.class).invoke(v, 1f);
                for (String s : new String[] {"setOffsetX", "setOffsetY"}) v.getClass().getMethod(s, float.class).invoke(v, 0f);
                set(b, "setViewPort", vp, call(v, "build"));
            }
            replacePosition(b, "ContinuouslyTrackUserLocation", "UserLocationPositionPercentage");
            replacePosition(b, "FitCoordinate", "PositionPercentage");
            return (byte[]) call(call(b, "build"), "toByteArray");
        } catch (Throwable t) {
            Log.w(TAG, "cluster map bounds failed", t);
            return bytes;
        }
    }

    /** In MapBounds builder [b], the sub-message [sub]'s position field [pos], when set, becomes (car.x, car.y). */
    private static void replacePosition(Object b, String sub, String pos) throws Exception {
        if (!(Boolean) call(b, "has" + sub)) return;
        Object m = call(b, "get" + sub);
        if (!(Boolean) call(m, "has" + pos)) return;
        Class<?> pp = Class.forName("com.waze.jni.protos.map.MapBounds$PositionPercentage");
        Object p = builder(pp, call(m, "get" + pos));
        p.getClass().getMethod("setXPercentage", float.class).invoke(p, carX);
        p.getClass().getMethod("setYPercentage", float.class).invoke(p, carYNow());
        Object mb2 = builder(m.getClass(), m);
        set(mb2, "set" + pos, pp, call(p, "build"));
        set(b, "set" + sub, m.getClass(), call(mb2, "build"));
    }

    private static Object builder(Class<?> c, Object msg) throws Exception { return c.getMethod("newBuilder", c).invoke(null, msg); }

    private static Object call(Object o, String name) throws Exception { return o.getClass().getMethod(name).invoke(o); }

    private static void set(Object b, String name, Class<?> type, Object v) throws Exception { b.getClass().getMethod(name, type).invoke(b, v); }

    private static Field alertActive;
    /** car.y, or car.y.alert while JConfig's cluster alert is up (its ClusterAlertOverlay.sActive). */
    private static float carYNow() {
        try {
            if (alertActive == null) {
                alertActive = Class.forName("com.waze.patches.ClusterAlertOverlay").getDeclaredField("sActive");
                alertActive.setAccessible(true);
            }
            return alertActive.getBoolean(null) ? carYAlert : carY;
        } catch (Throwable t) {
            return carY;
        }
    }

    // Waze sometimes puts its own car position back (camera changes, moving between displays) and the newer Waze no
    // longer has the camera calls JConfig re-anchored after. So while on the cluster the offset is re-applied every
    // REANCHOR_MS through the same native call Waze uses: the car snaps back to (car.x, car.y) within that time.
    private static final long REANCHOR_MS = 2000;
    private static volatile Object mapManager;
    private static volatile String mapId;
    private static Method setOffset;
    private static boolean reanchoring;

    /** Hooked before Waze's nativeSetUserLocationOffset (tools/port_jconfig.py): remember the map it addresses when
     *  that map is on the cluster (a centre-display map must not be re-anchored). */
    public static void rememberMap(Object manager, String id) {
        if (id != null) MANAGERS.put(id, manager);
        if (!mapOnCluster(id)) return;
        mapManager = manager;
        mapId = id;
    }

    private static final Runnable REANCHOR = new Runnable() {
        @Override public void run() {
            if (!clusterActive) { reanchoring = false; return; }
            Object m = mapManager;
            String id = mapId;
            if (m != null && id != null) {
                try {
                    if (setOffset == null) {
                        setOffset = m.getClass().getDeclaredMethod("nativeSetUserLocationOffset",
                                String.class, float.class, float.class, boolean.class);
                        setOffset.setAccessible(true);
                    }
                    setOffset.invoke(m, id, carX, carYNow(), false);
                } catch (Throwable t) {
                    Log.w(TAG, "re-anchoring the car failed; stopping", t);
                    reanchoring = false;
                    return;
                }
            }
            MAIN.postDelayed(this, REANCHOR_MS);
        }
    };

    private static void startReanchor() {
        if (reanchoring) return;
        reanchoring = true;
        MAIN.postDelayed(REANCHOR, 500);
    }
}
