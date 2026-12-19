package com.forfan.bigbang.onestep;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.forfan.bigbang.R;

import java.util.ArrayList;
import java.util.List;

public class AppsAdapter extends RecyclerView.Adapter<AppsAdapter.MyViewHolder> {
    private final Context mContext;
    private List<ResolveInfoWrap> items = new ArrayList<>();
    private OnItemClickListener mOnItemClicklitener;

    public AppsAdapter(Context c) {
        mContext = c;
    }

    @NonNull
    @Override
    public MyViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View convertView = LayoutInflater.from(mContext).inflate(R.layout.item_app_intent, parent, false);
        return new MyViewHolder(convertView);
    }

    @Override
    public void onBindViewHolder(@NonNull MyViewHolder holder, int position) {
        holder.setItem(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    public void setItems(List<ResolveInfoWrap> items) {
        this.items = items;
    }

    public void setOnItemClickListener(OnItemClickListener onItemClickListener) {
        mOnItemClicklitener = onItemClickListener;
    }

    public interface OnItemClickListener {
        void onItemClicked(ResolveInfoWrap item);
    }

    class MyViewHolder extends RecyclerView.ViewHolder {
        public MyViewHolder(View itemView) {
            super(itemView);
        }

        public void setItem(ResolveInfoWrap appItem) {
            ((ImageView) itemView.findViewById(R.id.app_icon))
                    .setImageDrawable(appItem.resolveInfo.loadIcon(mContext.getPackageManager()));
            itemView.setOnClickListener(v -> {
                if (mOnItemClicklitener != null) {
                    mOnItemClicklitener.onItemClicked(appItem);
                }
            });
        }
    }
}
