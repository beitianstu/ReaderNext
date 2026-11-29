package com.watchreader;

import java.util.List;

/** Geometry in view pixels, independent of Android drawing and pagination. */
final class ParagraphBadgeLayout {
    private ParagraphBadgeLayout() {}

    static final class Badge {
        int paragraphIndex;
        float left, top, right, bottom;
        float availableLineWidth;
        private float minTouchPadding;
        private float minTouchSize;
    }

    static String formatCount(int count) {
        if (count <= 0) return "+";
        return count > 999 ? "999+" : String.valueOf(count);
    }

    static float height(float bodyTextSize, float density) {
        return Math.max(16f * density, Math.min(22f * density, bodyTextSize * 0.88f));
    }

    static void place(Badge badge, int paragraphIndex, float textLeft, float drawnLineWidth,
                      float baseline, float ascent, float descent, float viewWidth,
                      float labelWidth, float height, float density) {
        float width = Math.max(height * 1.28f, labelWidth + 10f * density);
        float rightmostLeft = Math.max(textLeft, viewWidth - 6f * density - width);
        badge.paragraphIndex = paragraphIndex;
        badge.left = Math.min(textLeft + drawnLineWidth + 5f * density, rightmostLeft);
        badge.top = baseline + (ascent + descent - height) * 0.5f;
        badge.right = badge.left + width;
        badge.bottom = badge.top + height;
        badge.availableLineWidth = Math.max(0f, badge.left - textLeft - 5f * density);
        badge.minTouchPadding = 10f * density;
        badge.minTouchSize = 36f * density;
    }

    static int hitTest(List<Badge> badges, float x, float y, float touchSlopPx) {
        float nearest = Float.POSITIVE_INFINITY;
        int paragraphIndex = -1;
        for (Badge badge : badges) {
            float padding = Math.max(badge.minTouchPadding, touchSlopPx);
            float padX = Math.max(padding, (badge.minTouchSize - (badge.right - badge.left)) * 0.5f);
            float padY = Math.max(padding, (badge.minTouchSize - (badge.bottom - badge.top)) * 0.5f);
            if (x < badge.left - padX || x > badge.right + padX
                    || y < badge.top - padY || y > badge.bottom + padY) continue;
            float dx = x - (badge.left + badge.right) * 0.5f;
            float dy = y - (badge.top + badge.bottom) * 0.5f;
            float distance = dx * dx + dy * dy;
            if (distance < nearest) {
                nearest = distance;
                paragraphIndex = badge.paragraphIndex;
            }
        }
        return paragraphIndex;
    }
}
