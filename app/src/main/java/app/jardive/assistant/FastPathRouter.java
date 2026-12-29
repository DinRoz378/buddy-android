package app.jardive.assistant;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;

import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-Token Local Fast-Path Router.
 *
 * Intercepts simple single-intent commands locally before invoking the proot CLI agent:
 *   - "open <app_name>"
 *   - "go back" / "back"
 *   - "go home" / "home"
 *   - "scroll down" / "scroll up"
 *   - "take screenshot" / "screenshot"
 *   - "flashlight on" / "flashlight off"
 *
 * Executes in <100ms for 0 API tokens. Returns a human-readable confirmation string if handled,
 * or null to fall through to the CLI agent.
 */
final class FastPathRouter {
    private static final Pattern OPEN_APP = Pattern.compile("^open\\s+(?:the\\s+)?(.+?)\\s*[.!?]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern GO_BACK = Pattern.compile("^(?:go\\s+)?back\\s*[.!?]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern GO_HOME = Pattern.compile("^(?:go\\s+)?home\\s*[.!?]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCROLL = Pattern.compile("^scroll\\s+(up|down)\\s*[.!?]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCREENSHOT = Pattern.compile("^(?:take\\s+(?:a\\s+)?)?screenshot\\s*[.!?]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FLASHLIGHT = Pattern.compile("^(?:turn\\s+)?(?:the\\s+)?(?:flashlight|torch)\\s+(on|off)\\s*[.!?]*$", Pattern.CASE_INSENSITIVE);

    private FastPathRouter() {
    }

    /** Attempts to handle a user command locally for 0 tokens. Returns reply text or null. */
    static String tryExecute(Context c, String rawText) {
        if (rawText == null) return null;
        String text = rawText.trim();
        if (text.isEmpty() || text.length() > 64 || text.contains("\n")) return null;

        if (GO_BACK.matcher(text).matches()) {
            if (dispatchPress("back")) {
                QuotaGuard.recordFastPath(c);
                return "Went back.";
            }
            return null;
        }
        if (GO_HOME.matcher(text).matches()) {
            if (dispatchPress("home")) {
                QuotaGuard.recordFastPath(c);
                return "Went home.";
            }
            return null;
        }
        Matcher scrollM = SCROLL.matcher(text);
        if (scrollM.matches()) {
            String dir = scrollM.group(1).toLowerCase(Locale.ROOT);
            if (dispatchScroll(dir)) {
                QuotaGuard.recordFastPath(c);
                return "Scrolled " + dir + ".";
            }
            return null;
        }
        if (SCREENSHOT.matcher(text).matches()) {
            if (dispatchGlobalScreenshot()) {
                QuotaGuard.recordFastPath(c);
                return "Took a screenshot.";
            }
            return null;
        }
        Matcher flashM = FLASHLIGHT.matcher(text);
        if (flashM.matches()) {
            boolean on = "on".equalsIgnoreCase(flashM.group(1));
            if (setFlashlight(c, on)) {
                QuotaGuard.recordFastPath(c);
                return on ? "Flashlight turned on." : "Flashlight turned off.";
            }
            return null;
        }
        Matcher openM = OPEN_APP.matcher(text);
        if (openM.matches()) {
            String target = openM.group(1).trim();
            // Avoid hijacking compound instructions like "open chrome and search for..."
            if (target.toLowerCase(Locale.ROOT).contains(" and ") || target.split("\\s+").length > 4) {
                return null;
            }
            String launched = launchAppByName(c, target);
            if (launched != null) {
                QuotaGuard.recordFastPath(c);
                return "Opened " + launched + ".";
            }
        }
        return null;
    }

    private static boolean dispatchPress(String button) {
        try {
            ScreenLayer layer = BuddyCore.get() == null ? null : BuddyCore.get().screen();
            if (layer == null || !layer.ready()) return false;
            layer.call("press", new JSONObject().put("button", button), ScreenCall.current(BuddyCore.get()));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean dispatchScroll(String direction) {
        try {
            ScreenLayer layer = BuddyCore.get() == null ? null : BuddyCore.get().screen();
            if (layer == null || !layer.ready()) return false;
            layer.call("scroll", new JSONObject().put("direction", direction), ScreenCall.current(BuddyCore.get()));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean dispatchGlobalScreenshot() {
        try {
            ScreenLayer layer = BuddyCore.get() == null ? null : BuddyCore.get().screen();
            if (layer == null || !layer.ready()) return false;
            // Use the system screenshot global action when available on Android 9+
            if (layer instanceof android.accessibilityservice.AccessibilityService) {
                return ((android.accessibilityservice.AccessibilityService) layer)
                        .performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean setFlashlight(Context c, boolean on) {
        try {
            CameraManager cm = c.getSystemService(CameraManager.class);
            if (cm == null) return false;
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                Boolean hasFlash = cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (Boolean.TRUE.equals(hasFlash) && facing != null
                        && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cm.setTorchMode(id, on);
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String launchAppByName(Context c, String query) {
        try {
            PackageManager pm = c.getPackageManager();
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> apps = pm.queryIntentActivities(q, 0);
            String needle = query.toLowerCase(Locale.ROOT);
            ResolveInfo exact = null, partial = null;
            for (ResolveInfo ri : apps) {
                String label = ri.loadLabel(pm).toString().trim();
                String low = label.toLowerCase(Locale.ROOT);
                String pkg = ri.activityInfo.packageName.toLowerCase(Locale.ROOT);
                if (low.equals(needle) || pkg.equals(needle)) {
                    exact = ri;
                    break;
                }
                if (partial == null && (low.startsWith(needle) || low.contains(needle))) {
                    partial = ri;
                }
            }
            ResolveInfo chosen = exact != null ? exact : partial;
            if (chosen == null) return null;
            Intent launch = pm.getLaunchIntentForPackage(chosen.activityInfo.packageName);
            if (launch == null) return null;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(launch);
            return chosen.loadLabel(pm).toString().trim();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
