package com.tencent.mobileqq.utils;

public class ShareActionSheetBuilder {
    public static class ActionSheetItem {
        public int action;
        public String label;
        public int icon;
        public boolean iconNeedPadding;

        public ActionSheetItem() {}

        public ActionSheetItem(int action) {
            this.action = action;
        }

        public static ActionSheetItem build(int action) {
            return new ActionSheetItem(action);
        }
    }
}
