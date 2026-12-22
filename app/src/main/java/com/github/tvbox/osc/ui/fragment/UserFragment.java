package com.github.tvbox.osc.ui.fragment;

import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.BounceInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.bean.HomeTabBean;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.RoomDataManger;
import com.github.tvbox.osc.ui.activity.CollectActivity;
import com.github.tvbox.osc.ui.activity.DetailActivity;
import com.github.tvbox.osc.ui.activity.DriveActivity;
import com.github.tvbox.osc.ui.activity.FastSearchActivity;
import com.github.tvbox.osc.ui.activity.HistoryActivity;
import com.github.tvbox.osc.ui.activity.HomeActivity;
import com.github.tvbox.osc.ui.activity.LivePlayActivity;
import com.github.tvbox.osc.ui.activity.PushActivity;
import com.github.tvbox.osc.ui.activity.SearchActivity;
import com.github.tvbox.osc.ui.activity.SettingActivity;
import com.github.tvbox.osc.ui.adapter.HomeHotVodAdapter;
import com.github.tvbox.osc.ui.dialog.ApiDialog;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HomeTabManager;
import com.github.tvbox.osc.util.MoreSourceManager;
import com.github.tvbox.osc.util.UA;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

import me.jessyan.autosize.utils.AutoSizeUtils;

/**
 * 影视仓风格首页：顶部快捷按钮（历史/直播/搜索/配置/线路/网盘/收藏/推送/设置）+ 热播/推荐/历史海报墙。
 */
public class UserFragment extends BaseLazyFragment implements View.OnClickListener {
    private LinearLayout homeTabContainer;
    private List<Movie.Video> homeSourceRec;
    public static HomeHotVodAdapter homeHotVodAdapter;
    public static TvRecyclerView tvHotList;

    public static UserFragment newInstance() {
        return new UserFragment();
    }

    public static UserFragment newInstance(List<Movie.Video> recVod) {
        return new UserFragment().setArguments(recVod);
    }

    public UserFragment setArguments(List<Movie.Video> recVod) {
        this.homeSourceRec = recVod;
        return this;
    }

    @Override
    protected int getLayoutResID() {
        return R.layout.fragment_user;
    }

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        homeTabContainer = findViewById(R.id.home_tab_container);
        buildHomeTabs();

        tvHotList = findViewById(R.id.tvHotList);
        tvHotList.setHasFixedSize(true);
        tvHotList.setLayoutManager(new V7GridLayoutManager(mContext, 5));
        homeHotVodAdapter = new HomeHotVodAdapter();
        homeHotVodAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                Movie.Video video = (Movie.Video) adapter.getItem(position);
                if (video == null || ApiConfig.get().getSourceBeanList().isEmpty()) return;
                if (TextUtils.isEmpty(video.id) || video.id.startsWith("msearch:")) {
                    Intent intent = new Intent(mContext, FastSearchActivity.class);
                    intent.putExtra("title", video.name);
                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    mActivity.startActivity(intent);
                    return;
                }
                Bundle bundle = new Bundle();
                bundle.putString("id", video.id);
                bundle.putString("sourceKey", video.sourceKey);
                bundle.putBoolean("NeedResearch", true);
                bundle.putString("title", video.name);
                jumpActivity(DetailActivity.class, bundle);
            }
        });
        homeHotVodAdapter.setOnItemLongClickListener(new BaseQuickAdapter.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(BaseQuickAdapter adapter, View view, int position) {
                Movie.Video video = (Movie.Video) adapter.getItem(position);
                if (video == null || ApiConfig.get().getSourceBeanList().isEmpty()) return false;
                Intent intent = new Intent(mContext, FastSearchActivity.class);
                intent.putExtra("title", video.name);
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                mActivity.startActivity(intent);
                return true;
            }
        });
        tvHotList.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                if (itemView != null) {
                    itemView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(300)
                            .setInterpolator(new BounceInterpolator()).start();
                }
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                if (itemView != null) {
                    itemView.animate().scaleX(1.07f).scaleY(1.07f).setDuration(300)
                            .setInterpolator(new BounceInterpolator()).start();
                }
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
            }
        });
        tvHotList.setAdapter(homeHotVodAdapter);
        initHomeHotVod(homeHotVodAdapter);
    }

    @Override
    public void onFragmentResume() {
        super.onFragmentResume();
        if (Hawk.get(HawkConfig.HOME_REC, 0) == 2) {
            List<VodInfo> allVodRecord = RoomDataManger.getAllVodRecord(20);
            List<Movie.Video> vodList = new ArrayList<>();
            for (VodInfo vodInfo : allVodRecord) {
                Movie.Video vod = new Movie.Video();
                vod.id = vodInfo.id;
                vod.sourceKey = vodInfo.sourceKey;
                vod.name = vodInfo.name;
                vod.pic = vodInfo.pic;
                if (vodInfo.playNote != null && !vodInfo.playNote.isEmpty())
                    vod.note = "上次看到" + vodInfo.playNote;
                vodList.add(vod);
            }
            if (homeHotVodAdapter != null) homeHotVodAdapter.setNewData(vodList);
        }
    }

    private void buildHomeTabs() {
        if (homeTabContainer == null) return;
        homeTabContainer.removeAllViews();
        ArrayList<HomeTabBean> tabs = HomeTabManager.getTabs();
        int iconSize = AutoSizeUtils.mm2px(mContext, 24f);
        for (int i = 0; i < tabs.size(); i++) {
            HomeTabBean tab = tabs.get(i);
            View item = LayoutInflater.from(mContext).inflate(R.layout.home_tab_view, new FrameLayout(mContext));
            TextView tv = item.findViewById(R.id.tvName);
            if (i == 0) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) tv.getLayoutParams();
                lp.leftMargin = AutoSizeUtils.mm2px(mContext, 5f);
            }
            tv.setText(tab.tabName);
            tv.setId(tab.tabId.hashCode());
            tv.setOnClickListener(this);
            tv.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    if (v.getId() == "history".hashCode()) {
                        HomeActivity.homeRecf();
                        HomeActivity.reHome(mContext);
                        return true;
                    }
                    return false;
                }
            });
            Drawable drawable = ContextCompat.getDrawable(mContext, tab.drawableId);
            if (drawable != null) {
                drawable.setBounds(0, 0, iconSize, iconSize);
                tv.setCompoundDrawables(drawable, null, null, null);
            }
            if (tab.visible) homeTabContainer.addView(item);
        }
    }

    private void initHomeHotVod(HomeHotVodAdapter adapter) {
        if (Hawk.get(HawkConfig.HOME_REC, 0) == 1) {
            if (homeSourceRec != null && !homeSourceRec.isEmpty()) {
                adapter.setNewData(homeSourceRec);
                return;
            }
        } else if (Hawk.get(HawkConfig.HOME_REC, 0) == 2) {
            return;
        }
        try {
            Calendar cal = Calendar.getInstance();
            int year = cal.get(Calendar.YEAR);
            int month = cal.get(Calendar.MONTH) + 1;
            int day = cal.get(Calendar.DATE);
            String today = String.format("%d%d%d", year, month, day);
            String requestDay = Hawk.get("home_hot_day", "");
            if (requestDay.equals(today)) {
                String json = Hawk.get("home_hot", "");
                if (!json.isEmpty()) {
                    adapter.setNewData(loadHots(json));
                    return;
                }
            }
            String doubanHotURL = "https://movie.douban.com/j/new_search_subjects?sort=U&range=0,10&tags=&playable=1&start=0&year_range=" + year + "," + year;
            String userAgent = UA.random();
            OkGo.<String>get(doubanHotURL).headers("User-Agent", userAgent).execute(new AbsCallback<String>() {
                @Override
                public void onSuccess(Response<String> response) {
                    String netJson = response.body();
                    Hawk.put("home_hot_day", today);
                    Hawk.put("home_hot", netJson);
                    mActivity.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            adapter.setNewData(loadHots(netJson));
                        }
                    });
                }

                @Override
                public String convertResponse(okhttp3.Response response) throws Throwable {
                    return response.body().string();
                }
            });
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    private ArrayList<Movie.Video> loadHots(String json) {
        ArrayList<Movie.Video> result = new ArrayList<>();
        try {
            JsonObject infoJson = new Gson().fromJson(json, JsonObject.class);
            JsonArray array = infoJson.getAsJsonArray("data");
            for (JsonElement ele : array) {
                JsonObject obj = (JsonObject) ele;
                Movie.Video vod = new Movie.Video();
                vod.name = obj.get("title").getAsString();
                vod.note = obj.get("rate").getAsString();
                vod.pic = obj.get("cover").getAsString();
                result.add(vod);
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    @Override
    public void onClick(View v) {
        FastClickCheckUtil.check(v);
        int id = v.getId();
        if (id == "live".hashCode()) {
            jumpActivity(LivePlayActivity.class);
        } else if (id == "search".hashCode()) {
            jumpActivity(SearchActivity.class);
        } else if (id == "setting".hashCode()) {
            jumpActivity(SettingActivity.class);
        } else if (id == "history".hashCode()) {
            jumpActivity(HistoryActivity.class);
        } else if (id == "push".hashCode()) {
            jumpActivity(PushActivity.class);
        } else if (id == "collect".hashCode()) {
            jumpActivity(CollectActivity.class);
        } else if (id == "drive".hashCode()) {
            jumpActivity(DriveActivity.class);
        } else if (id == "line".hashCode()) {
            if (mActivity instanceof HomeActivity) {
                ((HomeActivity) mActivity).showSiteSwitch();
            }
        } else if (id == "config".hashCode()) {
            showApiConfigDialog();
        }
    }

    private void showApiConfigDialog() {
        final String oldApi = String.valueOf(Hawk.get(HawkConfig.API_URL, ""));
        final ApiDialog dialog = new ApiDialog(mActivity);
        EventBus.getDefault().register(dialog);
        dialog.setOnListener(new ApiDialog.OnListener() {
            @Override
            public void onchange(String api) {
                Hawk.put(HawkConfig.API_URL, api);
                MoreSourceManager.addOrUpdate(null, api, true);
            }
        });
        dialog.setOnDismissListener(d -> {
            EventBus.getDefault().unregister(dialog);
            String now = String.valueOf(Hawk.get(HawkConfig.API_URL, ""));
            if (!now.equals(oldApi)) {
                Toast.makeText(mActivity, "已切换配置，正在重新加载", Toast.LENGTH_SHORT).show();
                HomeActivity.reHome(mActivity);
            }
        });
        dialog.show();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void server(com.github.tvbox.osc.event.ServerEvent event) {
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        EventBus.getDefault().unregister(this);
    }
}
