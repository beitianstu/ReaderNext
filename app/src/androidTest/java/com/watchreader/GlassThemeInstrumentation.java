package com.watchreader;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import com.watchreader.phone.PhoneMainActivity;
import com.watchreader.phone.ReaderHeaderPreviewActivity;
import java.io.File;
import java.io.FileOutputStream;

/** Exercises real settings, persistence, live material changes and the native Canvas reader. */
public final class GlassThemeInstrumentation extends Instrumentation {
    private static final String STYLE = "appVisualStyle", BLUR = "appScrollEdgeBlur", PAPER = "readingTheme";
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        SharedPreferences prefs = getTargetContext().getSharedPreferences("watchreader", Context.MODE_PRIVATE);
        boolean hadStyle = prefs.contains(STYLE), hadBlur = prefs.contains(BLUR), hadPaper = prefs.contains(PAPER);
        String oldStyle = prefs.getString(STYLE, "solid"), oldPaper = prefs.getString(PAPER, "system");
        boolean oldBlur = prefs.getBoolean(BLUR, false);
        Activity settings = null;
        ReaderHeaderPreviewActivity reader = null;
        try {
            require(android.os.Build.VERSION.SDK_INT >= 33, "API33+ test device");
            prefs.edit().putString(STYLE, "solid").putBoolean(BLUR, false).putString(PAPER, "paper").commit();
            settings = startActivitySync(new Intent(getTargetContext(), PhoneMainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("com.watchreader.phone.extra.ROOT_TAB", "settings"));
            settle();
            save("settings-solid.png");
            tapText("纯色"); tapText("LiquidGlass"); tapText("取消");
            require("solid".equals(prefs.getString(STYLE, "")), "Cancel leaves solid selected");
            tapText("纯色"); tapText("LiquidGlass"); tapText("启用"); settle();
            require("liquid_glass".equals(prefs.getString(STYLE, "")), "Settings persists glass choice");
            require("paper".equals(prefs.getString(PAPER, "")), "Material choice preserves paper palette");
            require(!prefs.getBoolean(BLUR, true), "Glass and scroll-edge blur are independent");
            save("settings-glass-light.png");
            AccessibilityNodeInfo toggle = waitNode(null, true);
            tap(toggle);
            settle();
            require(prefs.getBoolean(BLUR, false), "Independent blur switch persists");
            prefs.edit().putString(PAPER, "night").commit(); settle(); save("settings-glass-dark.png");
            require("liquid_glass".equals(prefs.getString(STYLE, "")), "Dark palette preserves surface choice");
            Activity finishSettings = settings;
            runOnMainSync(finishSettings::finish); settings = null; settle();

            reader = (ReaderHeaderPreviewActivity) startActivitySync(new Intent(getTargetContext(), ReaderHeaderPreviewActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("surfaceStyle", "liquid_glass").putExtra("headerFontScale", 1f));
            settle();
            ReaderHeaderPreviewActivity target = reader;
            int[] anchor = new int[2]; int[] background = new int[1];
            runOnMainSync(() -> {
                require(target.getHasGlass(), "Recreated activity obtains official glass material");
                target.getReader().restoreTo(400);
                background[0] = target.getMaterialBackground();
            });
            settle();
            runOnMainSync(() -> { anchor[0] = target.getReader().getCharOffset(); target.setControls(true); });
            settle(); save("reader-glass.png");
            runOnMainSync(() -> {
                require(target.hasWindowFocus(), "Native reading controls remain interactive");
                require(target.getReader().getCharOffset() == anchor[0], "Opening glass controls preserves reading anchor");
                target.setSurfaceStyle("solid");
            });
            settle();
            runOnMainSync(() -> {
                require(!target.getHasGlass(), "Live material switch returns to solid");
                require(target.getMaterialBackground() == background[0], "Live material switch preserves palette");
                require(target.getReader().getCharOffset() == anchor[0], "Material switch preserves reading anchor");
                target.setControls(false);
                anchor[1] = target.getReader().getPageCount();
            });
            result.putString("stream", "PASS: real settings cancel/enable, independent blur, saved style, light/dark glass, native Canvas reader, live solid fallback, stable reading anchor; pages=" + anchor[1] + "\n");
        } catch (Throwable e) { result.putString("stream", "FAIL: " + e + "\n"); }
        finally {
            Activity s = settings; ReaderHeaderPreviewActivity r = reader;
            if (s != null) runOnMainSync(s::finish);
            if (r != null) runOnMainSync(r::finish);
            SharedPreferences.Editor restore = prefs.edit();
            if (hadStyle) restore.putString(STYLE, oldStyle); else restore.remove(STYLE);
            if (hadBlur) restore.putBoolean(BLUR, oldBlur); else restore.remove(BLUR);
            if (hadPaper) restore.putString(PAPER, oldPaper); else restore.remove(PAPER);
            restore.commit();
        }
        finish(result.getString("stream", "").startsWith("PASS") ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private AccessibilityNodeInfo search(AccessibilityNodeInfo node, String text, boolean checkable) {
        if (node == null) return null;
        if (node.isVisibleToUser() && (checkable ? node.isCheckable() : text.contentEquals(node.getText() == null ? "" : node.getText()))) return node;
        for (int i = 0; i < node.getChildCount(); i++) { AccessibilityNodeInfo found = search(node.getChild(i), text, checkable); if (found != null) return found; }
        return null;
    }
    private AccessibilityNodeInfo waitNode(String text, boolean checkable) {
        for (int i = 0; i < 15; i++) {
            AccessibilityNodeInfo node = search(getUiAutomation().getRootInActiveWindow(), text, checkable);
            if (node != null) return node;
            SystemClock.sleep(200);
        }
        throw new AssertionError("Visible control missing: " + (checkable ? "blur switch" : text));
    }
    private void tapText(String text) { tap(waitNode(text, false)); settle(); }
    private void tap(AccessibilityNodeInfo node) {
        Rect bounds = new Rect(); node.getBoundsInScreen(bounds);
        require(!bounds.isEmpty(), "Control has touch bounds");
        long now = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN); getUiAutomation().injectInputEvent(down, true); down.recycle();
        MotionEvent up = MotionEvent.obtain(now, now + 60, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY(), 0);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN); getUiAutomation().injectInputEvent(up, true); up.recycle();
    }
    private void save(String name) throws Exception {
        Bitmap shot = getUiAutomation().takeScreenshot(); require(shot != null, "Screenshot");
        File dir = new File(getTargetContext().getExternalFilesDir(null), "reader-next-glass-tests");
        require(dir.isDirectory() || dir.mkdirs(), "Evidence directory");
        try (FileOutputStream out = new FileOutputStream(new File(dir, name))) { shot.compress(Bitmap.CompressFormat.PNG, 100, out); }
        shot.recycle();
    }
    private void settle() { waitForIdleSync(); SystemClock.sleep(900); waitForIdleSync(); }
    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
