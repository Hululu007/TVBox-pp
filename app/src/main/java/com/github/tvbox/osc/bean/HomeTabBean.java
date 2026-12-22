package com.github.tvbox.osc.bean;

import java.io.Serializable;

/**
 * 首页快捷按钮（影视仓 HomeTabBean）。
 */
public class HomeTabBean implements Serializable {
    public int drawableId;
    public boolean isModify;
    public String tabId;
    public int tabIndex;
    public String tabName;
    public boolean visible = true;
}
