package com.github.tvbox.osc.util;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.HomeTabBean;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.orhanobut.hawk.Hawk;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 首页快捷按钮配置（对应影视仓 HomeTabBean 列表，Hawk key: home_tab_list）。
 */
public class HomeTabManager {
    public static final String KEY = "home_tab_list";
    private static final List<String> IDS = new ArrayList<>(Arrays.asList(
            "history", "live", "search", "config", "line", "drive", "collect", "push", "setting"));
    private static final List<String> NAMES = new ArrayList<>(Arrays.asList(
            "历史", "直播", "搜索", "配置", "线路", "网盘", "收藏", "推送", "设置"));
    private static final Gson GSON = new Gson();
    private static final Type TYPE = new TypeToken<ArrayList<HomeTabBean>>() {
    }.getType();

    private static int iconOf(String tabId) {
        switch (tabId) {
            case "history": return R.drawable.icon_history;
            case "live": return R.drawable.icon_live;
            case "search": return R.drawable.icon_search;
            case "config": return R.drawable.ic_store;
            case "line": return R.drawable.ic_change_line;
            case "drive": return R.drawable.hm_folder;
            case "collect": return R.drawable.icon_collect;
            case "push": return R.drawable.icon_push;
            case "setting": return R.drawable.icon_setting_small;
            default: return R.drawable.icon_history;
        }
    }

    public static ArrayList<HomeTabBean> defaults() {
        ArrayList<HomeTabBean> list = new ArrayList<>();
        for (int i = 0; i < IDS.size(); i++) {
            HomeTabBean b = new HomeTabBean();
            b.tabId = IDS.get(i);
            b.tabName = NAMES.get(i);
            b.tabIndex = i;
            b.drawableId = iconOf(b.tabId);
            b.visible = true;
            list.add(b);
        }
        return list;
    }

    public static ArrayList<HomeTabBean> getTabs() {
        try {
            String json = Hawk.get(KEY, "");
            if (json != null && !json.isEmpty()) {
                List<HomeTabBean> saved = GSON.fromJson(json, TYPE);
                if (saved != null && !saved.isEmpty()) {
                    ArrayList<HomeTabBean> out = new ArrayList<>();
                    for (HomeTabBean b : saved) {
                        if (b == null || b.tabId == null || !IDS.contains(b.tabId)) continue;
                        b.drawableId = iconOf(b.tabId);
                        if (b.tabName == null || b.tabName.isEmpty()) b.tabName = NAMES.get(IDS.indexOf(b.tabId));
                        out.add(b);
                    }
                    if (!out.isEmpty()) return out;
                }
            }
        } catch (Throwable ignore) {
        }
        return defaults();
    }

    public static void save(ArrayList<HomeTabBean> list) {
        if (list == null || list.isEmpty()) return;
        Collections.sort(list, new Comparator<HomeTabBean>() {
            @Override
            public int compare(HomeTabBean a, HomeTabBean b) {
                return Integer.compare(a.tabIndex, b.tabIndex);
            }
        });
        Hawk.put(KEY, GSON.toJson(list));
    }
}
