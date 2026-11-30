package com.meudo.jarvisota;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * Vue du dessus du capteur : un carré avec les 5 zones (haut, bas, gauche,
 * droite, centre) ; la zone où se trouve la main est colorée et un point
 * montre sa position précise.
 */
public class HandView extends View {

    private int pos = 0;          // 0 aucune, 1 haut, 2 bas, 3 gauche, 4 droite, 5 centre
    private float x = 0, y = 0;   // -1..1, y vers le haut

    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zone = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint active = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);

    public HandView(Context c, AttributeSet a) {
        super(c, a);
        float dp = getResources().getDisplayMetrics().density;
        frame.setStyle(Paint.Style.STROKE);
        frame.setStrokeWidth(dp);
        frame.setColor(0x55000000);
        zone.setColor(0x0F1E3A5F);
        active.setColor(0x662E86DE);
        dot.setColor(0xFF1E3A5F);
    }

    void set(int pos, int x, int y) {
        this.pos = pos;
        this.x = x / 100f;
        this.y = y / 100f;
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        int size = MeasureSpec.getSize(w);
        int side = Math.min(size, (int) (160 * getResources().getDisplayMetrics().density));
        setMeasuredDimension(size, side);
    }

    @Override
    protected void onDraw(Canvas c) {
        float side = getHeight();
        float left = (getWidth() - side) / 2f, top = 0, third = side / 3f;
        // zones : haut, bas, gauche, droite, centre (cases d'une grille 3x3)
        float[][] cells = {
                {1, 0}, {1, 2}, {0, 1}, {2, 1}, {1, 1},
        };
        for (int i = 0; i < cells.length; i++) {
            float cx = left + cells[i][0] * third, cy = top + cells[i][1] * third;
            c.drawRect(cx + 2, cy + 2, cx + third - 2, cy + third - 2, pos == i + 1 ? active : zone);
            c.drawRect(cx + 2, cy + 2, cx + third - 2, cy + third - 2, frame);
        }
        if (pos != 0) {
            float px = left + side / 2f + x * side / 2f;
            float py = top + side / 2f - y * side / 2f;
            c.drawCircle(px, py, side / 18f, dot);
        }
    }
}
