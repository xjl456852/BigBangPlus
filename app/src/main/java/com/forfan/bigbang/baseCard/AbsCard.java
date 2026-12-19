package com.forfan.bigbang.baseCard;

import android.content.Context;
import android.graphics.Color;
import android.util.AttributeSet;
import android.util.TypedValue;

import androidx.cardview.widget.CardView;

/**
 * Modern Material-3 styled rounded card base for 万能分词 (BigBangPlus).
 */
public class AbsCard extends CardView {
    protected Context mContext;

    public AbsCard(Context context) {
        super(context);
        initCardStyle(context);
    }

    public AbsCard(Context context, AttributeSet attrs) {
        super(context, attrs);
        initCardStyle(context);
    }

    public AbsCard(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        initCardStyle(context);
    }

    private void initCardStyle(Context context) {
        mContext = context;
        float radiusPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 14, context.getResources().getDisplayMetrics());
        float elevPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 2, context.getResources().getDisplayMetrics());
        setRadius(radiusPx);
        setCardElevation(elevPx);
        setUseCompatPadding(true);
        setCardBackgroundColor(Color.WHITE);
    }
}
