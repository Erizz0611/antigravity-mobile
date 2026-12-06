package com.erizz.antigravity;

import android.app.Application;
import android.content.Context;

import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;

/** Application class holding the shared GeckoRuntime instance. */
public class AntigravityApp extends Application {

    private static GeckoRuntime runtime;

    public static synchronized GeckoRuntime getRuntime(Context context) {
        if (runtime == null) {
            GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                    .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_DARK)
                    .doubleTapZoomingEnabled(false)
                    .automaticFontSizeAdjustment(true)
                    .consoleOutput(false)
                    .build();
            runtime = GeckoRuntime.create(context.getApplicationContext(), settings);
            runtime.getWebExtensionController()
                    .installBuiltIn("resource://android/assets/extensions/antigravity-ui/");
        }
        return runtime;
    }
}
