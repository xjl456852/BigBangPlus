package com.forfan.bigbang.component.activity.searchengine;

import android.app.Activity;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.forfan.bigbang.R;
import com.forfan.bigbang.component.activity.searchengine.listener.OnItemClickListener;
import com.forfan.bigbang.component.activity.searchengine.view.ListViewDecoration;
import com.forfan.bigbang.component.base.BaseActivity;
import com.forfan.bigbang.entity.SearchEngine;
import com.forfan.bigbang.util.ConstantUtil;
import com.forfan.bigbang.util.SearchEngineUtil;
import com.forfan.bigbang.util.SnackBarUtil;
import com.forfan.bigbang.util.ToastUtil;
import com.forfan.bigbang.util.UrlCountUtil;
import com.forfan.bigbang.view.Dialog;
import com.forfan.bigbang.view.DialogFragment;
import com.forfan.bigbang.view.SimpleDialog;
import com.shang.commonjar.contentProvider.SPHelper;
import com.shang.utils.StatusBarCompat;

import java.util.ArrayList;
import java.util.Collections;

public class SearchEngineActivity extends BaseActivity {
    private Activity mContext;
    private ArrayList<SearchEngine> searchEngines;
    private MenuAdapter mMenuAdapter;
    private LinearLayoutManager mLinearLayoutManager;
    private RecyclerView swipeMenuRecyclerView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StatusBarCompat.setupStatusBarView(this, (ViewGroup) getWindow().getDecorView(), true, R.color.colorPrimary);
        setContentView(R.layout.activity_search_engine);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.setting_search_engine);
        }

        mContext = this;
        searchEngines = SearchEngineUtil.getInstance().getSearchEngines();
        swipeMenuRecyclerView = findViewById(R.id.recyclerview);
        mLinearLayoutManager = new LinearLayoutManager(this);
        swipeMenuRecyclerView.setLayoutManager(mLinearLayoutManager);
        swipeMenuRecyclerView.setHasFixedSize(true);
        swipeMenuRecyclerView.setItemAnimator(new DefaultItemAnimator());
        swipeMenuRecyclerView.addItemDecoration(new ListViewDecoration());

        mMenuAdapter = new MenuAdapter(searchEngines);
        mMenuAdapter.setOnItemClickListener(onItemClickListener);
        mMenuAdapter.setOnItemLongClickListener(this::showItemActionDialog);
        swipeMenuRecyclerView.setAdapter(mMenuAdapter);

        new ItemTouchHelper(new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, ItemTouchHelper.LEFT) {
            @Override
            public boolean onMove(RecyclerView recyclerView, RecyclerView.ViewHolder viewHolder, RecyclerView.ViewHolder target) {
                int fromPosition = viewHolder.getBindingAdapterPosition();
                int toPosition = target.getBindingAdapterPosition();
                if (fromPosition >= 0 && toPosition >= 0) {
                    Collections.swap(searchEngines, fromPosition, toPosition);
                    int curSel = SPHelper.getInt(ConstantUtil.BROWSER_SELECTION, 0);
                    if (curSel == fromPosition) {
                        SPHelper.save(ConstantUtil.BROWSER_SELECTION, toPosition);
                    } else if (curSel == toPosition) {
                        SPHelper.save(ConstantUtil.BROWSER_SELECTION, fromPosition);
                    }
                    mMenuAdapter.notifyItemMoved(fromPosition, toPosition);
                    SearchEngineUtil.getInstance().save(searchEngines);
                    return true;
                }
                return false;
            }

            @Override
            public void onSwiped(RecyclerView.ViewHolder viewHolder, int direction) {
                int pos = viewHolder.getBindingAdapterPosition();
                if (searchEngines.size() <= 1) {
                    SnackBarUtil.show(swipeMenuRecyclerView, getString(R.string.can_not_delete));
                    mMenuAdapter.notifyItemChanged(pos);
                    return;
                }
                UrlCountUtil.onEvent(UrlCountUtil.CLICK_SEARCH_ENGINE_DEL);
                searchEngines.remove(pos);
                int curSel = SPHelper.getInt(ConstantUtil.BROWSER_SELECTION, 0);
                if (curSel == pos) {
                    SPHelper.save(ConstantUtil.BROWSER_SELECTION, 0);
                } else if (curSel > pos) {
                    SPHelper.save(ConstantUtil.BROWSER_SELECTION, curSel - 1);
                }
                SearchEngineUtil.getInstance().save(searchEngines);
                mMenuAdapter.notifyDataSetChanged();
            }
        }).attachToRecyclerView(swipeMenuRecyclerView);

        findViewById(R.id.add_search).setOnClickListener(v -> {
            UrlCountUtil.onEvent(UrlCountUtil.CLICK_SEARCH_ENGINE_ADD);
            showAddSearchEngineDialog();
        });
    }

    private void showItemActionDialog(int position) {
        new AlertDialog.Builder(this)
                .setItems(new String[]{getString(R.string.edit), getString(R.string.delete)}, (dialog, which) -> {
                    if (which == 0) {
                        UrlCountUtil.onEvent(UrlCountUtil.CLICK_SEARCH_ENGINE_EDIT);
                        showEidtSearchEngineDialog(position);
                    } else {
                        if (searchEngines.size() <= 1) {
                            SnackBarUtil.show(swipeMenuRecyclerView, getString(R.string.can_not_delete));
                            return;
                        }
                        UrlCountUtil.onEvent(UrlCountUtil.CLICK_SEARCH_ENGINE_DEL);
                        searchEngines.remove(position);
                        int curSel = SPHelper.getInt(ConstantUtil.BROWSER_SELECTION, 0);
                        if (curSel == position) {
                            SPHelper.save(ConstantUtil.BROWSER_SELECTION, 0);
                        } else if (curSel > position) {
                            SPHelper.save(ConstantUtil.BROWSER_SELECTION, curSel - 1);
                        }
                        SearchEngineUtil.getInstance().save(searchEngines);
                        mMenuAdapter.notifyDataSetChanged();
                    }
                })
                .show();
    }

    private void showAddSearchEngineDialog() {
        SimpleDialog.Builder builder = new SimpleDialog.Builder(R.style.SimpleDialogLight) {
            public EditText editName;
            public EditText editUrl;

            @Override
            protected void onBuildDone(Dialog dialog) {
                super.onBuildDone(dialog);
                dialog.layoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                editName = (EditText) dialog.findViewById(R.id.search_name);
                editUrl = (EditText) dialog.findViewById(R.id.search_url);
            }

            @Override
            public void onPositiveActionClicked(DialogFragment fragment) {
                if (TextUtils.isEmpty(editName.getText().toString()) || TextUtils.isEmpty(editUrl.getText().toString())) {
                    SnackBarUtil.show(swipeMenuRecyclerView, getResources().getString(R.string.save_search_engine_fail));
                    return;
                }
                SearchEngineUtil.getInstance().addSearchEngine(new SearchEngine(editName.getText().toString(), editUrl.getText().toString()));
                mMenuAdapter.notifyDataSetChanged();
                SearchEngineUtil.getInstance().save(searchEngines);
                super.onPositiveActionClicked(fragment);
            }

            @Override
            public void onDismiss(DialogInterface dialog) {
                super.onCancel(dialog);
            }
        };
        builder.contentView(R.layout.search_engine_edit);
        builder.title(getResources().getString(R.string.add));
        builder.positiveAction(this.getString(R.string.confirm));
        builder.negativeAction(getString(R.string.cancel));
        DialogFragment fragment = DialogFragment.newInstance(builder);
        fragment.show(getSupportFragmentManager(), null);
    }

    private OnItemClickListener onItemClickListener = new OnItemClickListener() {
        @Override
        public void onItemClick(int position) {
            if (position < 0 || position >= searchEngines.size()) return;
            SPHelper.save(ConstantUtil.BROWSER_SELECTION, position);
            String title = searchEngines.get(position).title;
            ToastUtil.show("已设为默认搜索引擎：" + title);
            mMenuAdapter.notifyDataSetChanged();
        }
    };

    private void showEidtSearchEngineDialog(int adapterPosition) {
        SearchEngine searchEngine = searchEngines.get(adapterPosition);
        SimpleDialog.Builder builder = new SimpleDialog.Builder(R.style.SimpleDialogLight) {
            public EditText editName;
            public EditText editUrl;

            @Override
            protected void onBuildDone(Dialog dialog) {
                super.onBuildDone(dialog);
                dialog.layoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                editName = (EditText) dialog.findViewById(R.id.search_name);
                editUrl = (EditText) dialog.findViewById(R.id.search_url);
                editName.setText(searchEngine.title);
                editName.setSelection(searchEngine.title.length());
                editUrl.setText(searchEngine.url);
            }

            @Override
            public void onPositiveActionClicked(DialogFragment fragment) {
                if (TextUtils.isEmpty(editName.getText().toString()) || TextUtils.isEmpty(editUrl.getText().toString())) {
                    SnackBarUtil.show(swipeMenuRecyclerView, getString(R.string.save_search_engine_fail));
                    return;
                }
                searchEngine.url = editUrl.getText().toString();
                searchEngine.title = editName.getText().toString();
                mMenuAdapter.notifyDataSetChanged();
                SearchEngineUtil.getInstance().save(searchEngines);
                super.onPositiveActionClicked(fragment);
            }

            @Override
            public void onDismiss(DialogInterface dialog) {
                super.onCancel(dialog);
            }
        };
        builder.contentView(R.layout.search_engine_edit);
        builder.title(getString(R.string.xiugai));
        builder.positiveAction(this.getString(R.string.confirm));
        builder.negativeAction(getString(R.string.cancel));
        DialogFragment fragment = DialogFragment.newInstance(builder);
        fragment.show(getSupportFragmentManager(), null);
    }
}
