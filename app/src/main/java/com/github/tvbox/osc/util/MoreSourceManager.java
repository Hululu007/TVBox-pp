package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.MoreSourceBean;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.orhanobut.hawk.Hawk;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * 多仓管理：兼容 Box 原有的单源 {@code api_url} / {@code api_history}。
 * 列表保存在 Hawk key {@code api_url_bean}（JSON 字符串），历史保存在 {@code api_history_list}。
 */
public class MoreSourceManager {
    private static final Gson GSON = new Gson();
    private static final Type LIST_TYPE = new TypeToken<ArrayList<MoreSourceBean>>() {
    }.getType();
    public static final String SEP = " | ";

    public static ArrayList<MoreSourceBean> load() {
        ArrayList<MoreSourceBean> list = new ArrayList<>();
        try {
            String json = Hawk.get(HawkConfig.API_URL_BEAN, "");
            if (json != null && !json.isEmpty()) {
                List<MoreSourceBean> parsed = GSON.fromJson(json, LIST_TYPE);
                if (parsed != null) list.addAll(parsed);
            }
        } catch (Throwable ignore) {
        }
        return list;
    }

    public static void save(List<MoreSourceBean> list) {
        ArrayList<MoreSourceBean> clean = new ArrayList<>();
        if (list != null) {
            for (MoreSourceBean b : list) {
                if (b != null && !norm(b.getSourceUrl()).isEmpty()) clean.add(b);
            }
        }
        Hawk.put(HawkConfig.API_URL_BEAN, GSON.toJson(clean));
        ArrayList<String> urls = new ArrayList<>();
        for (MoreSourceBean b : clean) urls.add(b.getSourceUrl());
        Hawk.put(HawkConfig.API_HISTORY_LIST, urls);
    }

    /** 获取仓库列表；首次使用时自动从 api_url / api_history 迁移，并保证当前地址在列表中且被选中。 */
    public static synchronized ArrayList<MoreSourceBean> getList() {
        ArrayList<MoreSourceBean> list = load();
        boolean changed = false;
        String cur = norm(String.valueOf(Hawk.get(HawkConfig.API_URL, "")));
        if (list.isEmpty()) {
            ArrayList<String> history = Hawk.get(HawkConfig.API_HISTORY, new ArrayList<String>());
            if (history != null) {
                for (String u : history) {
                    u = norm(u);
                    if (!u.isEmpty() && find(list, u) == null) {
                        list.add(new MoreSourceBean(nameFromUrl(u), u, false));
                        changed = true;
                    }
                }
            }
        }
        if (!cur.isEmpty() && !"null".equals(cur)) {
            MoreSourceBean curBean = find(list, cur);
            if (curBean == null) {
                list.add(0, new MoreSourceBean(nameFromUrl(cur), cur, true));
                changed = true;
            }
        }
        for (MoreSourceBean b : list) {
            boolean sel = !cur.isEmpty() && norm(b.getSourceUrl()).equals(cur);
            if (b.isSelected() != sel) {
                b.setSelected(sel);
                changed = true;
            }
            if (b.getSourceName().isEmpty()) {
                b.setSourceName(nameFromUrl(b.getSourceUrl()));
                changed = true;
            }
        }
        if (changed) save(list);
        return list;
    }

    public static MoreSourceBean find(List<MoreSourceBean> list, String url) {
        String u = norm(url);
        if (list == null || u.isEmpty()) return null;
        for (MoreSourceBean b : list) {
            if (norm(b.getSourceUrl()).equals(u)) return b;
        }
        return null;
    }

    /** 新增或更新一个仓库，并可直接切换到该地址。 */
    public static synchronized void addOrUpdate(String name, String url, boolean select) {
        String u = norm(url);
        if (u.isEmpty()) return;
        ArrayList<MoreSourceBean> list = getList();
        MoreSourceBean b = find(list, u);
        if (b == null) {
            b = new MoreSourceBean();
            b.setSourceUrl(u);
            list.add(0, b);
        }
        if (name != null && !name.trim().isEmpty()) b.setSourceName(name.trim());
        else if (b.getSourceName().isEmpty()) b.setSourceName(nameFromUrl(u));
        if (select) {
            applySelect(list, b);
            Hawk.put(HawkConfig.API_URL, u);
            pushHistory(u);
        }
        save(list);
    }

    /** 切换当前仓库（同步写回 api_url / api_history）。 */
    public static synchronized void switchTo(String url) {
        String u = norm(url);
        if (u.isEmpty()) return;
        ArrayList<MoreSourceBean> list = getList();
        MoreSourceBean b = find(list, u);
        if (b == null) {
            b = new MoreSourceBean(nameFromUrl(u), u, true);
            list.add(0, b);
        }
        applySelect(list, b);
        Hawk.put(HawkConfig.API_URL, u);
        pushHistory(u);
        save(list);
    }

    /** 删除仓库；若删除的是当前仓库，则自动切到列表第一个。 */
    public static synchronized void remove(String url) {
        String u = norm(url);
        ArrayList<MoreSourceBean> list = getList();
        MoreSourceBean b = find(list, u);
        if (b == null) return;
        boolean wasSelected = b.isSelected();
        list.remove(b);
        if (wasSelected) {
            String next = list.isEmpty() ? "" : list.get(0).getSourceUrl();
            for (MoreSourceBean x : list) x.setSelected(false);
            if (!next.isEmpty()) {
                list.get(0).setSelected(true);
                Hawk.put(HawkConfig.API_URL, next);
                pushHistory(next);
            } else {
                Hawk.put(HawkConfig.API_URL, "");
            }
        }
        save(list);
    }

    public static String label(MoreSourceBean b) {
        return (b.isSelected() ? "√ " : "") + b.getSourceName() + SEP + b.getSourceUrl();
    }

    public static String urlFromLabel(String label) {
        if (label == null) return "";
        int i = label.lastIndexOf(SEP);
        return norm(i >= 0 ? label.substring(i + SEP.length()) : label);
    }

    public static String nameFromUrl(String url) {
        String u = norm(url);
        if (u.isEmpty()) return "未命名仓库";
        String name = u;
        try {
            String s = u;
            int p = s.indexOf("://");
            if (p >= 0) s = s.substring(p + 3);
            int slash = s.indexOf('/');
            String host = slash >= 0 ? s.substring(0, slash) : s;
            String tail = "";
            if (slash >= 0) {
                String path = s.substring(slash + 1);
                int q = path.indexOf('?');
                if (q >= 0) path = path.substring(0, q);
                int seg = path.lastIndexOf('/');
                tail = seg >= 0 ? path.substring(seg + 1) : path;
            }
            if (!tail.isEmpty()) name = host + "-" + tail;
            else name = host;
            // clan://localhost/xxx -> localhost-xxx
            if (u.startsWith("clan://")) {
                String rest = u.substring("clan://".length());
                if (rest.startsWith("localhost/")) rest = rest.substring("localhost/".length());
                name = "本地/" + rest;
            }
        } catch (Throwable ignore) {
        }
        return name;
    }

    public static String norm(String url) {
        if (url == null) return "";
        return url.trim();
    }

    private static void applySelect(List<MoreSourceBean> list, MoreSourceBean target) {
        for (MoreSourceBean b : list) b.setSelected(b == target || norm(b.getSourceUrl()).equals(norm(target.getSourceUrl())));
    }

    public static void pushHistory(String url) {
        ArrayList<String> history = Hawk.get(HawkConfig.API_HISTORY, new ArrayList<String>());
        if (history == null) history = new ArrayList<>();
        history.remove(url);
        history.add(0, url);
        while (history.size() > 20) history.remove(history.size() - 1);
        Hawk.put(HawkConfig.API_HISTORY, history);
    }
}
