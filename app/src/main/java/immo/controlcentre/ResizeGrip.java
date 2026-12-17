package immo.controlcentre;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * 磁贴右边缘的竖向胶囊手柄（拖动改大小）。
 *
 * 对齐 ColorOS 官方编辑界面（图二）：白色胶囊**跨在磁贴右边缘上**，
 * 一半在里一半在外，带一点柔和投影；拖动时提亮一档作为反馈。
 *
 * 坐标：本 View 比胶囊宽一圈（约 24dp），水平居中在磁贴右边缘上，
 * 因此胶囊本体按 View 的水平中线摆放。父容器需要关闭 clipChildren，
 * 否则超出磁贴的部分会被裁掉。
 */
final class ResizeGrip extends View {

    /** 胶囊本体（dp）。 */
    private static final float PILL_W = 7f;
    private static final float PILL_H = 34f;

    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private boolean dragging;

    ResizeGrip(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
        // 投影需要软件图层
        setLayerType(LAYER_TYPE_SOFTWARE, null);
        shadow.setColor(0x40000000);
        shadow.setShadowLayer(2.2f * density, 0f, 0.6f * density, 0x66000000);
    }

    /** 签名保留给 TileGrid 调用；胶囊跨在右边缘上，不跟圆角走。 */
    void followCorner(float radius) {
        layoutPill();
        invalidate();
    }

    private void layoutPill() {
        float w = PILL_W * density, h = PILL_H * density;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        rect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        layoutPill();
    }

    void setDragging(boolean dragging) {
        if (this.dragging == dragging) return;
        this.dragging = dragging;
        invalidate();
    }

    /**
     * 入参是磁贴内容视图的局部坐标（手柄的父容器就是它）。
     * 热区比胶囊大一圈，方便手指按住。
     */
    boolean hit(float x, float y) {
        if (getVisibility() != VISIBLE) return false;
        float hotW = 26 * density;
        float hotH = 50 * density;
        float cx = getX() + getWidth() / 2f;
        float cy = getY() + getHeight() / 2f;
        return Math.abs(x - cx) <= hotW / 2f && Math.abs(y - cy) <= hotH / 2f;
    }

    @Override protected void onDraw(Canvas canvas) {
        // 视觉部分由 TileGrid.drawSelection 统一画（描边 + 右缘凸起连成一体），
        // 这里只作为透明热区存在。
    }
}
