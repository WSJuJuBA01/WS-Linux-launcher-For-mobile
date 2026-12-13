package ws.linux;

import android.graphics.*;
import android.graphics.drawable.Drawable;

class Ico extends Drawable {
    final char type;
    final int color;
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

    Ico(char type, int color) { this.type = type; this.color = color; }

    @Override public void draw(Canvas c) {
        Rect r = getBounds();
        float s = Math.min(r.width(), r.height()) / 24f;
        c.save();
        c.translate(r.left, r.top);
        c.scale(s, s);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2);
        p.setStrokeCap(Paint.Cap.ROUND);
        if (type == 'm') {          // монитор
            c.drawRoundRect(3, 4, 21, 17, 2, 2, p);
            c.drawLine(12, 17, 12, 21, p);
            c.drawLine(8, 21, 16, 21, p);
        } else if (type == 's') {   // стоп
            p.setStyle(Paint.Style.FILL);
            c.drawRoundRect(6, 6, 18, 18, 2, 2, p);
        } else if (type == 't') {   // корзина
            c.drawLine(4, 7, 20, 7, p);
            c.drawRect(9, 4, 15, 7, p);
            c.drawLine(6, 7, 7, 20, p);
            c.drawLine(7, 20, 17, 20, p);
            c.drawLine(17, 20, 18, 7, p);
            c.drawLine(10, 11, 10, 16, p);
            c.drawLine(14, 11, 14, 16, p);
        } else {                    // круглый значок с буквой
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(12, 12, 12, p);
            p.setColor(Color.WHITE);
            p.setTextSize(13);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            c.drawText(String.valueOf(type), 12, 16.5f, p);
        }
        c.restore();
    }

    @Override public void setAlpha(int a) {}
    @Override public void setColorFilter(ColorFilter f) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
              }
