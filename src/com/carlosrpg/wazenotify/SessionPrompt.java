package com.carlosrpg.wazenotify;

import android.util.Log;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Waze asks "Use Waze here and not on your phone?" when the same account is driving on a phone. On the car that prompt
 * opened in the window that then went to the cluster, where it cannot be touched and blocks Waze. It is answered
 * "Use here" at once: hooked at the start of the prompt's view model's builder (tools/port_jconfig.py), which passes
 * the name of its "use here" method; the answer is posted, so it runs after the prompt has been built.
 */
public final class SessionPrompt {
    private static final String TAG = "WazeSessionPrompt";
    private static final Map<Object, Boolean> ANSWERED = Collections.synchronizedMap(new WeakHashMap<Object, Boolean>());

    private SessionPrompt() {}

    public static void useHere(final Object viewModel, final String useHereMethod) {
        if (ANSWERED.put(viewModel, Boolean.TRUE) != null) return;
        ClusterLayout.MAIN.post(new Runnable() {
            @Override public void run() {
                try {
                    viewModel.getClass().getMethod(useHereMethod).invoke(viewModel);
                    Log.i(TAG, "use Waze here: answered");
                } catch (Throwable t) {
                    Log.w(TAG, "answering the prompt failed", t);
                }
            }
        });
    }
}
