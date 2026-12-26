package com.watchreader;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.SystemClock;
import com.watchreader.phone.ReaderHeaderPreviewActivity;
import java.io.File;
import java.io.FileOutputStream;

/** Actual Compose header bounds versus ReaderView body; no library/account/network state. */
@android.annotation.TargetApi(33)
public final class TopInsetInstrumentation extends Instrumentation {
    private final StringBuilder evidence = new StringBuilder();
    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }
    @Override public void onStart() {
        Bundle result = new Bundle();
        if (android.os.Build.VERSION.SDK_INT < 33) {
            result.putString("stream", "SKIP: themed icon check requires API33+\n");
            finish(Activity.RESULT_CANCELED, result); return;
        }
        try {
            checkHeader(3f, true);
            checkHeader(3f, false);
            checkHeader(1f, false);
            checkChapterEndEntry();
            checkIcons();
            result.putString("stream", "PASS: legacy overlap reproduced; measured header clears first glyph, normal/large fonts, chrome toggle preserves inset/anchor, adaptive and Monet icons\n" + evidence);
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", "FAIL: " + error + "\n" + evidence);
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void checkHeader(float scale, boolean legacy) throws Exception {
        Intent intent = new Intent(getTargetContext(), ReaderHeaderPreviewActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("headerFontScale", scale)
            .putExtra("legacyFixedInset", legacy);
        ReaderHeaderPreviewActivity activity = (ReaderHeaderPreviewActivity) startActivitySync(intent);
        try {
            settle();
            float[] geometry = new float[6];
            Bitmap[] bodyImage = new Bitmap[1];
            runOnMainSync(() -> {
                try {
                    require(activity.hasWindowFocus(), "Synthetic reading window must be in foreground, without system panels");
                    ReaderView reader = activity.getReader();
                    java.lang.reflect.Field field = ReaderView.class.getDeclaredField("textTop");
                    field.setAccessible(true);
                    int[] location = new int[2]; reader.getLocationOnScreen(location);
                    geometry[0] = field.getFloat(reader) + location[1];
                    geometry[1] = getTargetContext().getResources().getDisplayMetrics().density;
                    geometry[2] = reader.getCharOffset();
                    java.lang.reflect.Field paintField = ReaderView.class.getDeclaredField("bodyPaint"); paintField.setAccessible(true);
                    android.graphics.Paint paint = (android.graphics.Paint) paintField.get(reader);
                    android.graphics.Paint.FontMetrics metrics = paint.getFontMetrics();
                    geometry[3] = metrics.bottom - metrics.top;
                    geometry[4] = location[0]; geometry[5] = location[1];
                    require(reader.getWidth() > 0 && reader.getHeight() > 0, "Reader laid out");
                    bodyImage[0] = Bitmap.createBitmap(reader.getWidth(), reader.getHeight(), Bitmap.Config.ARGB_8888);
                    reader.draw(new Canvas(bodyImage[0]));
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            Bitmap screen = getUiAutomation().takeScreenshot();
            saveBitmap(screen, "topclip-" + (legacy ? "legacy" : "fixed") + "-" + scale + ".png");
            int ink = 0, covered = 0;
            int firstY = Math.max(0, (int) (geometry[0] - geometry[5]));
            int lastY = Math.min(bodyImage[0].getHeight(), (int) Math.ceil(firstY + geometry[3]));
            for (int y = firstY; y < lastY; y++) for (int x = 0; x < bodyImage[0].getWidth(); x++) {
                int expected = bodyImage[0].getPixel(x, y);
                if (android.graphics.Color.red(expected) < 100 && android.graphics.Color.green(expected) < 100 && android.graphics.Color.blue(expected) < 100) {
                    int sx = x + (int) geometry[4], sy = y + (int) geometry[5];
                    require(sx >= 0 && sx < screen.getWidth() && sy >= 0 && sy < screen.getHeight(), "Glyph lies in visible window");
                    int actual = screen.getPixel(sx, sy); ink++;
                    if (android.graphics.Color.red(actual) > 140 || android.graphics.Color.green(actual) > 140 || android.graphics.Color.blue(actual) > 140) covered++;
                }
            }
            require(ink > 100, "First glyph row rendered");
            float missing = covered / (float) ink;
            evidence.append("scale=").append(scale).append(" legacy=").append(legacy)
                .append(" bodyTop=").append(geometry[0]).append(" ink=").append(ink)
                .append(" covered=").append(covered).append(" missingFraction=").append(missing).append('\n');
            if (legacy) require(missing > .08f, "Old 78dp reservation visibly covers first glyphs");
            else require(missing < .035f, "First glyph pixels remain visible below measured header");
            bodyImage[0].recycle(); screen.recycle();
            if (!legacy) {
                runOnMainSync(() -> activity.getReader().restoreTo(400)); settle();
                runOnMainSync(() -> geometry[2] = activity.getReader().getCharOffset());
                require(geometry[2] > 0, "Check toggle from a nonzero reading anchor");
                runOnMainSync(() -> activity.setControls(true)); settle();
                runOnMainSync(() -> activity.setControls(false)); settle();
                runOnMainSync(() -> {
                    try {
                        java.lang.reflect.Field field = ReaderView.class.getDeclaredField("textTop"); field.setAccessible(true);
                        int[] location = new int[2]; activity.getReader().getLocationOnScreen(location);
                        require(Math.abs(field.getFloat(activity.getReader()) + location[1] - geometry[0]) < 1f,
                            "Chrome toggle does not repaginate content area");
                        require(activity.getReader().getCharOffset() == (int) geometry[2], "Chrome toggle preserves character anchor");
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
            }
        } finally { runOnMainSync(activity::finish); settle(); }
    }

    private void checkIcons() throws Exception {
        Drawable drawable = getTargetContext().getDrawable(getTargetContext().getApplicationInfo().icon);
        require(drawable instanceof AdaptiveIconDrawable, "Manifest resolves adaptive icon");
        AdaptiveIconDrawable icon = (AdaptiveIconDrawable) drawable;
        require(icon.getMonochrome() != null, "API33 monochrome mask exists");
        saveDrawable(icon, "icon-adaptive-default.png");
        int background = getTargetContext().getColor(android.R.color.system_accent1_100);
        int foreground = getTargetContext().getColor(android.R.color.system_accent1_800);
        Drawable mono = icon.getMonochrome().mutate(); mono.setTint(foreground);
        saveDrawable(new AdaptiveIconDrawable(new ColorDrawable(background), mono), "icon-monet-light.png");
        Drawable darkMono = getTargetContext().getDrawable(getTargetContext().getApplicationInfo().icon);
        Drawable darkMask = ((AdaptiveIconDrawable) darkMono).getMonochrome().mutate(); darkMask.setTint(background);
        saveDrawable(new AdaptiveIconDrawable(new ColorDrawable(foreground), darkMask), "icon-monet-dark.png");
        evidence.append("monetBackground=").append(Integer.toHexString(background))
            .append(" monetForeground=").append(Integer.toHexString(foreground)).append('\n');
    }

    private void checkChapterEndEntry() {
        Intent intent = new Intent(getTargetContext(), ReaderHeaderPreviewActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("headerFontScale", 3f).putExtra("enterAtEnd", true);
        ReaderHeaderPreviewActivity activity = (ReaderHeaderPreviewActivity) startActivitySync(intent);
        try {
            settle();
            runOnMainSync(() -> {
                ReaderView reader = activity.getReader();
                require(reader.getCharOffset() > 0 && reader.getPageIndex() == reader.getPageCount() - 1,
                    "Measured header preserves pending chapter-end entry on first layout");
                evidence.append("chapterEndPage=").append(reader.getPageIndex())
                    .append(" total=").append(reader.getPageCount()).append('\n');
            });
        } finally { runOnMainSync(activity::finish); settle(); }
    }

    private void saveDrawable(Drawable drawable, String name) throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, 512, 512); drawable.draw(new Canvas(bitmap));
        saveBitmap(bitmap, name); bitmap.recycle();
    }
    private void saveBitmap(Bitmap bitmap, String name) throws Exception {
        require(bitmap != null, "Screenshot available");
        File dir = new File(getTargetContext().getExternalFilesDir(null), "reader-next-topclip-tests");
        require(dir.isDirectory() || dir.mkdirs(), "Evidence directory");
        try (FileOutputStream out = new FileOutputStream(new File(dir, name))) { bitmap.compress(Bitmap.CompressFormat.PNG, 100, out); }
    }
    private void settle() { waitForIdleSync(); SystemClock.sleep(500); waitForIdleSync(); }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
