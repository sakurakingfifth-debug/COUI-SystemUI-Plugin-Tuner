package com.revo.livephoto6s.hook;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * 官方 ResetImageView 的移植：
 * - 32dp 圆盘，色值 color_menu_grey_bg = #1AFFFFFF
 * - 24dp 图标，路径 1:1 照搬 camera 的 icon_reset_common.xml（24x24 视口，开口圆环 + 1.24444dp 圆角箭头）
 */
final class ResetGlyph extends Drawable {

    private static final String RING =
            "M18.756,12C18.756,15.731 15.731,18.756 12,18.756C8.269,18.756 5.244,15.731 5.244,12" +
            "C5.244,8.269 8.269,5.244 12,5.244C14.332,5.244 16.388,6.426 17.602,8.223H19.054" +
            "C17.705,5.709 15.052,4 12,4C7.582,4 4,7.582 4,12C4,16.418 7.582,20 12,20" +
            "C16.418,20 20,16.418 20,12C20,11.964 20,11.928 19.999,11.892H18.755" +
            "C18.755,11.928 18.756,11.964 18.756,12Z";
    private static final String ARROW = "M14.164,8.667H18.831V4";

    private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path ring = parse(RING);
    private final Path arrow = parse(ARROW);
    private final RectF bounds = new RectF();

    ResetGlyph(Context ctx) {
        disc.setColor(0x1FFFFFFF);
        fill.setColor(0x99FFFFFF);
        fill.setStyle(Paint.Style.FILL);
        ring.setFillType(Path.FillType.EVEN_ODD);

        stroke.setColor(0x99FFFFFF);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setStrokeCap(Paint.Cap.ROUND);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        float size = Math.min(b.width(), b.height());
        float cx = b.exactCenterX();
        float cy = b.exactCenterY();

        // 圆盘
        canvas.drawCircle(cx, cy, size / 2f, disc);

        // 图标：24dp 视口 —— 开口圆环 + 箭头
        float iconSize = size * 24f / 32f;
        float s = iconSize / 24f;
        float r = iconSize * 0.32f;                 // 环半径（24 视口里 4..20 的中径）
        RectF oval = new RectF(cx - r, cy - r, cx + r, cy + r);

        stroke.setStrokeWidth(1.24444f * s);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        // 逆时针开口，缺口在右上
        canvas.drawArc(oval, -55f, 285f, false, stroke);

        // 箭头：缺口末端的一个小三角，指向上方
        float ang = (float) Math.toRadians(-55f);
        float ax = cx + r * (float) Math.cos(ang);
        float ay = cy + r * (float) Math.sin(ang);
        float h = 2.6f * s;
        Path head = new Path();
        head.moveTo(ax - h * 0.9f, ay + h * 0.2f);
        head.lineTo(ax + h * 0.9f, ay - h * 0.1f);
        head.lineTo(ax + h * 0.2f, ay - h * 1.1f);
        head.close();
        canvas.drawPath(head, fill);
    }

    /** 极简 SVG path 解析：只支持这份图标用到的 M / C / H / V / L / Z（全大写绝对坐标） */
    private static Path parse(String d) {
        Path p = new Path();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("([MCHVLZ])([^MCHVLZ]*)").matcher(d);
        float px = 0, py = 0;
        while (m.find()) {
            String cmd = m.group(1);
            String[] raw = m.group(2).trim().isEmpty() ? new String[0]
                    : m.group(2).trim().split("[ ,]+");
            float[] n = new float[raw.length];
            for (int i = 0; i < raw.length; i++) {
                n[i] = Float.parseFloat(raw[i]);
            }
            switch (cmd) {
                case "M":
                    p.moveTo(n[0], n[1]);
                    px = n[0];
                    py = n[1];
                    break;
                case "H":
                    p.lineTo(n[0], py);
                    px = n[0];
                    break;
                case "V":
                    p.lineTo(px, n[0]);
                    py = n[0];
                    break;
                case "L":
                    p.lineTo(n[0], n[1]);
                    px = n[0];
                    py = n[1];
                    break;
                case "C":
                    p.cubicTo(n[0], n[1], n[2], n[3], n[4], n[5]);
                    px = n[4];
                    py = n[5];
                    break;
                case "Z":
                    p.close();
                    break;
                default:
                    break;
            }
        }
        return p;
    }

    @Override
    public void setAlpha(int alpha) {
        disc.setAlpha(alpha);
        fill.setAlpha(alpha);
        stroke.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        disc.setColorFilter(colorFilter);
        fill.setColorFilter(colorFilter);
        stroke.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
