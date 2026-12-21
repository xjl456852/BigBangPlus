package com.forfan.bigbang.view;

import android.animation.ObjectAnimator;
import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import com.forfan.bigbang.R;
import com.forfan.bigbang.util.LogUtil;
import com.forfan.bigbang.util.ViewUtil;

class BigBangHeader extends ViewGroup implements View.OnClickListener {

    ImageView mSearch;
    ImageView mShare;
    ImageView mCopy;
//    ImageView mDrag;
    ImageView mTrans;
    ImageView mDict;

//    ImageView mSelectAll;
//    ImageView mSelectOther;


    Drawable mBorder;
    private int mActionGap;
    private int mContentPadding;
    private ActionListener mActionListener;
    private boolean dragMode=false;
    private boolean stickHeader=false;

    public BigBangHeader(Context context) {
        this(context, null);
    }

    public BigBangHeader(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public BigBangHeader(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        initSubViews();
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    public BigBangHeader(Context context, AttributeSet attrs, int defStyleAttr, int defStyleRes) {
        super(context, attrs, defStyleAttr, defStyleRes);
        initSubViews();
    }

    private void initSubViews() {
        Context context = getContext();

        mBorder = ContextCompat.getDrawable(context, R.drawable.bigbang_action_bar_bg);
        mBorder.setCallback(this);

        mSearch = new ImageView(context);
        mSearch.setImageResource(R.mipmap.bigbang_action_search);
        mSearch.setOnClickListener(this);
        mSearch.setOnLongClickListener(v -> {
            if (mActionListener != null) {
                mActionListener.onSearchLongClick(mSearch);
                return true;
            }
            return false;
        });
        mSearch.setContentDescription(getContext().getString(R.string.search));
        mShare = new ImageView(context);
        mShare.setImageResource(R.mipmap.bigbang_action_share);
        mShare.setOnClickListener(this);
        mShare.setContentDescription(getContext().getString(R.string.share_));
        mCopy = new ImageView(context);
        mCopy.setImageResource(R.mipmap.bigbang_action_copy);
        mCopy.setOnClickListener(this);
        mCopy.setContentDescription(getContext().getString(R.string.copy_));

        mTrans = new ImageView(context);
        mTrans.setImageResource(R.mipmap.ic_compare_arrows_white_36dp);
        mTrans.setOnClickListener(this);
        mTrans.setContentDescription(getContext().getString(R.string.translate));

        mDict = new ImageView(context);
        mDict.setImageResource(R.mipmap.bigbang_action_dict);
        mDict.setOnClickListener(this);
        mDict.setContentDescription("中文字典 / 词典 / 成语");

        addView(mSearch, createLayoutParams());
        addView(mShare, createLayoutParams());
        addView(mCopy, createLayoutParams());
        addView(mTrans, createLayoutParams());
        addView(mDict, createLayoutParams());


//        addView(mDrag, createLayoutParams());
//        addView(mSelectAll, createLayoutParams());
//        addView(mSelectOther, createLayoutParams());

//        mSearch.setVisibility(VISIBLE);
//        mShare.setVisibility(VISIBLE);
//        mTrans.setVisibility(VISIBLE);
//        mSelectAll.setVisibility(GONE);
//        mSelectOther.setVisibility(GONE);

        setWillNotDraw(false);

        mActionGap = (int) ViewUtil.dp2px(5);
        mContentPadding = (int) ViewUtil.dp2px(10);
    }

    private LayoutParams createLayoutParams() {
        LayoutParams params = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        return params;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int childCount = getChildCount();
        int measureSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        for (int i = 0; i < childCount; i++) {
            View child = getChildAt(i);
            child.measure(measureSpec, measureSpec);
        }

        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        int barH = Math.max(mSearch.getMeasuredHeight(), mDict != null ? mDict.getMeasuredHeight() : 0);

        setMeasuredDimension(width, height + mContentPadding + barH);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int width = getMeasuredWidth();
        int height = getMeasuredHeight();
        int barH = Math.max(mSearch.getMeasuredHeight(), mDict != null ? mDict.getMeasuredHeight() : 0);

        int x = mActionGap;
        layoutSubView(mSearch, x, (barH - mSearch.getMeasuredHeight()) / 2);
        x += mSearch.getMeasuredWidth() + mActionGap;
        layoutSubView(mShare, x, (barH - mShare.getMeasuredHeight()) / 2);
        x += mShare.getMeasuredWidth() + mActionGap;
        layoutSubView(mTrans, x, (barH - mTrans.getMeasuredHeight()) / 2);
        x += mTrans.getMeasuredWidth() + mActionGap;
        if (mDict != null) {
            layoutSubView(mDict, x, (barH - mDict.getMeasuredHeight()) / 2);
        }
        layoutSubView(mCopy, width - mActionGap - mCopy.getMeasuredWidth(), (barH - mCopy.getMeasuredHeight()) / 2);

        Rect oldBounds = mBorder.getBounds();
        Rect newBounds = new Rect(0, barH / 2, width, height);

        if (!stickHeader && !oldBounds.equals(newBounds)) {
            ObjectAnimator.ofObject(new BoundWrapper(oldBounds), "bound", new RectEvaluator(), oldBounds, newBounds).setDuration(200).start();
        }
    }

    private class BoundWrapper{
        Rect bound;
        public BoundWrapper(Rect bound){
            this.bound=bound;
        }
        public Rect getBound() {
            return bound;
        }
        public void setBound(Rect bound) {
            this.bound = bound;
            mBorder.setBounds(bound);
            postInvalidate();
        }
    }

    private void layoutSubView(View view, int l, int t) {
        view.layout(l, t, view.getMeasuredWidth() + l, view.getMeasuredHeight() + t);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!stickHeader) {
            mBorder.draw(canvas);
        }
    }

    @Override
    protected boolean verifyDrawable(Drawable who) {
        return super.verifyDrawable(who) || who == mBorder;
    }


    public void setStickHeader(boolean stickHeader) {
        this.stickHeader = stickHeader;
    }

    public int getContentPadding() {
        return mContentPadding;
    }

    public void setActionListener(ActionListener actionListener) {
        mActionListener = actionListener;
    }

    @Override
    public void onClick(View v) {
        if (mActionListener == null) {
            return;
        }
        if (v == mSearch) {
            mActionListener.onSearch();
        } else if (v == mShare) {
            mActionListener.onShare();
        } else if (v == mCopy) {
            mActionListener.onCopy();
        } else if (v == mTrans) {
            mActionListener.onTrans();
        } else if (v == mDict) {
            mActionListener.onDict();
        }
    }

    interface ActionListener {
        void onSearch();
        void onShare();
        void onCopy();
        void onTrans();
        default void onDict() {}
        default void onSearchLongClick(View anchor) {}
    }
}
