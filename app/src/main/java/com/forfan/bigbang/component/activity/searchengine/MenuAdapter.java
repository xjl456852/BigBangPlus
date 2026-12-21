package com.forfan.bigbang.component.activity.searchengine;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.searchengine.listener.OnItemClickListener;
import com.forfan.bigbang.entity.SearchEngine;
import com.forfan.bigbang.util.ConstantUtil;
import com.shang.commonjar.contentProvider.SPHelper;

import java.util.List;

public class MenuAdapter extends RecyclerView.Adapter<MenuAdapter.DefaultViewHolder> {

    private List<SearchEngine> searchEngines;
    private OnItemClickListener mOnItemClickListener;
    private OnItemLongClickListener mOnItemLongClickListener;

    public interface OnItemLongClickListener {
        void onItemLongClick(int position);
    }

    public MenuAdapter(List<SearchEngine> titles) {
        this.searchEngines = titles;
    }

    public void setOnItemClickListener(OnItemClickListener onItemClickListener) {
        this.mOnItemClickListener = onItemClickListener;
    }

    public void setOnItemLongClickListener(OnItemLongClickListener listener) {
        this.mOnItemLongClickListener = listener;
    }

    @Override
    public int getItemCount() {
        return searchEngines == null ? 0 : searchEngines.size();
    }

    @NonNull
    @Override
    public DefaultViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item, parent, false);
        return new DefaultViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull DefaultViewHolder holder, int position) {
        holder.setData(searchEngines.get(position), position);
        holder.setOnItemClickListener(mOnItemClickListener);
        holder.setOnItemLongClickListener(mOnItemLongClickListener);
    }

    static class DefaultViewHolder extends RecyclerView.ViewHolder implements View.OnClickListener, View.OnLongClickListener {
        private final View backGround;
        TextView tvUrl;
        TextView tvTitle;
        OnItemClickListener mOnItemClickListener;
        OnItemLongClickListener mOnItemLongClickListener;

        public DefaultViewHolder(View itemView) {
            super(itemView);
            itemView.setOnClickListener(this);
            itemView.setOnLongClickListener(this);
            tvTitle = itemView.findViewById(R.id.tv_title);
            tvUrl = itemView.findViewById(R.id.tv_url);
            backGround = itemView.findViewById(R.id.background);
        }

        public void setOnItemClickListener(OnItemClickListener onItemClickListener) {
            this.mOnItemClickListener = onItemClickListener;
        }

        public void setOnItemLongClickListener(OnItemLongClickListener listener) {
            this.mOnItemLongClickListener = listener;
        }

        public void setData(SearchEngine searchEngine, int position) {
            boolean selected = SPHelper.getInt(ConstantUtil.BROWSER_SELECTION, 0) == position;
            this.tvTitle.setText(selected ? ("✓ " + searchEngine.title + "（当前默认）") : searchEngine.title);
            this.tvTitle.setTextColor(selected ? android.graphics.Color.parseColor("#00796B")
                    : android.graphics.Color.parseColor("#1E293B"));
            this.tvTitle.getPaint().setFakeBoldText(selected);
            this.tvUrl.setText(searchEngine.url);
            if (selected) {
                backGround.setBackgroundResource(R.drawable.borders);
            } else {
                backGround.setBackgroundResource(R.drawable.transpate);
            }
        }

        @Override
        public void onClick(View v) {
            if (mOnItemClickListener != null && getBindingAdapterPosition() != RecyclerView.NO_POSITION) {
                mOnItemClickListener.onItemClick(getBindingAdapterPosition());
            }
        }

        @Override
        public boolean onLongClick(View v) {
            if (mOnItemLongClickListener != null && getBindingAdapterPosition() != RecyclerView.NO_POSITION) {
                mOnItemLongClickListener.onItemLongClick(getBindingAdapterPosition());
                return true;
            }
            return false;
        }
    }
}
