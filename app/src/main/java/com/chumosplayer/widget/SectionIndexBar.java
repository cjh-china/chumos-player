package com.chumosplayer.widget;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;

import com.chumosplayer.util.SectionIndexer;

/**
 * 列表右侧首字母索引条（移植自 APlayer 的列表滚动条首字母索引）：
 * 竖排显示 # A-Z，按住/滑动按字母定位，当前字母用主题色高亮小圆角块。
 */
public class SectionIndexBar extends View {

    public interface Listener {
        void onSectionSelected(String label);
    }

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bubble = new RectF();
    private int active = -1;
    private Listener listener;

    public SectionIndexBar(Context context) {
        super(context);
        init();
    }

    public SectionIndexBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public SectionIndexBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(sp(9.5f));
        textPaint.setColor(getResources().getColor(com.chumosplayer.R.color.text_tertiary));
        int accent = resolveAccent();
        // 高亮底色用主题色 20% 透明度
        bgPaint.setColor((accent & 0x00FFFFFF) | 0x33000000);
    }

    private int accentColor;

    private int resolveAccent() {
        try {
            TypedValue tv = new TypedValue();
            if (getContext().getTheme().resolveAttribute(
                    com.chumosplayer.R.attr.appAccent, tv, true) && tv.data != 0) {
                accentColor = tv.data;
            }
        } catch (Exception ignore) { }
        if (accentColor == 0) accentColor = 0xFF3F51B5;
        return accentColor;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = (int) (28 * getResources().getDisplayMetrics().density);
        setMeasuredDimension(w, MeasureSpec.getSize(heightMeasureSpec));
    }

    private float cellHeight() {
        int h = getHeight() - getPaddingTop() - getPaddingBottom();
        return Math.max(1f, h / (float) SectionIndexer.LABELS.length);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cell = cellHeight();
        float cx = getWidth() / 2f;
        float top = getPaddingTop();
        for (int i = 0; i < SectionIndexer.LABELS.length; i++) {
            float cy = top + cell * i + cell / 2f;
            float textY = cy - (textPaint.descent() + textPaint.ascent()) / 2f;
            if (i == active) {
                float r = Math.min(cell * 0.48f, getWidth() * 0.42f);
                bubble.set(cx - r, cy - r, cx + r, cy + r);
                canvas.drawRoundRect(bubble, r, r, bgPaint);
                textPaint.setColor(accentColor);
                textPaint.setFakeBoldText(true);
                canvas.drawText(SectionIndexer.LABELS[i], cx, textY, textPaint);
                textPaint.setFakeBoldText(false);
                textPaint.setColor(getResources().getColor(com.chumosplayer.R.color.text_tertiary));
            } else {
                canvas.drawText(SectionIndexer.LABELS[i], cx, textY, textPaint);
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            float cell = cellHeight();
            int i = (int) ((e.getY() - getPaddingTop()) / cell);
            if (i < 0) i = 0;
            if (i >= SectionIndexer.LABELS.length) i = SectionIndexer.LABELS.length - 1;
            if (i != active) {
                active = i;
                invalidate();
                if (listener != null) listener.onSectionSelected(SectionIndexer.LABELS[i]);
            }
            if (action == MotionEvent.ACTION_DOWN && getParent() != null) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            active = -1;
            invalidate();
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            return true;
        }
        return super.onTouchEvent(e);
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                getResources().getDisplayMetrics());
    }
}
