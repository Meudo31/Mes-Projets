package com.meudo.jarvisota;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

/**
 * Petit graphique défilant (sans bibliothèque) : une ou plusieurs courbes,
 * les N dernières valeurs, échelle verticale fixe ou automatique.
 */
public class GraphView extends View {

    private static final int POINTS = 120;   // ~30 s à 4 mesures par seconde

    private float[][] data = new float[0][];
    private int[] colors = new int[0];
    private int count = 0, head = 0;
    private float fixedMax = 0;              // 0 = échelle automatique

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    public GraphView(Context c, AttributeSet a) {
        super(c, a);
        float dp = getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(2 * dp);
        line.setStrokeJoin(Paint.Join.ROUND);
        grid.setColor(0x22000000);
        grid.setStrokeWidth(dp);
        text.setColor(0x99000000);
        text.setTextSize(10 * dp);
    }

    /** Définit les courbes (une couleur par courbe) et efface l'historique. */
    void setSeries(int[] seriesColors, float max) {
        colors = seriesColors;
        data = new float[seriesColors.length][POINTS];
        fixedMax = max;
        count = 0;
        head = 0;
        invalidate();
    }

    void add(float... values) {
        for (int s = 0; s < data.length && s < values.length; s++) data[s][head] = values[s];
        head = (head + 1) % POINTS;
        if (count < POINTS) count++;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        for (int i = 1; i < 4; i++) canvas.drawLine(0, h * i / 4f, w, h * i / 4f, grid);
        if (count < 2) return;

        float max = fixedMax;
        if (max <= 0) {
            for (float[] serie : data) for (int i = 0; i < count; i++) max = Math.max(max, serie[i]);
            if (max <= 0) max = 1;
            max *= 1.1f;
        }
        float step = w / (float) (POINTS - 1);
        int start = (head - count + POINTS) % POINTS;
        for (int s = 0; s < data.length; s++) {
            path.reset();
            for (int i = 0; i < count; i++) {
                float v = data[s][(start + i) % POINTS];
                float x = (POINTS - count + i) * step;
                float y = h - Math.min(v / max, 1f) * (h - 2) - 1;
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            line.setColor(colors[s]);
            canvas.drawPath(path, line);
        }
        canvas.drawText(fixedMax > 0 ? String.valueOf((int) max) : String.format(java.util.Locale.FRANCE, "%.0f", max),
                4, text.getTextSize() + 2, text);
    }

    static final int RED = Color.rgb(0xE5, 0x39, 0x35);
    static final int GREEN = Color.rgb(0x43, 0xA0, 0x47);
    static final int BLUE = Color.rgb(0x1E, 0x88, 0xE5);
    static final int GREY = Color.rgb(0x75, 0x75, 0x75);
    static final int ACCENT = Color.rgb(0x2E, 0x86, 0xDE);
}
