package com.forfan.bigbang.copy;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Photoshop-grade HSV Color Picker Dialog:
 * - 2D Saturation-Value color gradient square with smooth drag crosshair
 * - 360-degree Rainbow Hue slider
 * - Bidirectional #RRGGBB Hex code editor
 * - Original vs New live color preview swatches + optional Transparent toggle + preset palette
 * - Integrated "🎯 屏幕吸管取色" button to pick any exact pixel directly off the screen!
 */
public final class ProColorPickerDialog {

    public interface Callback {
        void onColorPicked(int color, boolean isTransparent);
        void onRequestScreenEyedropper();
    }

    private ProColorPickerDialog() {}

    public static void show(Context context, String title, int initialColor, boolean initialTransparent,
                            int autoSampledColor, boolean allowTransparent, boolean allowEyedropper,
                            final Callback callback) {
        if (context == null || callback == null) return;
        final float d = context.getResources().getDisplayMetrics().density;
        final int origColor = initialTransparent ? Color.TRANSPARENT : initialColor;

        final float[] hsv = new float[3];
        Color.colorToHSV(initialTransparent ? Color.WHITE : initialColor, hsv);
        final boolean[] isTransparent = new boolean[]{initialTransparent};
        final boolean[] updatingHex = new boolean[]{false};

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(d, 16), dp(d, 14), dp(d, 16), dp(d, 12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1C2430"));
        bg.setCornerRadius(dp(d, 16));
        bg.setStroke(dp(d, 1), Color.parseColor("#44FFFFFF"));
        root.setBackground(bg);

        // Header + Eyedropper button
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = new TextView(context);
        tvTitle.setText(title);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tvTitle.getPaint().setFakeBoldText(true);
        header.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final AlertDialog[] dlgRef = new AlertDialog[1];

        if (allowEyedropper) {
            TextView btnDropper = new TextView(context);
            btnDropper.setText("🎯 屏幕取色");
            btnDropper.setTextColor(Color.parseColor("#1C2430"));
            btnDropper.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            btnDropper.getPaint().setFakeBoldText(true);
            btnDropper.setPadding(dp(d, 10), dp(d, 5), dp(d, 10), dp(d, 5));
            GradientDrawable drBg = new GradientDrawable();
            drBg.setColor(Color.parseColor("#FFD54F"));
            drBg.setCornerRadius(dp(d, 14));
            btnDropper.setBackground(drBg);
            btnDropper.setOnClickListener(v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                callback.onRequestScreenEyedropper();
            });
            header.addView(btnDropper);
        }
        root.addView(header);

        // 1. 2D Saturation-Value Square
        final SvSquareView svSquare = new SvSquareView(context, d);
        svSquare.setHsv(hsv[0], hsv[1], hsv[2]);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 168));
        svLp.topMargin = dp(d, 10);
        root.addView(svSquare, svLp);

        // 2. Rainbow Hue Slider
        final HueSliderView hueSlider = new HueSliderView(context, d);
        hueSlider.setHue(hsv[0]);
        LinearLayout.LayoutParams hueLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 26));
        hueLp.topMargin = dp(d, 10);
        root.addView(hueSlider, hueLp);

        // 3. Preview Swatch + Hex Input (#RRGGBB) + Auto/Transparent quick chips
        LinearLayout hexRow = new LinearLayout(context);
        hexRow.setOrientation(LinearLayout.HORIZONTAL);
        hexRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hrLp.topMargin = dp(d, 10);
        hexRow.setLayoutParams(hrLp);

        final View previewSwatch = new View(context);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(d, 38), dp(d, 34));
        swLp.rightMargin = dp(d, 8);
        previewSwatch.setLayoutParams(swLp);
        hexRow.addView(previewSwatch);

        final EditText etHex = new EditText(context);
        etHex.setSingleLine(true);
        etHex.setTextColor(Color.WHITE);
        etHex.setHint("#RRGGBB");
        etHex.setHintTextColor(Color.parseColor("#78909C"));
        etHex.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        etHex.setPadding(dp(d, 10), dp(d, 6), dp(d, 10), dp(d, 6));
        etHex.setFilters(new InputFilter[]{new InputFilter.LengthFilter(9)});
        GradientDrawable hexBg = new GradientDrawable();
        hexBg.setColor(Color.parseColor("#263244"));
        hexBg.setCornerRadius(dp(d, 8));
        hexBg.setStroke(dp(d, 1), Color.parseColor("#5590CAF9"));
        etHex.setBackground(hexBg);
        hexRow.addView(etHex, new LinearLayout.LayoutParams(0, dp(d, 36), 1f));

        TextView btnAuto = makeChipBtn(context, d, "原色", "#37474F");
        hexRow.addView(btnAuto);

        TextView btnTrans = null;
        if (allowTransparent) {
            btnTrans = makeChipBtn(context, d, "透明", initialTransparent ? "#00897B" : "#37474F");
            hexRow.addView(btnTrans);
        }
        root.addView(hexRow);

        // 4. Preset Swatch Row
        final int[] presets = new int[]{
                autoSampledColor, Color.parseColor("#1F2329"), Color.BLACK, Color.WHITE,
                Color.parseColor("#F5F5F5"), Color.parseColor("#E53935"), Color.parseColor("#FF6F00"),
                Color.parseColor("#2E7D32"), Color.parseColor("#1E88E5"), Color.parseColor("#95EC69"),
                Color.parseColor("#C9E1F8")
        };
        LinearLayout presetRow = new LinearLayout(context);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        presetRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(d, 26));
        prLp.topMargin = dp(d, 10);
        presetRow.setLayoutParams(prLp);

        final TextView finalBtnTrans = btnTrans;
        final Runnable refreshPreview = () -> {
            int col = isTransparent[0] ? Color.TRANSPARENT : Color.HSVToColor(hsv);
            GradientDrawable swBg = new GradientDrawable();
            swBg.setCornerRadius(dp(d, 8));
            swBg.setStroke(dp(d, 1), Color.parseColor("#AAFFFFFF"));
            swBg.setColor(isTransparent[0] ? Color.parseColor("#37474F") : col);
            previewSwatch.setBackground(swBg);
            if (!updatingHex[0]) {
                updatingHex[0] = true;
                etHex.setText(isTransparent[0] ? "TRANSPARENT" : String.format("#%06X", (0xFFFFFF & col)));
                etHex.setSelection(etHex.getText().length());
                updatingHex[0] = false;
            }
            if (finalBtnTrans != null) {
                GradientDrawable tb = new GradientDrawable();
                tb.setCornerRadius(dp(d, 8));
                tb.setColor(Color.parseColor(isTransparent[0] ? "#00897B" : "#37474F"));
                finalBtnTrans.setBackground(tb);
            }
        };

        for (final int pc : presets) {
            View dot = new View(context);
            GradientDrawable db = new GradientDrawable();
            db.setShape(GradientDrawable.OVAL);
            db.setColor(pc);
            db.setStroke(dp(d, 1), Color.parseColor("#88FFFFFF"));
            dot.setBackground(db);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, dp(d, 22), 1f);
            dlp.leftMargin = dp(d, 2);
            dlp.rightMargin = dp(d, 2);
            dot.setLayoutParams(dlp);
            dot.setOnClickListener(v -> {
                isTransparent[0] = false;
                Color.colorToHSV(pc, hsv);
                svSquare.setHsv(hsv[0], hsv[1], hsv[2]);
                hueSlider.setHue(hsv[0]);
                refreshPreview.run();
            });
            presetRow.addView(dot);
        }
        root.addView(presetRow);

        // Wire live HSV listeners
        svSquare.setListener((s, v) -> {
            isTransparent[0] = false;
            hsv[1] = s;
            hsv[2] = v;
            refreshPreview.run();
        });
        hueSlider.setListener(h -> {
            isTransparent[0] = false;
            hsv[0] = h;
            svSquare.setHue(h);
            refreshPreview.run();
        });
        btnAuto.setOnClickListener(v -> {
            isTransparent[0] = false;
            Color.colorToHSV(autoSampledColor, hsv);
            svSquare.setHsv(hsv[0], hsv[1], hsv[2]);
            hueSlider.setHue(hsv[0]);
            refreshPreview.run();
        });
        if (finalBtnTrans != null) {
            finalBtnTrans.setOnClickListener(v -> {
                isTransparent[0] = !isTransparent[0];
                refreshPreview.run();
            });
        }
        etHex.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (updatingHex[0] || s == null) return;
                String raw = s.toString().trim();
                if (raw.isEmpty()) return;
                String normalized = raw.startsWith("#") ? raw : ("#" + raw);
                if (normalized.length() == 7 || normalized.length() == 9) {
                    try {
                        int parsed = Color.parseColor(normalized);
                        isTransparent[0] = false;
                        Color.colorToHSV(parsed, hsv);
                        svSquare.setHsv(hsv[0], hsv[1], hsv[2]);
                        hueSlider.setHue(hsv[0]);
                        updatingHex[0] = true;
                        refreshPreview.run();
                        updatingHex[0] = false;
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        refreshPreview.run();

        // Footer buttons
        LinearLayout btnRow = new LinearLayout(context);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(d, 12);
        btnRow.setLayoutParams(brLp);

        TextView btnCancel = makeActionBtn(context, d, "取消", "#546E7A");
        TextView btnOk = makeActionBtn(context, d, "确定使用", "#00897B");
        btnRow.addView(btnCancel);
        btnRow.addView(btnOk);
        root.addView(btnRow);

        AlertDialog dialog = new AlertDialog.Builder(context)
                .setView(root)
                .setCancelable(true)
                .create();
        dlgRef[0] = dialog;
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnOk.setOnClickListener(v -> {
            dialog.dismiss();
            int finalCol = isTransparent[0] ? Color.TRANSPARENT : Color.HSVToColor(hsv);
            callback.onColorPicked(finalCol, isTransparent[0]);
        });
        dialog.show();
    }

    private static TextView makeChipBtn(Context ctx, float d, String text, String bgHex) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(d, 9), dp(d, 7), dp(d, 9), dp(d, 7));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(bgHex));
        g.setCornerRadius(dp(d, 8));
        tv.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 36));
        lp.leftMargin = dp(d, 6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static TextView makeActionBtn(Context ctx, float d, String text, String bgHex) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tv.getPaint().setFakeBoldText(true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(d, 6), dp(d, 10), dp(d, 6), dp(d, 10));
        GradientDrawable g = new GradientDrawable();
        g.setColor(Color.parseColor(bgHex));
        g.setCornerRadius(dp(d, 10));
        tv.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(d, 4);
        lp.rightMargin = dp(d, 4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static int dp(float d, float v) {
        return Math.round(v * d);
    }

    /** 2D Saturation-Value gradient square (PS color area). */
    private static final class SvSquareView extends View {
        interface OnSvListener { void onChanged(float s, float v); }

        private final float mDensity;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mRingOuter = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mRingInner = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private float mHue = 0f, mSat = 0f, mVal = 1f;
        private OnSvListener mListener;

        SvSquareView(Context ctx, float density) {
            super(ctx);
            mDensity = density;
            setLayerType(LAYER_TYPE_SOFTWARE, null);
            mRingOuter.setStyle(Paint.Style.STROKE);
            mRingOuter.setStrokeWidth(2.2f * density);
            mRingOuter.setColor(Color.WHITE);
            mRingInner.setStyle(Paint.Style.STROKE);
            mRingInner.setStrokeWidth(1.2f * density);
            mRingInner.setColor(Color.BLACK);
        }

        void setListener(OnSvListener l) { mListener = l; }
        void setHue(float h) { mHue = h; invalidate(); }
        void setHsv(float h, float s, float v) { mHue = h; mSat = s; mVal = v; invalidate(); }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            mRect.set(0, 0, w, h);
            int hueColor = Color.HSVToColor(new float[]{mHue, 1f, 1f});
            Shader satShader = new LinearGradient(0, 0, w, 0, Color.WHITE, hueColor, Shader.TileMode.CLAMP);
            Shader valShader = new LinearGradient(0, 0, 0, h, Color.WHITE, Color.BLACK, Shader.TileMode.CLAMP);
            mPaint.setShader(new ComposeShader(satShader, valShader, PorterDuff.Mode.MULTIPLY));
            canvas.drawRoundRect(mRect, 8f * mDensity, 8f * mDensity, mPaint);

            float cx = Math.max(0f, Math.min(w, mSat * w));
            float cy = Math.max(0f, Math.min(h, (1f - mVal) * h));
            canvas.drawCircle(cx, cy, 8f * mDensity, mRingOuter);
            canvas.drawCircle(cx, cy, 6.2f * mDensity, mRingInner);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (getWidth() <= 0 || getHeight() <= 0) return false;
            getParent().requestDisallowInterceptTouchEvent(true);
            mSat = Math.max(0f, Math.min(1f, ev.getX() / getWidth()));
            mVal = Math.max(0f, Math.min(1f, 1f - ev.getY() / getHeight()));
            invalidate();
            if (mListener != null) mListener.onChanged(mSat, mVal);
            return true;
        }
    }

    /** Horizontal 360-degree Rainbow Hue slider. */
    private static final class HueSliderView extends View {
        interface OnHueListener { void onHueChanged(float hue); }

        private static final int[] RAINBOW = new int[]{
                0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000
        };

        private final float mDensity;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mThumbFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mThumbStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mBarRect = new RectF();
        private float mHue = 0f;
        private OnHueListener mListener;

        HueSliderView(Context ctx, float density) {
            super(ctx);
            mDensity = density;
            mThumbFill.setStyle(Paint.Style.FILL);
            mThumbStroke.setStyle(Paint.Style.STROKE);
            mThumbStroke.setColor(Color.WHITE);
            mThumbStroke.setStrokeWidth(2.4f * density);
        }

        void setListener(OnHueListener l) { mListener = l; }
        void setHue(float h) { mHue = h; invalidate(); }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float pad = 10f * mDensity;
            float barH = 12f * mDensity;
            mBarRect.set(pad, (h - barH) / 2f, w - pad, (h + barH) / 2f);
            mPaint.setShader(new LinearGradient(mBarRect.left, 0, mBarRect.right, 0, RAINBOW, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(mBarRect, barH / 2f, barH / 2f, mPaint);

            float cx = mBarRect.left + (mHue / 360f) * mBarRect.width();
            mThumbFill.setColor(Color.HSVToColor(new float[]{mHue, 1f, 1f}));
            canvas.drawCircle(cx, h / 2f, 10f * mDensity, mThumbFill);
            canvas.drawCircle(cx, h / 2f, 10f * mDensity, mThumbStroke);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            float pad = 10f * mDensity;
            float usable = Math.max(1f, getWidth() - pad * 2f);
            getParent().requestDisallowInterceptTouchEvent(true);
            float frac = Math.max(0f, Math.min(1f, (ev.getX() - pad) / usable));
            mHue = frac * 360f;
            invalidate();
            if (mListener != null) mListener.onHueChanged(mHue);
            return true;
        }
    }
}
