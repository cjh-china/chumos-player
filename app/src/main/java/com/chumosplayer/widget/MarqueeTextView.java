package com.chumosplayer.widget;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.animation.LinearInterpolator;

import androidx.appcompat.widget.AppCompatTextView;

/**
 * 长标题滚动文本（移植自 APlayer 的 TitleMarquee）：
 * 文字超出可视宽度时，停留 1.8 秒后以 26dp/s 匀速向左滚动，末尾间隔 40dp 从头循环；
 * 左右边缘做 16dp 淡出遮罩，文字不超出宽度时保持静态显示，不耗电。
 */
public class MarqueeTextView extends AppCompatTextView {

    private static final long INITIAL_DELAY_MS = 1800L;
    private static final long REPEAT_DELAY_MS = 1800L;
    private static final float VELOCITY_DP_PER_SEC = 26f;
    private static final float GAP_DP = 40f;
    private static final float FADE_DP = 16f;

    private final Paint fadePaint = new Paint();
    private float density;
    private float offset;
    private float contentWidth;
    private float distance;
    private boolean scrolling;
    private ValueAnimator animator;

    private final Runnable sweep = new Runnable() {
        @Override public void run() {
            startSweep();
        }
    };

    public MarqueeTextView(Context context) {
        super(context);
        init();
    }

    public MarqueeTextView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public MarqueeTextView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        density = getResources().getDisplayMetrics().density;
        setSingleLine(true);
        setMaxLines(1);
        setEllipsize(null);
        setHorizontallyScrolling(true);
    }

    @Override
    public void setText(CharSequence text, BufferType type) {
        super.setText(text, type);
        offset = 0f;
        scheduleStart();
    }

    @Override
    protected void onTextChanged(CharSequence text, int start, int lengthBefore, int lengthAfter) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter);
        offset = 0f;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        scheduleStart();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        scheduleStart();
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnim();
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) scheduleStart();
        else stopAnim();
    }

    private void scheduleStart() {
        stopAnim();
        post(new Runnable() {
            @Override public void run() {
                prepare();
            }
        });
    }

    private void prepare() {
        int viewport = getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight();
        if (viewport <= 0 || getLayout() == null || getLayout().getLineCount() == 0) {
            scrolling = false;
            return;
        }
        contentWidth = getLayout().getLineWidth(0);
        if (contentWidth <= viewport + 1f) {
            scrolling = false;
            offset = 0f;
            invalidate();
            return;
        }
        scrolling = true;
        distance = contentWidth + GAP_DP * density;
        removeCallbacks(sweep);
        postDelayed(sweep, INITIAL_DELAY_MS);
    }

    private void startSweep() {
        if (!scrolling || !isAttachedToWindow() || distance <= 0f) return;
        animator = null;
        ValueAnimator va = ValueAnimator.ofFloat(0f, distance);
        long dur = (long) Math.max(900f, 1000f * distance / (VELOCITY_DP_PER_SEC * density));
        va.setDuration(dur);
        va.setInterpolator(new LinearInterpolator());
        va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                offset = (float) a.getAnimatedValue();
                invalidate();
            }
        });
        va.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator a) {
                offset = 0f;
                invalidate();
                if (animator == a) {
                    removeCallbacks(sweep);
                    postDelayed(sweep, REPEAT_DELAY_MS);
                }
            }
            @Override public void onAnimationCancel(Animator a) {
                offset = 0f;
                invalidate();
            }
        });
        animator = va;
        va.start();
    }

    private void stopAnim() {
        removeCallbacks(sweep);
        if (animator != null) {
            ValueAnimator a = animator;
            animator = null;
            a.cancel();
        }
        offset = 0f;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!scrolling || getLayout() == null || distance <= 0f) {
            super.onDraw(canvas);
            return;
        }
        int width = getWidth();
        int height = getHeight();
        int left = getCompoundPaddingLeft();
        int top = getExtendedPaddingTop();
        int save = canvas.saveLayer(0, 0, width, height, null);
        canvas.save();
        canvas.translate(left - offset, top);
        getLayout().draw(canvas);
        canvas.restore();
        // 末尾衔接：滚动距离没过间距时把开头文字接在后面，形成无缝循环
        if (distance - offset < width - getCompoundPaddingRight()) {
            canvas.save();
            canvas.translate(left - offset + distance, top);
            getLayout().draw(canvas);
            canvas.restore();
        }
        // 左右淡出遮罩：用 DST_OUT 把边缘文字擦成透明
        float fade = Math.min(FADE_DP * density, width / 2f);
        if (fade > 0f) {
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            float leadAlpha = Math.max(0f, Math.min(1f, Math.min(offset, distance - offset) / fade));
            fadePaint.reset();
            fadePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
            fadePaint.setShader(new LinearGradient(0, 0, fade, 0,
                    0xFF000000, 0x00000000, Shader.TileMode.CLAMP));
            fadePaint.setAlpha((int) (255f * (rtl ? 1f : leadAlpha)));
            canvas.drawRect(0, 0, fade, height, fadePaint);
            fadePaint.setShader(new LinearGradient(width - fade, 0, width, 0,
                    0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
            fadePaint.setAlpha((int) (255f * (rtl ? leadAlpha : 1f)));
            canvas.drawRect(width - fade, 0, width, height, fadePaint);
        }
        canvas.restoreToCount(save);
    }
}
