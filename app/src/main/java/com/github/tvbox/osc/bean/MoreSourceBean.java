package com.github.tvbox.osc.bean;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 多仓（仓库/线路）条目，对应影视仓的 MoreSourceBean。
 * 以 JSON 形式保存在 Hawk key {@code api_url_bean} 中。
 */
public class MoreSourceBean implements Serializable {
    private String sourceName = "";
    private String sourceUrl = "";
    private List<String> localLineUrls = new ArrayList<>();
    private boolean isLocalPackage = false;
    private boolean isSelected = false;
    private boolean showDelete = true;

    public MoreSourceBean() {
    }

    public MoreSourceBean(String sourceName, String sourceUrl, boolean isSelected) {
        this.sourceName = sourceName;
        this.sourceUrl = sourceUrl;
        this.isSelected = isSelected;
    }

    public String getSourceName() {
        return sourceName == null ? "" : sourceName;
    }

    public void setSourceName(String sourceName) {
        this.sourceName = sourceName;
    }

    public String getSourceUrl() {
        return sourceUrl == null ? "" : sourceUrl;
    }

    public void setSourceUrl(String sourceUrl) {
        this.sourceUrl = sourceUrl;
    }

    public List<String> getLocalLineUrls() {
        if (localLineUrls == null) localLineUrls = new ArrayList<>();
        return localLineUrls;
    }

    public void setLocalLineUrls(List<String> localLineUrls) {
        this.localLineUrls = localLineUrls;
    }

    public boolean isLocalPackage() {
        return isLocalPackage;
    }

    public void setLocalPackage(boolean localPackage) {
        isLocalPackage = localPackage;
    }

    public boolean isSelected() {
        return isSelected;
    }

    public void setSelected(boolean selected) {
        isSelected = selected;
    }

    public boolean isShowDelete() {
        return showDelete;
    }

    public void setShowDelete(boolean showDelete) {
        this.showDelete = showDelete;
    }
}
