package com.forfan.bigbang.util;

import com.forfan.bigbang.entity.SearchEngine;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.shang.commonjar.contentProvider.SPHelper;

import java.util.ArrayList;

/**
 * Created by wangyan-pd on 2016/12/3.
 */

public class SearchEngineUtil {
    private static final String SEARCH_ENGINES = "search_engines_list";
    private static final String ENGINES = "[{\n" +
            "\"title\":\"百度\",\n" +
            "\"url\":\"https://m.baidu.com/s?word=\"\n" +
            "},{\n" +
            "\"title\":\"必应\",\n" +
            "\"url\":\"https://cn.bing.com/search?q=\"\n" +
            "},{\n" +
            "\"title\":\"谷歌\",\n" +
            "\"url\":\"https://www.google.com/search?q=\"\n" +
            "},{\n" +
            "\"title\":\"知乎\",\n" +
            "\"url\":\"https://www.zhihu.com/search?q=\"\n" +
            "},{\n" +
            "\"title\":\"维基百科\",\n" +
            "\"url\":\"https://zh.wikipedia.org/wiki/\"\n" +
            "},{\n" +
            "\"title\":\"哔哩哔哩\",\n" +
            "\"url\":\"https://search.bilibili.com/all?keyword=\"\n" +
            "},{\n" +
            "\"title\":\"淘宝\",\n" +
            "\"url\":\"https://s.m.taobao.com/h5?q=\"\n" +
            "}]";
    private static SearchEngineUtil searchEngineUtil;
    private ArrayList<SearchEngine> searchEngines;

    public void save(ArrayList<SearchEngine> searchEngines) {
        if (searchEngines != null && !searchEngines.isEmpty()) {
            SPHelper.save(SEARCH_ENGINES, new Gson().toJson(searchEngines));
            searchEngineUtil.searchEngines = searchEngines;
        }
    }

    public ArrayList<String> getSearchEngineNames() {
        ArrayList<String> names = new ArrayList<>();
        for (SearchEngine s : getSearchEngines()) {
            names.add(s.title);
        }
        return names;
    }

    public static SearchEngineUtil getInstance() {
        if (searchEngineUtil == null) {
            searchEngineUtil = new SearchEngineUtil();
        }
        if (searchEngineUtil.searchEngines == null || searchEngineUtil.searchEngines.isEmpty()) {
            String s = SPHelper.getString(SEARCH_ENGINES, ENGINES);
            try {
                searchEngineUtil.searchEngines = new Gson().fromJson(s, new TypeToken<ArrayList<SearchEngine>>() {
                }.getType());
            } catch (Throwable ignored) {
                searchEngineUtil.searchEngines = null;
            }
            if (searchEngineUtil.searchEngines == null || searchEngineUtil.searchEngines.isEmpty()) {
                searchEngineUtil.searchEngines = new Gson().fromJson(ENGINES, new TypeToken<ArrayList<SearchEngine>>() {
                }.getType());
            }
        }
        return searchEngineUtil;
    }

    public ArrayList<SearchEngine> getSearchEngines() {
        if (searchEngines == null || searchEngines.isEmpty()) {
            searchEngines = new Gson().fromJson(ENGINES, new TypeToken<ArrayList<SearchEngine>>() {
            }.getType());
        }
        return searchEngines;
    }

    public int getSelectedIndex() {
        ArrayList<SearchEngine> list = getSearchEngines();
        int idx = SPHelper.getInt(ConstantUtil.BROWSER_SELECTION, 0);
        if (idx < 0 || idx >= list.size()) {
            idx = 0;
            SPHelper.save(ConstantUtil.BROWSER_SELECTION, 0);
        }
        return idx;
    }

    public SearchEngine getSelectedEngine() {
        ArrayList<SearchEngine> list = getSearchEngines();
        return list.get(getSelectedIndex());
    }

    public SearchEngine getEngineAt(int index) {
        ArrayList<SearchEngine> list = getSearchEngines();
        if (index < 0 || index >= list.size()) {
            return list.get(0);
        }
        return list.get(index);
    }

    public void addSearchEngine(SearchEngine searchEngine) {
        if (searchEngine != null) {
            getSearchEngines().add(searchEngine);
        }
    }
}
