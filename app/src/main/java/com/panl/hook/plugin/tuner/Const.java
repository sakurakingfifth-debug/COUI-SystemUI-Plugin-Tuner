package com.panl.hook.plugin.tuner;

public final class Const {

    public static final String K_ENABLED = "fct_enabled";
    public static final String K_OPACITY = "fct_opacity";
    public static final String K_BLUR = "fct_blur";
    public static final String K_COLOR = "fct_color";
    public static final String K_VER = "fct_ver";
    public static final String K_MATCH = "fct_match_card";
    /** 点开胶囊后大卡片的底色强度：100 = 原厂，0 = 完全透出壁纸 */
    public static final String K_CARD_BG = "fct_card_bg";
    /** 侧滑返回箭头改成竖向小胶囊：1 = 开，0 = 原厂 */
    public static final String K_BACK_CAPSULE = "fct_back_capsule";
    /** 相机大师模式的调色盘入口（实验）：1 = 显示，0 = 关闭；默认关闭。 */
    public static final String K_CAMERA_PALETTE = "fct_camera_palette_entry";
    /** 有字桌面大图标/文件夹对齐：缺失或0保持原厂；只由用户在系统桌面设置页手动开启。 */
    public static final String K_DESKTOP_ICON_ALIGN = "fct_desktop_icon_align";
    /** 系统桌面 App 打开/退出 3D 卡片动画：缺失或0保持原厂；1开启。 */
    public static final String K_DESKTOP_APP_TILT = "fct_desktop_app_tilt";
    /** 3D 卡片动画剧烈程度（百分比）：0–200，默认 100。 */
    public static final String K_DESKTOP_APP_TILT_STRENGTH = "fct_desktop_app_tilt_strength";
    /** 四指收拢/张开切换应用气泡模式（开启时强制所有应用支持气泡）：缺失或 0 关闭，1 开启。 */
    public static final String K_APP_BUBBLE_GESTURE = "fct_app_bubble_gesture";
    /** 处于气泡模式（气泡展开）时给背景添加模糊：缺失或 0 关闭，1 开启。 */
    public static final String K_APP_BUBBLE_BLUR = "fct_app_bubble_blur";
    /** 四指收拢/张开进入退出 ColorOS 小窗：缺失或 0 关闭，1 开启；与气泡手势二选一。 */
    public static final String K_APP_SMALLWINDOW_GESTURE = "fct_app_smallwindow_gesture";
    /** 气泡顶部图标跟随系统桌面图标包样式并优化白边：缺失或 0 关闭，1 开启。 */
    public static final String K_APP_BUBBLE_ICON_PACK = "fct_app_bubble_icon_pack";
    /** 设备空间识别国际版 OHealth 已配对的欧加手表/手环；缺失/0关闭，1开启。 */
    public static final String K_DEVICE_SPACE_WATCH_BRIDGE = "fct_device_space_watch_bridge";
    /**
     * 旧芯片专场：两个开关都只在用户首次手动开启时写入 1，之后才记住 0/1。
     * 缺失或读取失败一律按 0 处理；不要加入 FirstRun 的默认关闭列表。
     */
    public static final String K_OLDCHIP_NOTIFICATION_BLUR_OFF =
            "fct_oldchip_disable_notification_blur";
    public static final String K_OLDCHIP_CONTROL_CENTER_BLUR_OFF =
            "fct_oldchip_disable_control_center_blur";
    /** 旧芯片专场：关闭通知卡片与控制中心磁贴的半透明取色材质，恢复普通纯色底。 */
    public static final String K_OLDCHIP_MATERIAL_TINT_OFF =
            "fct_oldchip_disable_material_tint";
    /** 旧芯片专场：关闭锁屏四个小组件与底部手电筒/相机快捷按钮的实时模糊底，换成纯色。 */
    public static final String K_OLDCHIP_LOCKSCREEN_WIDGET_BLUR_OFF =
            "fct_oldchip_disable_lockscreen_widget_blur";
    /** 旧芯片专场第五项：关闭负一屏（速览）动态背景，改用预渲染的压暗模糊壁纸静态底。 */
    public static final String K_OLDCHIP_ASSISTANT_SCREEN_BLUR_OFF =
            "fct_oldchip_disable_assistant_blur";
    /** 旧芯片专场第六项：关闭系统桌面上滑应用抽屉的动态壁纸模糊，改用静态压暗高斯壁纸。 */
    public static final String K_OLDCHIP_APP_DRAWER_BLUR_OFF =
            "fct_oldchip_disable_app_drawer_blur";
    /** 旧芯片专场第七项：关闭 ColorOS OSIE 视频增强，解除其在视频应用内主动请求的60Hz限帧。 */
    public static final String K_OLDCHIP_VIDEO_REFRESH_BYPASS =
            "fct_oldchip_bypass_video_refresh_limit";
    /** ColorOS OSIE 动态插帧（MEMC）开关；原厂默认1。 */
    public static final String K_COLOROS_OSIE_MOTION_FLUENCY_SWITCH = "osie_motion_fluency_switch";
    /** ColorOS OSIE 视频显示增强（内核日志中对应 SDR2HDR）；原厂默认1。 */
    public static final String K_COLOROS_OSIE_VIDEO_DISPLAY_SWITCH = "osie_video_display_switch";

    public static final int DEF_OPACITY = 100;
    public static final int DEF_BLUR = 100;
    public static final int DEF_CARD_BG = 100;
    public static final int DEF_CAMERA_PALETTE = 0;
    /** 0 = 跟随原厂配色（灰色混色 + 黑色 scrim），不做任何改色 */
    public static final int DEF_COLOR = 0;

    private Const() {
    }
}
