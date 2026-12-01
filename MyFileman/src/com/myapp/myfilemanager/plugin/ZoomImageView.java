package com.myapp.myfilemanager.plugin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/**
 * 支持双指缩放、拖拽平移、双击放大/还原的图片视图。
 * 用 Matrix 模式手动处理变换，不依赖任何第三方库。
 */
public class ZoomImageView extends ImageView {
    private final Matrix matrix = new Matrix();
    private final float[] m = new float[9];
    private float minScale = 1f;
    private final float maxScale = 8f;
    /** SVG 等矢量渲染位图允许初始放大铺满视图（渲染分辨率 800px 起步，放大仍较清晰）。 */
    private boolean allowUpscale = false;
    private ScaleGestureDetector sg;
    private GestureDetector gd;
    private float lastX, lastY;
    private boolean dragging = false;

    /** 左右快速滑动切换图片（未放大时生效）。 */
    public interface OnSwipeListener {
        void onSwipeNext();   // 左滑：下一张
        void onSwipePrev();   // 右滑：上一张
    }
    private OnSwipeListener swipeListener;
    public void setOnSwipeListener(OnSwipeListener l) { swipeListener = l; }

    public ZoomImageView(Context c) { super(c); init(c); }
    public ZoomImageView(Context c, AttributeSet a) { super(c, a); init(c); }

    private void init(Context c) {
        setScaleType(ScaleType.MATRIX);
        sg = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            public boolean onScale(ScaleGestureDetector d) {
                float scale = getScale();
                float factor = d.getScaleFactor();
                float next = Math.min(maxScale, Math.max(minScale, scale * factor));
                matrix.postScale(next / scale, next / scale, d.getFocusX(), d.getFocusY());
                clamp();
                setImageMatrix(matrix);
                return true;
            }
        });
        gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            public boolean onDoubleTap(MotionEvent e) {
                float scale = getScale();
                float target = (scale > minScale + 0.02f) ? minScale : Math.min(maxScale, minScale * 3f);
                matrix.postScale(target / scale, target / scale, e.getX(), e.getY());
                clamp();
                setImageMatrix(matrix);
                return true;
            }
            @Override public boolean onFling(MotionEvent e1, MotionEvent e2,
                                             float velocityX, float velocityY) {
                // 仅在图片未放大（处于适应视图状态）时响应左右滑动；放大后滑动用于平移，避免冲突。
                if (swipeListener == null || e1 == null || e2 == null) return false;
                if (getScale() > minScale + 0.02f) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) < 60 || Math.abs(dx) < Math.abs(dy) * 1.5f) return false;
                if (dx < 0) swipeListener.onSwipeNext();
                else swipeListener.onSwipePrev();
                return true;
            }
        });
    }

    /** 设置位图并按当前视图尺寸做「居中适应」初始化；小位图按实际像素显示，不放大。 */
    public void setBitmap(Bitmap b) {
        setBitmap(b, false);
    }

    /**
     * @param upscale true 时允许初始放大铺满视图（SVG 位图用：渲染分辨率高，放大仍清晰）；
     *                false 保持位图常规行为：图片尺寸未超过界面时按实际像素显示。
     */
    public void setBitmap(Bitmap b, final boolean upscale) {
        allowUpscale = upscale;
        setImageBitmap(b);
        post(new Runnable() { public void run() { fit(); } });
    }

    private void fit() {
        Drawable d = getDrawable();
        if (d == null) return;
        int dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;
        int vw = getWidth() - getPaddingLeft() - getPaddingRight();
        int vh = getHeight() - getPaddingTop() - getPaddingBottom();
        if (vw <= 0 || vh <= 0) return;
        float s = Math.min((float) vw / dw, (float) vh / dh);
        // 位图放大只会变糊，故默认小图按实际像素显示；SVG 渲染位图分辨率高，允许放大铺满。
        if (!allowUpscale && s > 1f) s = 1f;
        if (s <= 0) s = 1f;
        minScale = s;
        matrix.setScale(s, s);
        matrix.postTranslate((vw - dw * s) / 2f, (vh - dh * s) / 2f);
        setImageMatrix(matrix);
    }

    private float getScale() {
        matrix.getValues(m);
        return m[Matrix.MSCALE_X];
    }

    /** 约束平移范围，使图片在放大时可自由拖动、缩到小于视图时居中。 */
    private void clamp() {
        Drawable d = getDrawable();
        if (d == null) return;
        int dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        if (dw <= 0 || dh <= 0) return;
        RectF r = new RectF(0, 0, dw, dh);
        matrix.mapRect(r);
        int vw = getWidth() - getPaddingLeft() - getPaddingRight();
        int vh = getHeight() - getPaddingTop() - getPaddingBottom();
        float dx = 0, dy = 0;
        if (r.width() <= vw) dx = (vw - r.width()) / 2f - r.left;
        else { if (r.left > 0) dx = -r.left; if (r.right < vw) dx = vw - r.right; }
        if (r.height() <= vh) dy = (vh - r.height()) / 2f - r.top;
        else { if (r.top > 0) dy = -r.top; if (r.bottom < vh) dy = vh - r.bottom; }
        matrix.postTranslate(dx, dy);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        sg.onTouchEvent(e);
        gd.onTouchEvent(e);
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            lastX = e.getX(); lastY = e.getY(); dragging = true;
        } else if (a == MotionEvent.ACTION_MOVE && dragging) {
            matrix.postTranslate(e.getX() - lastX, e.getY() - lastY);
            lastX = e.getX(); lastY = e.getY();
            clamp();
            setImageMatrix(matrix);
        } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            dragging = false;
        }
        return true;
    }
}
