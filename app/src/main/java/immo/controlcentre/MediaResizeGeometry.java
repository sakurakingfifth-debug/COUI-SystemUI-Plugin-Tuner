package immo.controlcentre;

final class MediaResizeGeometry {
    record Bounds(int left, int top, int width, int height) {}
    record Frame(int left, int top, int width, int height, float alpha) {
        float visibilityOutside(Frame other, int fadeDistance) {
            float horizontal = Math.max(left - (other.left + other.width), other.left - (left + width));
            float vertical = Math.max(top - (other.top + other.height), other.top - (top + height));
            return smooth(clamp(Math.max(horizontal, vertical) / Math.max(1, fadeDistance)));
        }
    }

    private final Bounds[][] layouts;
    private final int unit, pitch;

    MediaResizeGeometry(Bounds[][] layouts, int unit, int pitch) {
        this.layouts = layouts;
        this.unit = unit;
        this.pitch = pitch;
    }

    Frame frame(int index, int width, int height) {
        float columns = 1 + (width - unit) / (float) pitch;
        float rows = clamp((height - unit) / (float) pitch);
        int leftColumns = columns <= 2 ? 1 : 2;
        int rightColumns = leftColumns == 1 ? 2 : 4;
        float horizontal = clamp((columns - leftColumns) / (rightColumns - leftColumns));
        float total = 0, x = 0, y = 0, w = 0, h = 0;
        for (int side = 0; side < 2; side++) {
            int anchorColumns = side == 0 ? leftColumns : rightColumns;
            float columnWeight = side == 0 ? 1 - horizontal : horizontal;
            int anchorWidth = unit + (anchorColumns - 1) * pitch;
            int columnIndex = anchorColumns == 4 ? 4 : anchorColumns - 1;
            for (int vertical = 0; vertical < 2; vertical++) {
                int layoutIndex = columnIndex + vertical * (anchorColumns == 4 ? 1 : 2);
                Bounds bounds = layouts[layoutIndex][index];
                float weight = columnWeight * (vertical == 0 ? 1 - rows : rows);
                if (bounds == null || weight == 0) continue;
                int anchorHeight = unit + vertical * pitch;
                total += weight;
                x += weight * (bounds.left + bounds.width / 2f) / anchorWidth;
                y += weight * (bounds.top + bounds.height / 2f) / anchorHeight;
                w += weight * bounds.width;
                h += weight * bounds.height;
            }
        }
        if (total == 0) return null;
        int childWidth = Math.max(1, Math.min(width, Math.round(w / total)));
        int childHeight = Math.max(1, Math.min(height, Math.round(h / total)));
        int left = Math.max(0, Math.min(width - childWidth, Math.round(x / total * width - childWidth / 2f)));
        int top = Math.max(0, Math.min(height - childHeight, Math.round(y / total * height - childHeight / 2f)));
        return new Frame(left, top, childWidth, childHeight, smooth(clamp(total)));
    }

    private static float clamp(float value) {
        return Math.max(0, Math.min(1, value));
    }

    private static float smooth(float value) {
        return value * value * (3 - 2 * value);
    }
}
