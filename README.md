# COUI Plugin Tuner（ColorOS / OPPO LSPosed 调谐器）

为 PUI Themed 与 ColorOS 系统界面提供辅助美化，也可以只开启其中某一项独立使用。
本项目不是通用 Android 工具：Hook 依赖 ColorOS/OPPO 的系统类、私有字段与混淆名，**仅应在明确支持的目标系统版本上使用**，并先备份与准备救砖方式。

当前工程版本：`51.86`（`versionCode 676`）。源码包文件名中的 `51.86` 不是构建元数据里的版本号。

**版本规则：每次改动都必须把 `versionName` 增加 `0.1`（例如 42.3 → 42.4 → 42.5），同时 `versionCode` 加 1，并同步更新两份 Xposed `module.prop`。版本号本身及分发文件名都不带描述后缀：APK 统一命名为 `COUI-SystemUI-Plugin-Tuner-<version>.apk`（如 `COUI-SystemUI-Plugin-Tuner-42.3.apk`），不得用旧版本号重新打包覆盖。**

**测试约定：安装更新后的模块 APK 后，测试功能无需重启手机；直接强制停止对应作用域内的应用（如 `adb shell am force-stop com.android.systemui`、`com.android.launcher`、`com.coloros.assistantscreen`、对应插件包）后重新打开该应用即可重新加载模块并验证。只有功能本身明确要求重启重建系统材质时才重启相应进程/手机。**

## 功能

| 页面 | 功能 |
|---|---|
| 系统界面 → 流体云 | 透明样式、卡片底色等 |
| 系统界面 → 全面屏手势 | 返回胶囊外观、尺寸、背景模糊、侧滑/侧边栏手势 |
| 系统界面 → 控制中心 | 磁贴布局、缩放、分页、展开级联 |
| 相机 | 实况照片录制时长、相机内刻度面板；**相机实验功能 → 大师模式调色盘入口**（默认关闭） |
| 相册 | 导出实况照片时长 |
| 系统桌面 | 全景虚拟屏、多分屏/浮窗数量、密度保持 |
| 振动 | 触摸/通知/铃声强度、触摸与最近任务堆叠滑动振动 |
| 系统软件精简 → 软件商店 | “我的”“应用更新”“下载管理”三处推荐区独立隐藏并阻断对应推荐/广告联网；可选解除国家/地区切换限制 |
| 杂项/设置 | DPI、导航模式、重启/重新优化、在线更新、多语言等 |

主 APK 包名 `com.panl.hook.plugin.tuner`，Xposed 入口是 `com.panl.hook.plugin.tuner.MainHook`。LSPosed 推荐作用域（`res/values/arrays.xml` 的 `xposed_scope`）：系统界面 `com.android.systemui`、系统界面插件 `com.oplus.systemui.plugins`、相机 `com.oplus.camera`、相册 `com.coloros.gallery3d`、系统框架 `android`、多窗口 `com.oplus.pscanvas`、系统桌面 `com.android.launcher`、速览/负一屏 `com.coloros.assistantscreen`、软件商店 `com.heytap.market`；按实际需要勾选。

### 系统软件精简 → 软件商店

打开 **功能 → 系统软件精简 → 软件商店**，有五个互不影响的独立开关，均**首次默认关闭**，只有手动点击后才写入；保存成功后模块会通过 root 强制停止软件商店以清掉旧连接，重新打开即按新状态生效。

| 开关 | 作用 | 设置键 |
|---|---|---|
| 隐藏“在这里，继续探索” | “我的”页底部应用推荐区 | `fct_market_hide_explore` |
| 隐藏“新的应用，新的心情” | “应用更新”页底部推荐应用与广告 | `fct_market_hide_update_recommend` |
| 隐藏“下载更多美好” | “下载管理”页应用推荐与广告 | `fct_market_hide_download_recommend` |
| 隐藏“精品随心选” | 首页精选频道的“精品随心选”标题及整段应用推荐，保留后续首页栏目 | `fct_market_hide_home_picks` |
| 允许自由切换国家/地区 | 解除“到达当地后才可切换”的限制，可选择并实际切换到其它服务国家/地区 | `fct_market_allow_region` |

- 界面通过原生列表项的 `OnPreDraw` 在首帧提交前同步隐藏整段连续卡片，首次变化取消该帧并重排；只隐藏目标推荐区，保留顶部服务入口、更新列表/全部更新按钮、已安装列表和下载任务等原生视图。
- 四个隐藏开关中任意一个开启时，同时拦截观测到的广告/跟踪域名（包括 `ads.heytapmobi.com`、`ads.oppomobile.com`、`aiclk.com`、`bohaiadx.com`、`gdt.qq.com`、`yybaddsp.3g.qq.com`、百度联盟与 UC 跟踪、`adanxing.com`、`byteurl.cn` 等）及其子域。覆盖主应用 OkHttp、NearMe OkHttp，以及 OPPO 广告 SDK 实际使用的系统 `HttpURLConnection`；后者在实际 `Socket.connect` 前跳过建连。此过滤随开关实时门控，作用于软件商店进程，不改系统 hosts、iptables 或其它应用。国家/地区开关不参与广告过滤门控。
- 推荐内容本身通过商店核心 API 下发，因此还按开关分别阻断专用请求：“我的”开关阻断 `.../card/store/v4/user/related/display`；“应用更新”开关阻断 `.../card/store/v4/recommend/hot` 的 `type=2`；“下载管理”开关阻断同接口 `type=1` 与 `.../card/store/v1/installed/ad`；“精品随心选”开关阻断首屏 `.../card/store/v5/floor`（实测首屏仅对应前段“精品随心选”的 10 个应用，后续分页为 `.../card/store/v4/home/compress`）。正常更新检查、详情/搜索、图片与下载任务等核心请求放行；实测全开后搜索仍正常联网返回结果。
- 实现依赖实测的软件商店 **26.13.2_CN** 混淆类/方法与接口路径（并保留 26.10 的备份映射）；软件商店升级后若混淆名或下发接口变化，需要重新核对映射。关闭全部开关后不再拦截推荐接口、广告和跟踪网络。
- **首页“精品随心选”**：首页是混合卡片的分页流，首段标题带在第一张普通应用卡上，随后连续普通应用卡直至第一条运营卡（“为你精选”等）。开启后在 `OnPreDraw` 按适配器位置学习并记住首段范围，隐藏该段所有子项，并将隐藏项临时折叠为 0 高和 0 上下边距，滚出屏幕后的回收项仍按范围处理；随后主动触发商店原生加载更多并把列表定位回顶部，使后续首页卡片直接补上且底部按钮仍为“首页”。实测接口拦截首屏后自动请求 `.../home/compress?size=10&start=0&times=1` 及后续分页，页面从“为你精选/本周热门app”等卡片开始，上下滚动不出现“精品随心选”；关闭开关后首屏原样恢复。此段识别依赖 26.13.2_CN 首页卡片结构。
- **允许自由切换国家/地区**只在 `fct_market_allow_region=1` 时生效。第一层 Hook `com.heytap.mspsdk.regionv3.impl.g` 的目标地区资格检查：原逻辑只有“账号/SIM/LBS/IP/系统地区”推导出的推荐列表包含目标才成功，现在开启时直接返回内存中的允许结果；第二层 Hook `com.heytap.market.overseastravel.RegionRiskRepo` 的风险结果解析，开启时若风险控制未返回允许则改为允许。不伪造账号、SIM、定位或运营商数据，也不改商店服务器；协议确认、地区落盘、海外内容/服务切换及软件商店自动重启仍由原流程完成。实机已验证开启后可切到阿尔及利亚、自动重启并加载海外商店，冷启动后设置页仍显示“阿尔及利亚”；关闭后再次选择阿尔及利亚会恢复原“请到达当地后再尝试”限制。该开关依赖 26.13.2_CN 的 MSP SDK/商店内部类，切换服务地区会改变商店可见内容与联网服务。

### 系统界面 → 控制中心 → 通知中心大时钟

本功能是模块自己实现的通知中心版式，不依赖其它 LSP 插件：在通知面板内部叠加独立大号时间层并同步 `qs_footer_clock` 的分钟文本。**51.61** 起，大号数字直接移植 ColorOS 桌面“时钟插件”的原厂字体、逐位版式与 AGSL 液态玻璃材质（详见下文）；原生时间只隐藏，不再缩放或换字体，从而避开 ColorOS 时钟动画对缩放的覆盖和虚影。日期居中移到时钟上方，运营商/状态图标行自 **51.60** 起固定到页面顶部、位于日期上方，通知栈通过 ConstraintLayout 高度与顶部边距让到首张卡片约 y=1210，底部仍止于原来的 y=2604。

**闪烁修复（51.17）**：ColorOS 原生持续动画头部 `OplusQuickStatusBarHeader.translationY` 与通知栈 `NotificationStackScrollLayout.translationY`；若模块用定时器反复写这两个属性，画面会在自定义版式与原生位置之间交替。最终实现不再写这两个正在动画的属性：头部只平移它未被动画的父容器；通知栈只改自己的 `LayoutParams.height` 与 `topMargin`，保持 `translationY=0`；并用单一、不叠加的 250 ms Keeper 同步分钟文本与状态。锁屏时临时还原原生样式，解锁后自动重新应用；关闭开关即移除叠加层并还原时间可见性、日期平移、头部父容器平移和通知栈布局参数。

**进入/退出动画（51.20）**：通知中心收起时 ColorOS 仍会逐帧驱动被隐藏的原生 `qs_footer_clock`：其 `scaleX/scaleY` 在展开过程由 1 弹到 2.8，`translationX/Y` 同时从 `(7,-87)` 回到 `(0,0)`；祖先 `simple_qs_container`、`simple_qs_footer` 还分别带 `-127→0` 滑入与展开弹簧回弹。模块用 `ViewTreeObserver.OnPreDrawListener` 在每帧绘制前读取这些原生公开属性，将原生 scale 除以展开基准 2.8 映射为独立大时钟的相对缩放，以进度 `(2.8×scale−1)/1.8` 映射为淡入/淡出，并叠加同一路径上祖先的平移量。这样下滑进入时会从小号半透明状态放大、下移、回弹到居中大时钟；上滑退出时随通知面板缩小、上移并淡出。日期也按同一原生进度在原始紧凑位置与居中位置之间插值，避免收起时被 Keeper 拉回居中。该方案不新增定时动画、不修改 ColorOS 的原生素材，也不影响 51.17 的静态稳定布局。

**手势展开头部修复（51.22）**：通知中心和控制中心各自持有一套相同资源 id 的 `qs_clock_container`。手势打开通知中心时，`root.findViewById` 可能先命中隐藏的控制中心副本，导致运营商/状态图标行没有随自定义版式下移而叠在大时钟上。最终改为在视图树中只选择当前 `isShown()` 的 `qs_clock_container`，移动其可见父容器 `header_container`；关闭后重新进入、锁屏解锁、开关往返都会切换到当前真正可见的头部。

**锁屏瞬间防闪（51.23–51.24）**：大时钟原本只在 250 ms Keeper 看到 `isKeyguardLocked` 后才移除，息屏/进入锁屏或解锁过渡期间可能短暂残留。现在使用三重同步闸门：① 注册 SystemUI 的 `ACTION_SCREEN_OFF` 广播，收到就在主线程立即还原并移除叠加层，不再等轮询；② 抑制状态可在 `ACTION_USER_PRESENT` 到达时解除，若某些解锁路径未发送该广播（如本机 ADB 解锁实测），Keeper/绘制闸门只有在 `PowerManager.isInteractive()==true` 且 `KeyguardManager.isKeyguardLocked()==false` 同时成立时才清除抑制并恢复大时钟，避免解锁后功能一直失效；`SCREEN_ON` 本身不会误放行；③ 每次测试大时钟绘制前再检查同一闸门，若正在息屏/锁屏则在同帧先强制 `alpha=0`。Keeper 轮询仅作兜底，因此不会在锁屏或解锁动画中闪现通知栏大时钟。

**时钟与通知卡片防叠加（51.25）**：实测 ColorOS 的 `simple_qs_footer` 展开弹簧会向下过冲约 375px 再回弹；原生页头适合这段回弹，但放大后的时钟/运营商行若跟着过冲，会短暂压到下方已经出现的通知卡片（截图中的“21:41”叠在第一条通知和运营商标识上即为此阶段）。51.25 仍镜像源时钟的放大淡入、收起缩小淡出和容器滑入，但不把 `simple_qs_footer` 的向下过冲加到独立大时钟上；同时每帧用 `header_container` 的反向位移抵消父容器弹簧，使运营商/状态图标行始终停在时钟下沿之外；日期也抵消这段过冲，并且只在弹簧稳定后重新量取居中目标。这样进入/退出动画保留，稳定后时间占据顶部独立区域，首张通知仍从约 y=1210 开始，不再出现时钟压住通知卡片或运营商标识的中间帧。

**控制中心状态隔离与双向过渡（51.26–51.42）**：控制中心与通知中心位于同一个 `OplusPanelViewPager`，并各自拥有一套相同 id 的头部/原生时钟。之前给通知页 `header_container` 加的 +720px 让位会在进入控制中心后残留，使“无网络覆盖”和状态图标压到蓝牙、媒体等磁贴标题上；同时改写头部时若在切页动画中重新量取，会把动画中的 `translationY` 误存为基准。最终实现：① `PanelSession` 暴露控制中心根页 `OplusQSRootView` 的可见性、是否唯一前景子页、以及是否仍在遮蔽通知页；大时钟 Hook 在控制中心根页可见时不再执行 `syncLayoutShifts`，保留原基准；只有通知页子视图真正隐藏、只剩控制中心根页完全不透明且未横向滑出时才把时钟头部移回原生位置（`base=0`）。② 纵向通知页 → 控制中心时通知页自身在控制中心下方淡出，根页显现且通知页不再完全不透明后隐藏自定义大时钟/日期，避免残影留在控制中心上。③ 控制中心 → 通知页时根据逐帧的页面几何识别返回：纵向淡出看根页 `alpha<1`，横向右滑看根页 `translationX>0`；此时恢复大时钟透明度，让它随通知页自身的淡入或从左侧滑入完整过渡，不再延迟到切换结束才出现。④ 横向切页时通知页的 `NotificationPanelView` 仍完全不透明，只是在分页器里平移（`translationX` 由负值回到0或继续移出）；因此不能把任何可见控制中心根页都当成遮蔽。遮罩判定现要求通知页不再完全不透明：横向滑动期间大时钟保持可见并随通知页滑入/滑出。⑤ **日期与大时钟同步跟随页面（51.42）**：日期是独立定位层，不像大时钟那样天然位于通知页里；横向切页时它保持可见，并由 `ControlCentreModule.notificationPageTranslationX()` 取得通知页实时的 `translationX`，叠加到日期居中后的水平位移上。这样日期与大时钟共用同一段页面位移：返回通知页时一起从左侧滑入，离开通知页时一起向左滑出，落地偏移归零后回到正常居中位置，不再固定悬在屏幕中央，也不会被额外位移或硬隐藏。纵向仍采用稳定的展开进度插值和 `targetTy`，不在控制中心或切页动画期间重测目标；仅在纵向进入控制中心、稳定控制中心或纵向淡出遮蔽阶段隐藏日期。稳定控制中心页状态行回到顶部、四张设备空间卡片保持显示。

**通知上提时的绘制层渐隐遮罩（51.58）**：51.43–51.52 逐行修改 `transitionAlpha`/`alpha` 的方案会出现闪烁；51.57 把通知列表整体下移 300px 又留下明显空档并影响上提手势，均已撤回。最终恢复原生列表位置与触摸布局（`LIST_DOWN_PX=737`，首张通知仍从约 y=1210 开始），改为只给 `NotificationStackScrollLayout` 设置一个固定的 GPU `RenderEffect`（AGSL `RuntimeShader`）：在列表自身局部坐标 y=380–470（宽 90px）之间按 `smoothstep` 把采样颜色乘上渐隐 alpha，y≥470 保持原始颜色，y≤380 完全透明。该遮罩锚定在列表顶部边界，随原生列表一起缩放/位移；通知上提或内部滚动进入顶部区域时由 GPU 统一柔和淡出，不能碰到大时钟可见底部（约 y=1026）或状态行底部（约 y=1111）。它不改任何通知行的 `alpha`、`transitionAlpha`、`translationY`，不写布局、不裁切、不消耗触摸事件，也没有逐帧属性写入或空档；原生顶部模糊渐变、通知动画、上提手势全部保留。关闭开关、锁屏或恢复原生布局时把列表的 `RenderEffect` 清回 null，并还原通知栈原有高度与 `topMargin`。

**隐藏通知页右上角设置圆钮（51.59）**：通知页右上角（本机约 x=1069–1188、y=140–259）的半透明圆形按钮是 ColorOS 原生的 `com.android.systemui:id/settings_button`，无障碍描述为“打开通知与控制中心”，位于 `simple_qs_footer` 内，并非悬浮球。大时钟功能启用时只把当前 `notification_panel` 内这个可见按钮设为 `GONE`，同时去掉点击、焦点与无障碍节点，不删除视图、不改 `simple_qs_footer` 或其它图标布局；每帧绘制前同步隐藏，避免展开时闪回。停用、锁屏立即还原或布局重建时恢复其原始可见性，不影响 `oplus_date`、状态图标行与大时钟。

**运营商/状态图标行移至顶部（51.60）**：原先 `INFO_DOWN_PX=720` 把 `header_container` 移到时钟下方，状态行视图占据 y≈1045–1136、可见笔画 y≈1068–1110，既挤压大时钟与首张通知之间的间距，也把视觉重心拉低。51.60 改为 `INFO_SHIFT_Y_PX=-257`：仍只平移同一 `header_container`，展开稳定时原生顶部约 y=325 的 `OplusQuickStatusBarHeader` 整行上移 977px 到 y≈68–159。实机可见的“无网络覆盖”（x≈88–289、y≈96–133）与蓝牙/耳机/Wi‑Fi/电量图标（x≈911–1179、y≈91–133）合计 y≈91–133：距屏幕顶边约 91px，距居中日期可见顶部（y≈221）约 88px，左右可见留白约 88/93px，形成接近对称的顶部状态栏。日期可见范围仍为 x≈511–778、y≈221–256，大时钟可见笔画仍为 y≈372–1027，首张通知正文仍从 y≈1262 开始，三者位置和尺寸均未改。该行原生宽 1104px，位于 x=84–1188，与时钟/通知卡片网格对齐；其可见内容在左右两端，中央 x=597–675、y=0–141 的摄像头挖孔区域没有绘制内容，不会被遮挡。保留 `syncHeaderMotion` 的反向位移补偿，展开弹簧和收起过程中也固定在顶部，不漂移、不压日期；控制中心前景仍恢复 `headerBaseY`，停用/还原时归零。仅改这一行的纵向位置，不改行内控件、触摸、大时钟渐隐遮罩、日期跟随或通知列表。

**通知栏时钟 1:1 复刻桌面时钟样式与材质（51.61 起）**：不再使用纯白文本或自制近似渐变，而是逆向原厂 `/system_ext/app/KeyguardPersonalityClocks/KeyguardPersonalityClocks.apk` 并按实机运行参数移植：

- **原版字形与版式**：桌面时钟实际使用 `assets/fonts/tunable/OPPOSans4.0.ttf`（18,880字节数字可变字体），由 `Typeface.Builder` 设置 `setWeight(600)`、`'wght' 600, 'opsz' 1010, 'HGHT' 381`、`textSize=310.75px`、`fontFeatureSettings="tnum"`。逐字测量确认可见字符为五个独立 `MyCustomizedTextView`，在 `clock_time_view_mount`（1052×900）内的字符框为227×660（冒号99×660），x=58/267/476/557/766、y=182，基线218px。51.61 以系统字体原样副本 `assets/fonts/oppo_sans_flex_digits.ttf` 与同尺寸同坐标重建，位置和笔画与原桌面时钟一致。
- **原版液态玻璃材质**：反编译确认 `GlassEffectBuilder` 在动画级别<3时构造了原厂 AGSL；RuntimeShader hook 抓到实际运行的96个 uniform（含 `u_HasColonMix=1`、`u_RefractMix=1`、`u_StateMix=1`、四组 `u_DigitBlendMode*=5`、`u_ColorMask*=(1,1,1,0)` 及缩放、辉光、折射、色散、内阴影、描边等）和 `formWallpaperTexture/toWallpaperTexture` 两张318×693纹理输入，`clock_time_view_mount` 上的 `RenderEffect` 非空。原版输入不是最终颜色：五个字符先用灰度 `#B3B3B3/#E6E6E6/#999999/#CCCCCC/#FFFFFF` 编码，由原厂着色器做折射、色散、3D边缘高光、描边与内阴影后再输出。模块 `assets/clock_glass/clock_liquid_glass.agsl` 保留原厂原文，`uniforms.txt` 保留实机抓到的96个参数；51.63 的 `clock_live_backdrop.agsl` 是以同一原厂着色器为底、把颜色输入改为实时 backdrop（51.79 起先在 GPU 中恢复被通知栏遮罩压暗的饱和度与明度）并把输出补成不透明覆盖层的派生版，字形、灰度分类、折射/边缘光和96个uniform仍参与计算；51.79 另把 `u_BlurClockTex` 从误用的锐利字形改为真正柔化的距离场，原厂的梯度折射、色散与方向性亮边才真正生效。
- **真正实时：直接消费 RenderThread 的当前场景（51.63）**：颜色既不是壁纸文件，也不是通知栏打开前定格的快照，更不是 CPU 定时截屏。Android 17 的 `View.setBackdropRenderEffect` 在 RenderThread 内把节点身后的实时合成画面作为 `u_LiveBackdrop` 输入，经 GPU Kawase 模糊半径32后送入原厂 AGSL，51.79 在其 GPU 采样入口做动态色域/锐度恢复后参与原有液态玻璃混合；颜色路径没有 `WallpaperManager`、没有壁纸纹理输入、没有 `ScreenCaptureInternal`/`IWindowManager.captureDisplay`、没有 `HandlerThread` 截图、没有 CPU 缩放/模糊/位图回传。51.79 的 CPU 柔化只处理字形覆盖率模板的 alpha（不含任何背景颜色），每帧玻璃颜色仍只消费 RenderThread 的实时 backdrop。通知栏展开、滑动或停留在任意前景（动态壁纸、视频、聊天、网页或动画）时，可见阶段每次绘制都会 `postInvalidateOnAnimation()` 预约下一呈现帧；后台颜色/运动每帧变化，玻璃的底色、折射和色散便在同一帧预算里跟着变。51.68 起重叠层平时只保留极小透明度的预热帧，不再持续预约；收起、控制中心独占页、锁屏、横屏或息屏时逐帧刷新立即停止，不空转。字形只在挂载、分钟跳变或纵向入场/退场的轻微缩放变化时由五个真实 TextView 录制为1052×900的灰度/覆盖率模板；51.79 随后从该模板的 alpha 生成 1/4 分辨率的柔化距离场，作为另一个 GPU 输入驱动折射、色散、描边与高光。锐利模板和柔化场都只是几何形状，不承载颜色。Android 17 的 backdrop 会在节点矩形内暴露未模糊的原始背景，因此着色器在字形外输出同一实时 backdrop 的模糊结果作为不透明填充，使整个区域与系统通知栏的原生压暗/模糊背景衔接；在字形内则用覆盖 alpha 将实时玻璃合成到该背景上。
- **原生日期保持锐利（51.66）**：实时 backdrop 的不透明模糊底图会覆盖整个1052×900节点矩形，曾把其上方的原生日期“12月26日 周六”也压成灰影。现在 `GlassClockView` 仅在启用实时玻璃时把自身裁切为局部 `y=120..900`（屏幕 `y=310..1090`），让屏幕 y≈215–265 的原生日期区域完全由系统按原样式清晰绘制，不重画、不改字、不添加模糊。玻璃数字实际可见笔画从屏幕 y≈386 开始，距离裁切上边界仍有约76px，字形、位置、颜色和逐帧取色均不损失。
- **51.68–51.72 纵向过渡：预热后像普通通知一样淡入淡出，仅约0.9↔1轻微缩放与56px上提**：下拉始终隐藏系统原生小号 `qs_footer_clock`，不会先出现小号白字。实测桌面原生大号玻璃钟与稳定叠层同尺寸、水平对齐、仅低56px。玻璃层挂在 SystemUI 根层并抬高Z；状态行/通知列表让位由原生进度/0.74驱动，日期归中独立平滑推进。**黑块约束**：ColorOS 首页/下拉最初约140ms内实时 backdrop 尚未建立，过早显示或让无效节点带可见 alpha 会露出覆盖约1052×900范围的灰黑矩形。最终先用不透明度0.002的预热帧隐藏；逐帧实测即使关闭通知栏后持续预热也不能消除首帧无效，所以没有保留常驻预热。**51.71 改为普通通知的呼出/退出语言**：预热窗口结束后实时 backdrop 已连续有效，`clockGrow`再按约220ms缓起并由当前原生展开进度封顶，`glassPresence=smoothStep(clockGrow)`驱动与普通通知一致的View alpha淡入；字形模板只从约0.9倍轻量放大到1，不再把大钟独立缩成小图标。位置仍从桌面的低56px平滑上提到稳定位，竖向节点缩放最多约2.2%的呼吸收缩，属于位置上的轻微跟随。收起时`clockGrow`直接随原生收起进度衰减：前景同步淡出、从1轻缩回约0.9并向下回落，通知卡片和时钟一起退场；完全收起后只保留0.002预热帧，让桌面原生大号玻璃钟接续。51.69/51.70曾分别因立即停显或缩成小图标而看起来直接跳出/消失，51.71不再使用这两种独立形体动画。
- **51.72 横向切页：透明字形快照随原生分页与松手弹簧移动**：ColorOS 分页有两层动画——拖动时 `OplusPanelViewPager` 平移整页，松手时立即把页面 `translationX` 归零，再由 COUI `HorizontalProgressiveAnimHelper` 对通知行等内容执行剩余位移的弹簧回弹。带实时 `RenderEffect`/backdrop 的 `GlassClockView` 直接横移超过约110px会在屏幕左缘冻结，包装层、offset、scrollTo以及直接改父节点等方式都不能可靠跨屏。51.72 在竖屏通知稳定时用 `PixelCopy` 读取窗口 Surface 中已由 RenderThread 合成出的真实玻璃画面，再按当前字形覆盖模板把字形外像素清成透明，缓存为1052×900透明字形位图。横向手势开始时隐藏实时玻璃层，用普通 `ImageView` 承载透明字形并挂入原生 `notification_panel`：它先继承分页器的整页平移，同时只读原生 `HorizontalProgressiveAnimHelper` 当前施加在可见 `ExpandableNotificationRow` 上的第二层位移并同步，因此跟手拖动与松手后的惯性/弹簧回弹都与通知内容使用同一组原生值，不修改原生参与者、曲线或时长。快照不再按 `panelDx` 单独赋值，也不会出现矩形底块；屏幕边缘与控制中心页按原生层级自然裁切、遮挡。交接由原生动画 `isRunning` 决定（状态不可读时才用500ms定时兜底），落稳后隐藏并回收透明快照、恢复实时玻璃层；纵向收起则立即退出快照，沿用原有通知淡出与回落。
- **51.74 快速往返横滑：复用最近快照，禁止无快照时实时层滞留**：51.72/51.73在每次横向落稳、交还实时层时会立即回收透明字形快照。用户录屏复现“控制中心→通知中心快速右滑→立即左滑回控制中心”时，上一次的快照刚被回收，新快照还没抓取完成（录屏或窗口换绑时窗口 Surface 也可能瞬时不可用），下一次横滑没有快照可用；实时 `GlassClockView` 在 SystemUI 根层按未平移的原位显示，就以大钟叠在磁贴上的形式残留。51.74 在落稳交还实时层后把最近快照保留2秒（`SNAPSHOT_REUSE_MS`），紧接着的往返手势直接零等待复用；停留超过2秒或分钟文本变化时在后台重新抓取，新图成功前仍保留旧图，成功后替换并回收旧位图。若首次快照确实还没准备好，横向阶段会保持锁存并完全隐藏根层实时玻璃（仅保留0.002预热 alpha），让原生页面照常收尾，抓取成功后由页内透明快照接管；纵向收起仍完整回收缓存，原通知淡出、轻缩与回落不变。实机在51.73上以控制中心内“右滑回通知页后约0.12秒立即左滑回控制中心”稳定复现并在日志捕获窗口Surface瞬时失败；修复候选以同样手势录制195个原始帧，通知中心大钟正常滑入滑出，回到控制中心后从第一帧起无任何时钟残留，停留刷新后再快速往返仍保持干净。
- **51.75 首次返回通知页：重建实时 backdrop，及时交还清晰大时钟**：从桌面直接展开控制中心、SystemUI 刚启动尚无横向快照时，首次右滑回通知页会长时间只剩壁纸里的淡影。51.74 的无快照兜底同时等待滞后的 `isControlCenterVisible()` 与 `nativeRunning`；原生分页几何早已落稳后，后者仍为通知行内容弹簧保持 true 近一秒，实时层被迫继续隐藏。更关键的是，重新露出时只恢复 View alpha 和 invalidate，RenderThread 仍可能沿用被控制中心遮挡前留下的淡态输出；随后抓取的 PixelCopy 又把这份过渡帧写入透明字形快照，淡影便一直保留到下一分钟触发字形重建/快照刷新。51.75 在实时层从控制中心或透明快照遮挡中恢复时调用 `GlassClockView.refreshLiveBackdrop()` 重新绑定一份当前 backdrop 的 RenderEffect，使其立即按完整背景着色，不再等待下一次分钟切换；无快照返程改以实际分页位移、控制中心根页 `getGlobalVisibleRect` 是否仍占屏幕判断，控制中心未完全滑出时绝不露出实时层，完全离屏后再等120ms让系统先呈现完整通知页。实时层鲜亮后仍按原去抖48ms后台抓取横向快照；带缓存后的快速往返继续由页内快照跟随和自然裁切，纵向淡入淡出、轻缩与回落路径不变。实机在带计时的51.74上连续三次从桌面直入控制中心再首次右滑均在日志捕获到淡态快照；最终 51.75 安装包以逐帧录屏验证：慢速完整首次返回195帧中，控制中心滑出阶段不叠字，通知页完整呈现后约0.1秒内大时钟恢复鲜亮，停留后截图与正常通知页一致；缓存后“控制中心↔通知页”快速往返176帧中大钟清晰随页平移、自然裁切，回控制中心截图无残留；全新无快照快速往返171帧中亦正常恢复，回到控制中心后无时钟残留；最终包同时核对从桌面纵向展开通知页时大时钟清晰鲜亮、上滑收起后正常回到桌面，插件日志无异常。
- **51.76 横竖屏旋转：设备空间原生卡片立即重贴合**：用户旋转手机时，控制中心第二行的三张原生设备卡会短暂错位：竖屏转横屏时第三张被右侧边界截去一部分；再转回竖屏后，三张卡仍保持横屏的较小尺寸并挤在左侧，与右侧振动磁贴之间留下明显空档。根因是 `DeviceSpaceSource.alignNativeRow()` 只用400ms看门狗做方向适配，且切换方向时还会清空标准单元缓存，必须重新观察到连续一致的host宽度才落位；期间外层 `TileView` 已按新方向改变宽度，但卡片仍保留旧方向的 `scaleX/scaleY/translationX`。竖屏 unit=216px、步长258px 的变换放进横屏621px外框时，第三张卡右缘达732px而被裁切；反向横屏 unit=179px、步长221px 放进竖屏732px外框时，三张卡仅占621px并全部靠左。51.76 为原生宿主登记 `OnLayoutChangeListener`，外框尺寸实际变化时立即清除旧签名并按当前host宽度与实际列数反推标准单元、同步完成 `alignNativeRow()`；列数调整时用200ms的host布局等待窗避免看门狗在父布局完成前误用旧宽度，原400ms看门狗继续负责插件重建、零宽卡修复和卡数变化。最终51.76安装包在逻辑尺寸1272×2772↔2772×1272间切换（触发同一Configuration方向重排）并逐帧验证：转横屏录屏135帧，中间尺寸布局仍处于TileGrid隐藏期，日志最终落位为`host=621 span=1x3 cell=179`、目标起点0/221/442，解禁后的首个完整磁贴帧已是三张设备卡、振动与其后磁贴全部对齐的横屏8列布局；转回竖屏录屏109帧，日志最终落位为`host=732 span=1x3 cell=216`、目标起点0/258/516，隐藏期后的首个可见帧三张卡已恢复标准尺寸并均匀占满前三列，不再缩小、靠左或与振动之间留下空档。最终包同时回归通知中心大时钟鲜亮正常、横滑到控制中心再返回后大时钟与玻璃效果正常，无异常日志。
- **51.77 首次返回后立即拖动：提前生成横向快照，不再让大时钟消失露出桌面图标**：用户连续做“从控制中心右滑回通知页，再很快从通知页向左半程拖动并松手回弹”时，第二次拖动起大时钟会突然消失，原玻璃字形位置只剩背景里的天气卡片和应用图标；桌面背景本身没有错位，是横向阶段缺少可跟随的透明快照，只能隐藏实时层等待。51.75/51.76 在控制中心根页实际离屏后恢复实时大钟，但快照抓取仍以 `!isControlCenterVisible()` 为前提。该标志来自原生 `tilePanel.isShown()`，控制中心根页 translate 出屏后仍会滞后到分页完全收尾才归零；若用户在首次返回后约半秒内再次拖动，抓图窗口就被错过，而部分回弹又会重置稳定计时，连续快速尝试期间始终没有快照。51.77 沿用51.76已实现的真实屏幕占位判断，只要控制中心根页 `isControlCenterOnScreen()` 已为 false、通知页 `panelDx` 归零且实时层恢复稳定，就开始原有48ms去抖并后台读取窗口快照，不再等待内部选中/可见状态清理。带计时诊断在开启系统自带屏幕录制的首次返回中记录：11:21:06.158开始横滑，06.745分页归零，06.849实时层重建完成，06.894即发起抓图，06.912 `PixelCopy result=0` 成功，此时滞后的 `ccVis` 仍为true；随后两次相隔约1.4秒的快速半程拖动都不再进入“无快照隐藏”分支，调试录屏298帧中透明玻璃大钟持续随通知页平移并平滑回弹。最终51.77安装包在同一系统屏幕录制开启状态下复核一次首次返回与三次连续快速半程拖动，逐帧分析836帧：实时层恢复后的全部后续帧及三个拖动/回弹区间，大时钟均清晰跟随通知页，顶部字形高亮像素统计稳定保持约1000，没有再出现只剩桌面天气卡片/应用图标而缺少玻璃大钟的暗帧，返回静止后玻璃效果正常，插件无异常日志。
- **51.78 恢复大时钟材质：等待实时玻璃稳定着色后再保存快照**：51.77提前抓图解决了快速拖动时大时钟消失的问题，但首次返回时在实时层重建后仅约63ms就调用PixelCopy，抓到的还是新RenderEffect刚开始呈现的过渡材质：字形偏亮、浑浊、通透折射不足。该帧被`applyGlyphAlpha`固化并缓存为后续横向拖动的透明字形，用户看到的就是大时钟材质丢失。51.78在`Saved`记录每次实时层从隐藏/快照遮挡恢复的时刻`liveResumedAt`，`snapshotStable`增加`LIVE_MATERIAL_SETTLE_MS=220ms`门槛，让新backdrop连续完成多帧着色后再进入原有48ms去抖与抓图；列数/位置判断、51.77的`!isControlCenterOnScreen()`提前窗口及51.74的缓存复用均保留。带计时诊断实测首次返回：14:32:15.013实时层恢复重建，15.236材质稳定窗结束（age=223ms），15.284发起抓图（age=271ms），15.298返回`result=0`（age=285ms），仍早于首次快速再次拖动的起点；候选录屏中拖动时的快照与拖动前静止实时大钟并排对照，均已呈现相同的蓝绿通透折射、边缘高光与背景透色，不再出现51.77那种提前固化的大块偏亮浅色字形。最终51.78安装包复验：首次从控制中心返回后在首个可拖动窗口立即做半程拖动，高帧率录屏397帧中，拖动前静止实时大钟与拖动中透明快照并排核对均为同样的蓝绿通透渐变、亮边与背景透色，字形保持清晰跟随并平滑回弹；返回静止后实时材质正常，插件无异常日志。
- **51.79 大时钟动态取色与边缘折射对齐桌面插件**：用户反馈此前通知页版本相比桌面原生插件偏灰、平板、缺少字形边缘折射。颜色仍**只来自当前 RenderThread 的 `u_LiveBackdrop`**：通知栏的系统遮罩会把实时 backdrop 压暗，51.79 在 `clock_live_backdrop.agsl` 的 GPU 采样入口对当前画面做饱和度恢复（2.08）、gamma（0.78）与增益（1.12），不读取 `WallpaperManager`、不绑定任何壁纸纹理、不保存或截取背景颜色；桌面青绿背景仍显示为青绿→亮白渐变，切到浅色设置页后同一玻璃层实时变为明亮白色，证明颜色来自当下前景而非固定壁纸。折射根因是原厂 `Blur(10,10)` 的字形输入 `u_BlurClockTex` 此前被误绑成与 `u_ClockTex` 相同的锐利覆盖率，原厂 `sampleSDF` 逐像素梯度只在抗锯齿边沿有一像素宽，折射、色散、描边和方向性高光几乎无法显现；51.79 从同一灰度字形模板的 alpha 在 1/4 分辨率做 alpha-only 三重方框模糊（半径2，等效全分辨率 σ≈9.8px）生成真正的柔化 SDF，再用局部矩阵放大并真正启用 `BitmapShader.setFilterMode(FILTER_MODE_LINEAR)` 送入 `u_BlurClockTex`，`u_ClockTex` 仍保持锐利，96 个原厂 uniform 与颜色/混合/发光/描边计算全部保留。该字形处理只生成几何距离场，不参与取色。实机 PLG110 同背景对照：桌面原生与通知页动态候选均为青绿→亮白通透渐变，弯角、竖笔两侧和底边出现亮轮廓及内部明暗色散；首字符竖笔 y≈900 的横向 R 剖面桌面为 126→117→132、候选为 127→110→126，均呈两侧亮、中间暗的玻璃边缘而不再是平坦单色。性能上柔化只处理 1/4 分辨率的 alpha 场，只在字形内容或入场缩放变化时重建、不处理背景：最终 51.79 安装包实测入场期间重建多为约 4–9ms（最短 4ms、首帧约 11ms），分钟切换约 14ms。最终 51.79 安装包回归“控制中心返回后立即再次拖动”：288 帧高帧率录屏中实时大钟正常恢复并逐步收敛到最终材质，随后横滑帧内的透明快照字形与拖动前稳定实时大钟按位移对齐后 RGB 通道均值最大差≤0.85/255、逐像素 MAE≈2.6–2.8/255（含录屏压缩），没有消失、偏白或材质丢失，插件无异常日志；51.75 的实时重建、51.77 的提前抓图窗口和 51.78 的 220ms 材质稳定等待全部保留。
- **51.80 左右横滑时大时钟持续动态取色**：51.79 的纵向实时玻璃已正常，但横滑路径为绕开移动带 `RenderEffect` 节点在屏幕边缘冻结的问题，切换成了稳定态预先用 `PixelCopy` 抓取的透明字形位图——形状虽跟随通知页与原生弹簧移动，RGB 却固定为拖动前那一帧，用户反馈“左右滑动时候不是动态取色”。51.80 正常路径不再显示这份静态取色位图，而是把同一个实时 `GlassClockView` 贯穿横滑：读取原生两层位移 `notificationPageTranslationX + notificationContentTranslationX` 作为总位移 `dx`，先将节点自身平移量限制在屏内余量 `±(屏幕宽 - 1052)/2`（PLG110 为 ±110px），其余位移 `dx - nodeTx` 写入派生 AGSL 的 `u_LiveHorizontalOffset`，在 `main` 中反向移动字形采样坐标；`sampleFromWallpaper`、折射/色散采样与 `liveBackdropFill` 通过 `liveSceneCoord` 加回同一偏移，因此每个显示帧都从字形当前所在的真实屏幕位置读取 RenderThread backdrop 并经过 51.79 的 GPU 透明材质校正，不存在把冻结位图换色或使用壁纸颜色。实测 `RuntimeShader.setFloatUniform` 后已绑定的 RenderEffect 不会主动采用新坐标，所以残余位移变化超过 0.5px 时重新创建并绑定实时效果，下一呈现帧即按新位置着色；原厂 96 个 uniform、锐利/柔化 SDF、边缘折射与色散公式均未改动。由于 `setBackdropRenderEffect` 在 shader alpha=0 的区域会露出未模糊原始背景，横滑时用 `setClipBounds` 将不透明背景填充收紧到字形实际占据的矩形（设计坐标 x=24..1028、y=120..900，随残余位移平移），节点平移已限制在屏内，因此仍保持约 134px 的相邻页安全间隔，不会用整块背景遮住正在进入的控制中心磁贴；落稳后节点平移、shader 偏移和裁剪矩形全部恢复，分钟文本若在横滑中跳变则延迟到落稳重建掩码。原 `PixelCopy` 快照、51.75 返回重建、51.77 提前抓图与 51.78 的 220ms 稳定窗仅保留为旧系统/实时能力不可用时的兼容回退。受控红/绿/蓝三段满屏背景实测：静止通知页时钟左侧笔画呈红橙、中间呈绿、右侧呈蓝；向左慢拖约 233px 时原本位于蓝色右区的右侧数字移动到绿/红区后实时变为绿色与橙红色，右侧控制中心磁贴同时正常露出；反向从控制中心右滑回通知页时红色左区的局部字形也随位置逐步恢复红→绿→蓝，回弹与原生页面同步且没有残留。最终 51.80 安装包在真实桌面壁纸与受控三色背景上复验左右往返、半程回弹与快速返回后立即再拖动，原纵向动态取色、透明玻璃折射及布局保持正常，无异常日志。
- **51.81 点击通知中心大时钟打开系统时钟**：控制中心设置页的“通知中心大时钟”下方新增独立开关，标题为“点击大时钟打开时钟应用”，初始描述为“点击通知中心的大时钟可以进去系统时钟app”，51.83 精简为“点击即可进入系统时钟”，默认关闭，仅在总开关开启时可操作。设置键为 `fct_cc_large_clock_open_clock`（Global，0/1），更新时同时监听它与 `fct_cc_large_clock`，通过 `ContentObserver` 即时生效，无需重启 SystemUI。实现上不把实时玻璃根层改成可点击控件（否则会抢走系统触摸），而是在原生 `notification_panel` 内、与横向兼容快照相同的区域添加一个透明点击目标（屏幕约 x=110..1162、y=190..1090，位于原生页面视图树内），仅在开关开启且实时玻璃已完整显示时 VISIBLE；收起、锁屏、控制中心独占、停用或重建时立即 GONE/移除，不留下透明热区。原地点击由 `launchSystemClock` 先通过 `StatusBarManager.collapsePanels()` 收起面板，再从 `com.coloros.alarmclock`、`com.oplus.alarmclock`、`com.coloros.deskclock`、`com.android.deskclock`、`com.google.android.deskclock` 中取首个可启动的 Launcher Intent，以 `NEW_TASK|CLEAR_TOP|RESET_TASK_IF_NEEDED` 打开系统时钟；本机实际解析并启动 `com.coloros.alarmclock/com.oplus.alarmclock.AlarmClock`。透明目标用 `OnTouchListener` 按系统 touch slop 区分点击与拖动：超过 slop 即取消 pressed 并在 UP 抑制 `performClick`，明显向上的位移且纵向为主时主动调用原生收起，因此从钟面向上滑仍会关闭通知页，不会误开时钟；底部等原有区域的左右分页仍由系统按原逻辑处理。实机验证：实际点击设置页新开关写入1；开启时点击时钟中央（636,700）与右侧（1000,820）均打开系统时钟且日志记录启动组件；切到0后同一位置点击保持在通知页；通知页打开时热切换1无需重启即可点击打开；从钟面向上滑回到桌面启动器且无启动时钟；从底边横滑仍正常进入控制中心且无启动时钟；在钟面内横拖不会误开或错误收起面板。停用后无点击热区，原有纵向/横向动态材质、边缘折射与布局不受影响。
- **51.82 修复相册 17.40.4 的实况照片导出时长**：用户反馈“导出实况秒数”在 `相册_17.40.4.apk`（versionName 17.40.4、versionCode 17040004）失效。对用户提供的 APK 反编译确认：旧混淆名仍在但已改作其他用途，旧 `com.oplus.aiunit.vision.eeh#b()`、`bjk#b()` 均抛 `NoSuchMethodError`，旧配置类 `fxb/r7e` 也不再提供对应方法；51.81 在 17.40.4 上仅有 `OliveSaveSpec.b()` 一个 Hook 成功，时长与配置读取均未装上。17.40.4 把上限与区间计算重构到 `com.oplus.aiunit.vision.x7l`：`b()` 仍是硬上限（原厂由 `OliveSaveSpec.b()` 决定 6000/3000ms，`a/c/d/e` 围绕它归一化预览与导出时长），配置读取器改为 `com.oplus.aiunit.vision.moe`，`d(String,int)` 返回整型配置、`c(int,String,boolean)` 返回布尔开关；`moe.c(4,"feature_is_support_olive_export_dynamic_duration",false)` 是新的动态时长配置入口，`moe.d("video_editor_olive_save_max_duration",0)` 是新的秒数配置入口。`GalleryHooks` 现将 `x7l` 加入时长候选（把 `x7l.b()` 替换为模块配置的 `galleryTargetMs()`，继续保留旧版 `eeh/bjk` 回退），并把 `moe` 加入配置读取候选（同时替换 `moe.d` 的 `video_editor_olive_save_max_duration` 返回值和 `moe.c` 的 Olive 动态时长开关，继续保留旧版 `fxb/r7e` 回退）。实机验证：安装前基线日志为 `gallery: 1 hook(s) installed` 且旧类均 miss；修复后为 `duration class = com.oplus.aiunit.vision.x7l`、`config class = com.oplus.aiunit.vision.moe`、`gallery: 4 hook(s) installed, target=60s`。在相册 17.40.4 中对 20 秒测试视频打开“编辑 → 720p → 实况”，导出面板显示“支持导出60s以内”；点击保存进入实况导出时探针记录 `com.oplus.aiunit.vision.x7l.b() original=6000 -> 60000`，实际生成的实况 JPEG 内嵌视频由 `mvhd` 解得时长 **20.063 秒**（timescale 1000、duration 20063），成功突破原厂 6 秒硬上限并完整导出 20 秒素材。测试用视频与导出文件已从设备删除；相机侧 Hook 未改动。
- **51.86 让“重新优化作用域”覆盖全部推荐应用**：推荐作用域已从早先的4个进程扩展到12个应用，但设置页的重新优化仍硬编码 `android + systemui/pscanvas/launcher/assistantscreen` 共5个编译目标和4个重启目标，确认弹窗也只列旧4项。51.86 删除独立硬编码清单，直接以 `arrays.xml` 的 `xposed_scope` 为唯一数据源，并让确认弹窗名单、编译进度名称、重启进度名称共用 `scopeAppLabel()` 映射。现在依次重新编译全部12个作用域应用（系统框架、系统界面、SystemUIPlugin、相机、相册、多窗口、系统桌面、速览/负一屏、息屏、壁纸、壁纸与个性化、软件商店），再强制停止并重启其中除系统框架 `android` 外的11个应用进程；系统框架只安全编译，不杀 `system_server`。`restartSystemUi()` 辅助流程也同步使用同一份完整清单。确认弹窗改为动态列出全部目标并说明仅系统框架不直接重启。实机执行旧流程时进度固定为 `x/5`；51.86 实机确认弹窗显示上述全部12项，点击继续后实际观测到进度 `正在编译 系统界面（2/12）`、相机（4/12）、相册（5/12）、系统桌面（7/12）、速览/负一屏（8/12）、壁纸（10/12）、软件商店（12/12），随后进入重启收尾。运行前系统界面、多窗口、桌面等已是 `speed`、SystemUIPlugin 为 `verify`、相机/相册/息屏/壁纸/壁纸与个性化/软件商店为 `speed-profile`；运行后 `dumpsys package dexopt` 中11个普通应用均变为 `status=speed reason=cmdline`，原本运行的 SystemUI、桌面、速览、相机进程 PID 更新，相册与软件商店进程被停止，系统框架对应的 `cmd package compile` 完成后流程正常进入第2项。该功能会按设计强制重启多个系统应用并可能短暂黑屏/锁屏，操作结束仍按提示重启手机以获得完全稳定的系统框架状态；测试完成后已重启设备，51.86保持安装。
- **51.85 修复控制中心设备空间卡片重复叠绘**：用户反馈可调整磁贴的控制中心里，设备空间的圆形设备卡缩成多枚大小不一的图标挤在一起。实机无障碍树确认同一个“设备空间”宿主内有两套 `COUIRecyclerView`：一套已被模块对齐为216px四列，另一套仍按原厂约186/217px宽度绘制，两套电量环与图标叠在一起。根因是设备空间原生插件每次 `onCreateView` 都会向传入宿主追加新的面板根布局，而旧 `_devicesPanel` 只收到 `onDestroy`、不会从宿主移除；原生宿主再次重建插件后，`DeviceSpaceSource` 把面板抢回自己宿主时又直接追加，旧副本仍保留。同时看门狗用 `panel.isAttachedToWindow()` 判断存活，息屏、锁屏或面板收起使专用宿主整体脱离窗口时，它会把连同宿主一起暂时分离的同一面板误判为丢失，每400ms再次挂载。51.85 新增 `pruneStalePanels()`：每次插件成功创建面板后只保留 `_devicesPanel` 当前根视图，移除专用宿主内的全部旧副本；看门狗发现归属本宿主的当前面板仍保留时也清理残留，并把“宿主暂时未附着但面板仍是自己的子视图”视为存活，仅在插件已指向别处或宿主已附着而面板失联时重挂。不修改原生卡片的电量、设备状态、点击、原生二级面板、设备数量自适应或1×1对齐。修复前实机日志记录同一宿主 `children=1→2→4→5→6`，最终无障碍树出现6个 `RecyclerView`；更新51.85并仅热重启 SystemUI 进程（未重启手机）后，真实重挂日志为 `DeviceSpace removed stale native panels=1`、`Device-space native panel attached ... children=1 attempt=1`；进一步真实息屏再唤醒后重新打开控制中心，设备空间只剩1个 `RecyclerView`，三张设备卡与入口卡均完整对齐、无重叠，点击入口仍正常打开原生设备管理页且无异常日志。
- **51.84 移除小布助手年度报告精简功能**：按用户要求从“系统软件精简”页删除“小布助手”入口及其子页、独立开关和多语言文案，同时移除小布助手进程的年度报告 Hook 与 LSPosed 推荐作用域 `com.heytap.speechassist`。新版本不再拦截小布助手首页或语音浮层的任何推荐，旧设置键 `fct_xiaobu_hide_annual_report` 也不再读取或写入，残留值不产生作用；软件商店精简及其它功能保持不变。
- **51.83 精简大时钟点击开关的小字**：仅把“点击大时钟打开时钟应用”下方的小字由“点击通知中心的大时钟可以进去系统时钟app”精简为“点击即可进入系统时钟”，避免末尾“app”单独换行；标题、设置键、默认关闭、点击打开系统时钟及所有手势行为不变。
- **摆放、性能与兼容**：展开稳定态叠加容器为SystemUI根层居中的1052×900节点，屏幕x=110（与桌面插件同x）；稳定顶部取190，使可见数字落在原大时钟区域（约y=380–1020）。下拉首尾临时下移56px与桌面钟重合；日期居中、顶部状态行上移及通知列表下移只在动画让位时平滑变化，稳定后分别位于大钟上方/页顶/大钟下方。实时路径仅在可见/手势阶段逐帧更新，频率由设备面板/SystemUI的VSYNC、GPU负载及后台是否继续产帧决定，而不是固定采样定时器；RGB 数据全程留在 GPU，无逐帧读回。本机1272×2772面板峰值120Hz；用Chrome全屏渐变动画做合成压力测试时，`gfxinfo`测得SystemUI实际约32帧/秒（GPU中位约10–13ms），高于原CPU版的约2帧/秒但**未达到期望的60Hz**，且动画期间有丢帧；该结果受测试背景持续GPU绘制与SystemUI自身帧调度影响，不代表固定上限。若系统没有 Android 17 的 `setBackdropRenderEffect`/Kawase 接口或着色器初始化失败，自动回退为原版字体+版式的纯白数字，不会消失或崩溃；不会回退壁纸取色。停用、横屏、锁屏、息屏或控制中心独占页时仍移除玻璃叠层/停止刷新并还原所有原生视图。`THIRD_PARTY_NOTICES.md` 保留历史内嵌的全量 OPPO Sans 4.0；51.61 起活动时钟使用从本机原厂时钟APK复制的数字可变字库（SHA-256 `6cb96fdde44ae8072be4353099e1d13396de68bc38a2e2736026e5b7c3d65f50`）。

设置键为 `fct_cc_large_clock`，位于 **系统界面 → 控制中心**，首次默认关闭，在控制中心总开关关闭时也可独立开启。通过 `ContentObserver` 实时应用或还原，不需要重启 SystemUI、手机或 `system_server`。锁屏、AOD 和桌面使用原生时钟，不显示该大时钟层。**横屏状态不启用这套大时间样式**：`isClockHidden()` 检测到 `Configuration.ORIENTATION_LANDSCAPE` 时立即还原原生页脚时钟、日期、状态行和通知列表并移除自定义层，转回竖屏后按原设置恢复。当前尺寸常量针对 PLG110 / ColorOS 17 竖屏（1272×2772）实机调校；该效果针对原生通知中心，若同时使用其它插件改动下拉大时钟，布局和材质可能由对方覆盖。 51.72 最终安装包已在同一台 PLG110 / ColorOS 17 实机上热重载验证：纵向仍沿用51.71已逐帧检查的淡入、轻缩放、上提、淡出回落路径；横向左右整程录屏显示实时玻璃层切到透明字形快照后，整套数字随通知卡片连续横移，屏幕左缘自然裁切、控制中心页自然遮挡，无矩形底块、无中途固定或消失。另以分段 `motionevent` 实际按住右拖到中途、停留后再松手，分别覆盖松手后弹回控制中心与滑回通知页两种落点：快照屏幕X随原生弹簧连续变化并轻微回弹到原位，不再从半程直接闪现到终点，落稳后恢复实时玻璃层；控制中心独占时界面也与原生一致。横屏回退（方向判断恢复原生样式）本轮未在活跃设备上强制旋转复测。

#### OPPO Sans 4.0 字体与许可

- 51.18–51.60 的大时钟使用 OPPO 官方 **OPPO Sans 4.0** 可变字体全量 TTF（22,741,096 字节，未修改），`wght=300`；该历史字体仍保留于 `assets/fonts/oppo_sans_4_0_vf.ttf` 与许可声明中以保持历史许可记录完整，51.61 起活动时钟改用原厂时钟 APK 的数字可变字库副本（18,880字节，`fonts/oppo_sans_flex_digits.ttf`）。全量字体取自 OPPO 开放平台字体文档 [OPPO Sans 4.0 字体](https://open.oppomobile.com/documentation/page/info?id=13223) 提供的官方安装包（压缩包 SHA-256 `f8bef382e209a4965fe589efdb72fd6bef45a9b4fdb494e20ffa16b31cd364d5`）；官方字体许可与第三方声明另见 `THIRD_PARTY_NOTICES.md`。
- OPPO Sans 4.0：Copyright 2024 Guangdong OPPO Mobile Telecommunications Corp., Ltd.。依 **OPPO Sans Fonts License Agreement** 使用与内嵌；完整许可原文随应用内嵌于 `assets/licenses/OPPO_Sans_4.0_License_Notice.txt`，并在应用“关于”页显式注明使用了 OPPO Sans Fonts。字体文件未经修改，许可与版权声明随字体一并保留。
- 内嵌字体 SHA-256：`6c7d5864c661516e1f400d9f21e4297f2e2a0719909691e29607cc4ef484a9f4`。

### 相机大师模式调色盘（实验）

打开 **功能 → 相机**，在「相机实验功能」卡片里操作「大师模式调色盘入口」开关。它独立于上方「相机」实况照片开关。

- **默认关闭**；设置键为 `Settings.Global` 的 `fct_camera_palette_entry`，缺失或读取失败均按关闭处理。
- 开启后，模块在相机大师模式尝试在「大师效果」旁显示调色盘按钮。实现依赖相机 **7.013.72** 的混淆类名、私有方法与图标 ID，未做相机版本/机型门槛；其它版本可能不显示或出现界面异常。
- 它不会修改相机拍摄算法或照片本身，但会接管返回键并临时隐藏/恢复相机控件。实验功能如遇问题请立即关闭并重启相机。
- 设置保存失败会在界面提示并回滚开关，不会伪装为已开启。相机已在运行时，关闭后回到相机或下一次界面事件会隐藏入口；如遇到异常可强行停止相机后重开。

### 控制中心设备空间恢复与横竖屏响应式布局（44.3–44.5，51.73）

ColorOS 独立通知/控制中心的「设备空间」是 `QsPanelPlugin(innerFake_device)`，由 `OplusPanelPluginScanner` 注入，并不在自定义网格读取的 `TileViewModel / MediaViewModel / BrightnessVolumeViewModel` 列表里，因此旧实现开启可调整磁贴后只能看到其他磁贴，原生设备空间的两张设备卡片在面板中丢失。

- `ControlCentreModule` 安装原生插件捕获 Hook（`onPluginConnected`，spec=`innerFake_device`），只读取系统已经注入 `IHostAbility` 的同一个 `SysUiPluginService`，不自行伪造设备状态。
- 新增 `DeviceSpaceSource`：作为网格首个原生 widget，id=`innerFake_device`，原生挂载固定4×1；按 ColorOS 独立 QS 的原生调用 `SpanSizeInPlugin(4,1)` + `device_mode_key=1` 调用插件的 `onCreateView`，把真正的设备空间面板挂到自定义 `TileView`，因此设备卡片、电量环、设备状态、原生点击/二级交互仍由官方插件负责；start/stop对应 `setListening`。系统可能在插件连接完成后再次重建自己的面板，源会短暂监测宿主并在被原生偷走后重新挂载；原生宿主始终保留，合成项不可删除。
- 自定义网格的材质/焦点层仍由 `TileView`管理，原生面板通过既有 `nativeTouch` 路径接收触摸；不对其重画圆角或修改形状。插件晚于首帧连接时，`readEntries` 在系统状态更新后仍会重新按id复用该源。
- **44.3 对齐**：原生插件四个Square卡片在本机自然布局为宽217px、步长266px（整行1015px），自定义网格内容宽度只有990px（四列216px、列距42px、步长258px），导致第四张越界25px被父容器裁切。`DeviceSpaceSource.alignNativeRow()`在官方`COUIRecyclerView→row_layout`的直接子卡上做横向对齐：左缘依次贴合四列起点0/258/516/774px，宽度217→216px（只缩0.5%，高度保持216px，仍是正圆且与其它1×1磁贴同大）；原生面板重建、卡片状态变化后每400ms复核并重新贴合，不重画也不改官方插件内部代码。
- **51.37 原生零宽卡片修复**：实机发现插件已连接并挂载原生面板，但部分启动路径下四个可见子卡（3 个 `SquareDeviceCardView`、1 个 `SquareEntranceCardView`）的已有高度为186px、布局宽度却为0px，父容器只剩空白描边，旧对齐逻辑因只收集 `width>0` 的卡片而全部跳过。`alignNativeRow()`现对可见且 `width<=0、height>0` 的原生子卡，把它的 `LayoutParams.width` 恢复为当前自然高度（186px，保持方形），累计修复数量后请求 `row_layout → COUIRecyclerView → host` 重新布局；下一轮400ms复核时四张卡恢复为自然的186×186，再交给44.3的既有四列对齐缩放到216×216并贴合步长258/起点0、258、516、774px。该自愈只修正原生错误宽度，不重画、不修改官方插件内部实现；日志保留 `DeviceSpace repaired zero-width native cards` 与 `DeviceSpace aligned` 可供验证。
- **51.65 设备卡统一锁为1×1并修正矩形卡偏移**：取消51.64短暂引入的“未发现就隐藏”，未连接、未发现的设备继续显示，模块不再读取状态文字或隐藏任何设备卡。所有可见设备卡仍由 `DeviceSpaceSource.alignNativeRow()` 按原生四列网格（竖屏单元216px、间距42px、步长258px；横屏200px）严格等比缩放为1×1并居中，同一行同轴。新发现 ColorOS 对平板等设备使用 `RectangleDeviceCardView`：它原生面向宽矩形，电量环约束水平重心 `horizontalBias=0.1` 放在左侧，右边留给设备文字；在自定义网格锁成1×1后文字被裁掉，环形图标仍偏在左侧，看起来就“歪了”。51.65 对该原生电量环把纵横约束重心设为 `(0.5,0.5)`，让它在方形卡内居中；不改电量、设备名、连接状态、颜色、点击，也不影响旁边的 `SquareDeviceCardView`/入口卡。
- **51.67 设备空间外框随可见卡数自适应为1×4/1×3/1×2，不压缩不变形**：ColorOS 插件只上报4×1有效尺寸，所以仍以原生 `SpanSizeInPlugin(4,1)` 挂载，不向 `setNewSize` 盲传3×1/2×1；原生面板内部继续按自己的四列测量（实机方形卡自然186×186px），外层则由 `TileLayout` 新增的3列 `Span.WIDE3` 与 `TileSource.preferredSize()` 控制。`DeviceSpaceSource.alignNativeRow()` 读取实际可见的原生卡片数（包括当前“未发现”的 OPPO Pad 5，不按连接状态筛选），连续两次看门狗读数一致后，把所需列数限制在2–4列并通知外层 `TileView` 自动收紧或展开：4张卡→1×4（990px）、3张→1×3（732px）、2张→1×2（474px）。卡片不再按容器宽度二次压缩：始终以当前方向标准1×1单元的216×216px（竖屏，列为42px间距、258px步长）或200×200px（横屏）等比缩放并居中，所有真实可见卡都必须放进窗口，因此缩窄不裁剪圆形卡、不隐藏卡、不拉伸电量环；多出的列立即由其它普通磁贴紧凑补位。外框关闭 `clipChildren`，原生卡底部的圆弧不会被测量高度186px的中间层裁掉。编辑态仍可选中设备空间、点按右侧缩放手柄从贴合宽度逐级拉长到1×4，但可选尺寸绝不会小于可见卡数量（3张卡仅1×3/1×4，2张卡为1×2/1×3/1×4），不会为了缩窄而隐藏或压扁设备卡。
- **44.5 横屏**：`PanelSession`移除仅竖屏启用门禁。`TileGrid.onMeasure`根据可用宽高自动切响应式布局：竖屏仍为4列×7/8行、整机原排列和触摸/形状完全保留；横屏（本机可用2548×1055px）改为8列×4行，单元由宽度约束改为高度约束，实测200×200px，行距242px、整组1894px居中（左右各439px）。按竖屏视觉顺序紧凑重排，横屏自动重排仅当前会话内存有效，不回写竖屏保存的4列坐标；转回竖屏恢复原布局。`MediaTileLayout`仍把原生4列宽媒体识别为宽布局。设备空间自51.67起也按可见卡数缩减列宽，不再固定占4列；卡片仍映射到横屏标准200×200单元、列步长242px。该横屏分支沿用既有单元度量规则，本轮实机只验证了竖屏的1×3与1×2。
- **51.73 横屏原生快捷行重叠修复**：ColorOS 横屏会在 `other_tiles_land_left_container` 中额外放一行原生高频快捷磁贴，并在 `qs_bottom_area_layout` 显示独立的 `qs_page_indicator`。自定义控制中心已把同一批磁贴收进统一网格并在横屏排为8列×4行，且由 `TileGrid.Pager` 自己绘制页码点；旧逻辑未隐藏这两个原厂附加控件，实机便出现蓝牙/15/计算器/振动等快捷按钮叠在第四行上、原生页码点残留在底部。51.73 在 `PanelSession` 激活时仅对横屏查询并隐藏这两个控件；横屏内停用/退出时按捕获的原可见性恢复，转回竖屏时收为 GONE 并释放引用，不把空的横屏快捷容器留在竖屏无障碍树中。竖屏的4列网格、触摸、排列、页码点以及51.72通知大时钟逻辑均未改；仅补充透明字形快照在旋转/解锁瞬间遇到窗口Surface暂不可用时的1秒后安全重试，避免一次瞬时失败让该轮横滑快照一直不可用。实机以竖屏→横屏→竖屏往返验证：横屏四行均为自定义网格，原厂底部快捷行与原生页码点均不再出现；往返后竖屏控制中心的无障碍节点计数和自定义网格布局与往返前一致；全新竖屏启动时另核对通知大时钟的日期居中、实时玻璃与横向快照保持正常。

### 蓝牙/WLAN/个人热点二级面板尺寸（44.6）

ColorOS 17 的蓝牙、WLAN、个人热点等原生二级面板使用新的 `ViewDialog`（`detail_container`），不再调用旧 `OplusQSDetail.updateLayoutFrame`。旧实现竖屏高度只有396dp/348dp，较长的列表被底部“更多设置”挤压；横屏宽度只有360dp。

`ControlCentreModule` 在 `ViewDialogContentBinder.bind` 后监听内容视图的预绘制；原生 `detail_container` 显示时按当前方向覆盖其 LayoutParams：

- **竖屏 1104×1988px**：高度与原生媒体展开大卡一致（屏高−224dp），内容区随之增高，蓝牙已配对设备、WLAN网络列表等可再多显示数项，底部“更多设置”仍固定在卡片内侧。
- **横屏 2030×1104px**：宽度取原生媒体弹窗横向资源580dp，高度保持系统二级面板可用高度（屏高−48dp）；蓝牙与个人热点横屏均实测为原宽度的约1.61倍。
- 同时保留旧 `OplusQSDetail` 路径的尺寸覆盖；标题、开关、列表滚动、底部按钮仍由系统原生视图排版与处理，其他控制中心布局、材质与交互不变。

### 控制中心带二级页面的大磁贴分区点击（42.8–43.1）

开启控制中心自定义布局后，带系统二级页面的原生磁贴（状态由 `dualTarget || handlesSecondaryClick` 判定，如 WLAN、蓝牙、个人热点等）放大为 **2×1 或 2×2** 时，整张卡片由此前只识别右半区的兜底统一为精确分区：

- **白色圆形图标区域**：按当前实际渲染的 ColorOS 原生 `OplusQSResizeableTileView.getLeftView()` 位置做圆形（而非外接方框）命中，命中则走原主点击 `source.click()`，只开/关磁贴。
- **卡片其余所有区域**（标题、说明、空白材质底、圆盘外的角落）：走原 `source.secondaryClick()`，打开 WLAN/蓝牙/个人热点等系统自带二级页；不再把主体误当成开关直接切换。
- **二级页只开页、不自动改开关（43.1）**：系统 `DetailAdapter.turnOnSwitchWhenAttach()` 在蓝牙、WLAN 等页面附着时会让开关从关闭态自动开启；即使按原生传 `null` Expandable 仍会发生。现在自定义 TileView 点主体时调用二级前设置一个短时一次性标记，Hook 统一拦截 `QSDetailHeaderViewModel.turnOnSwitchWhenAttach()`，仅把紧接着该次页面附着返回值改为 false；白色圆盘主点击不受影响，系统原生小磁贴入口的行为也不改。实测关闭蓝牙/WLAN后点主体只打开设备列表且开关保持关闭，白色圆盘点击才会切换状态。所有权重和圆角完全沿用原实现，不因点击路由改变磁贴形状。
- 分流发生在 Android `View` 已确认有效点击后的 `performClick()`，因此拖动、取消、编辑态和长按由原系统/网格手势继续处理，不会在长按后额外触发；1×1 原生磁贴和滑块、媒体控件等非目标控件仍沿原触摸路径。TileView 会在 Logcat 的 `ControlCentreGrid` 标签记录 `tile split id=… span=… secondary=… point=… circleHit=… action=toggle|secondary` 便于复核。

### 旧芯片专场（通知/控制中心/锁屏控件去模糊与材质优化）

打开 **功能 → 旧芯片专场**（位于「振动」与「杂项」之间），有七个独立开关：

- **关闭通知界面模糊**
- **关闭控制中心模糊**
- **关闭卡片与磁贴材质着色**（关闭通知卡片、控制中心磁贴/媒体卡/滑块的半透明取色材质与逐卡片高斯，改为不透明中性灰底）
- **关闭锁屏控件模糊**（锁屏时钟下方四个即时小组件、底部手电筒与相机快捷按钮的实时模糊底换成对应纯色）
- **关闭负一屏背景模糊**（ColorOS 速览 / 负一屏的实时壁纸模糊背景改成与通知中心相同的预渲染压暗高斯静态壁纸，保留卡片、列表、滚动与窗口进出动画）
- **关闭桌面抽屉背景模糊**（系统桌面上滑应用抽屉的实时壁纸模糊背景改成同一套预渲染压暗高斯静态壁纸，保留应用图标、搜索、列表滚动与进出动画）
- **解除视频应用 60Hz 限帧**（关闭 ColorOS OSIE 动态插帧/SDR→HDR 视频增强，解除其在 B 站等视频应用内主动请求的 60Hz 策略，恢复应用请求的 120Hz）

- 七个开关**第一次使用默认关闭**；在用户第一次手动开启前，不写入对应设置键，也不会把默认关闭当成已记忆的选择。首次成功开启后才写入 1，之后正常记忆 0/1。写入失败仍由统一机制回滚并提示。
- 开启「关闭通知界面模糊」时，只在下拉通知页展开期间关闭 NotificationShade 通知页的实时高斯模糊及相关材质模糊判定，并把该页整屏背景替换为静态预渲染壁纸（见下方）；控制中心仍保持原效果。开启「关闭控制中心模糊」时只在控制中心页做同样处理，通知页保持原效果。两项都开启则两页都替换；两项都关闭时系统原动态模糊不变。
- **静态壁纸背景（`legacy/StaticWallpaperBackground.java`）**：读取 `WallpaperManager.FLAG_SYSTEM` 当前桌面壁纸（当前实机为 `wallpaper` 文件，解码抽样360×792），先线性压暗到69.3%，再在低分辨率缓存图上做真正的可分离高斯卷积（σ相对1440宽屏约210px，120宽缓存上σ=17.5、半径53），结果缓存为120×264、126,720字节的不透明 `Bitmap`。展开通知/控制中心时 `ScrimView` 的 `AutoBlurDrawable` 路径直接跳过原动态绘制，只把这张现成位图双线性放大铺满屏幕；每帧没有高斯、RenderEffect、BlurDrawable或动态取景。只画 `behind_scrim` 的底图，`front_scrim` 的重复动态覆层直接跳过，减少一次整屏采样/混合；`notifications_scrim` 的状态栏渐变原样保留。仅第一/第二项单独开启时，系统先走了普通回退 Scrim 的路径由 `ScrimView.onDraw` Hook 覆盖为同一静态图，未选页面与锁屏/AOD仍原样。
- **预加载、缓存与失效性能**：`refreshFlags` 首次拿到可用 SystemUI Context 时就让后台 `HandlerThread`（后台优先级）异步生成，不等用户展开面板才计算。实测冷启动一次生成约0.3秒且发生在启动后台，非展开时；热重建（收到 `ACTION_WALLPAPER_CHANGED`）约56ms，缓存未就绪才短暂回退深灰并自动失效重绘。相比最初240×528缓存（约1秒生成、506,880字节），最终像素量降4倍、卷积抽头从211降到107，绘制只开双线性过滤、关闭每帧抖动与alpha混合，并复用目标矩形。缓存是静态低频渐变，实机截图与参考背景的平均绝对通道误差仅约0.65/255；壁纸变化会清空旧缓存并重新生成，不动态逐帧模糊。
- **通知/控制中心呼出过渡（42.5 修复）**：ColorOS 的 `ScrimControllerExImp.showBehindScrim(f)` 将 QS/通知展开比例 f 传给 `ViewBlurProxy.setBlurAmount(f)`；原动态背景据此从透明/小半径逐渐显现。旧静态替换直接以不透明位图铺满，第一帧就盖住底层应用，用户看到“下滑直接切换、没有过渡”。现在两条静态路径（第三项材质开启的 AutoBlurDrawable.draw，以及仅第一/第二项开启的 ScrimView.onDraw 回退）都会读取 `getViewBlurProxy().getBlurAmount()` 并乘上 Drawable alpha，用 `StaticWallpaperBackground.draw(..., alpha)` 按原动画进度半透明绘制；稳定到 f=1 后仍是不透明位图直绘。仍跳过 front_scrim 的重复整屏填充，因为 behind 的静态底已承担过渡透明度；系统负责的底层 app 缩放/暗化与图标动画未改。
- 第三项通过 `NotificationMaterialColorModeController` / `NotificationMaterialColorExImpl.isSupported` 让通知卡片使用普通颜色模式；同时 hook 控制中心的 `MixColorTileDrawable`、无 `MixColorTileDrawable` 的小磁贴以及亮度/音量滑块 `AutoBlurDrawable`，跳过各自逐组件实时高斯并按当前激活/未激活状态画不透明的中性灰底。未激活使用深灰、激活使用浅灰，避免白色图标/文字失去对比。通知页面板底图同样使用上述静态压暗模糊壁纸；运营商副标题仍改为次级浅灰，通知卡片在亮色主题下为浅色卡片 + 深色正文。**42.7 修复**：`hookMixColorTile` 此前漏了 `isMaterialTintOff(applicationContext())` 守卫，导致即使第三键缺失/0，所有 `MixColorTileDrawable` 仍被无条件画成不透明纯灰（新安装或清设置后用户看到“开关没开但材质去着色已生效”）。现在未开启时直接 return 交还系统原材质绘制，只有第三键为1才替换；与其它子 Hook 一致。逐项审计结果见 `reports/oldchip-switch-audit-42.7.md`。
- 材质/逐卡片高斯在 SystemUI 启动时就已创建并缓存，因此**第三项切换后需要重启 SystemUI 或手机**才生效，界面和说明均有提示；前两项仍即时生效。第三项关闭并重启后会恢复系统原材质。关闭后通知卡片/磁贴/滑块上的实时高斯、彩色半透明取色和模糊光斑均被替换为纯色底。
- **锁屏壁纸隔离**：第三项不再在 SystemUI 启动时全局常驻修改 `NotificationFeatureOption.isGaussBlurDisabled`（锁屏 Scrim/壁纸路径也读取它，曾导致锁屏壁纸被纯色 Scrim 覆盖）；通知卡片逐卡片高斯改为仅在 `ViewBlurManager.decideBlurType` 返回值处降级为 `BlurTypeNon`。同时增加 `KeyguardManager.isKeyguardLocked()` 门禁与 `ScrimControllerExImp.handleGaussBlur` 锁屏复位：锁屏/AOD 期间不记录通知/控制中心展开态、不重绘锁屏 Scrim、不套用磁贴/滑块纯色替换，离开面板直接熄屏也会把高斯字段恢复系统原值。亮/暗主题下锁屏壁纸、锁屏通知和面板去模糊可同时正常。
- **第四项锁屏控件具体实现**：在 `com.oplus.keyguard.style.widgets` 插件类加载器 Hook `InstantCardView.draw`，将其中的 HAPJS 卡片根 `org.hapjs.card.support.d` 的 `com.oplus.posteffect.BlurDrawable` 背景替换为不透明圆角 `GradientDrawable`；按四个可见槽位使用与原本暖棕/鼠尾草绿取色对应的纯色（`#6B5A48`、`#4F7F6F`、`#4B7C6B`、`#6B5A48`）。在 `com.oplus.keyguard.clock.base` 插件类加载器 Hook `OplusLaunchableImageView.onDraw`，仅对 `BottomAffordanceContainer` 的直属两个按钮（左/右手电筒、相机）将 `BlurDrawable` 圆形背景替换为纯色（左 `#3D4A48`、右 `#3F7767`），保留前景图标、点击、步数进度环等。只换控件背景，不碰锁屏壁纸、时钟、Scrim 或其它 `OplusLaunchableImageView`。
- 第四项与第三项独立；开启后图标/文字/进度环保留且亮暗主题都有足够对比。首次开启前键缺失；关闭后需重启 SystemUI/手机恢复原 `BlurDrawable`（界面已提示第三、四项切换后重启）。壁纸继续正常显示。
- **第五项负一屏（速览）具体实现**：实机速览是独立进程 `com.coloros.assistantscreen`（窗口内容 `mv.o`）。它现在已声明在模块的 LSPosed 推荐作用域 `xposed_scope` 中，安装 42.4 及以上版本后 LSPosed 作用域页会把「速览」列为推荐应用；实际仍需在 LSPosed 中勾选启用。其 `rv.h` 是 ColorOS 选择的 WallpaperBlur 背景实现，内部 `mv.h` 管理两张全屏背景 View，并由壁纸服务不断下发已模糊 `BitmapDrawable` 做切换。模块只在第五键为1时：跳过 `rv.h.b/f` 的原壁纸订阅/动态下发、拦截 `mv.h.a/k/b` 的替换，把 `mv.h.d()/e()` 的背景换成自有 `StaticWallpaperDrawable`；它直接调用 `StaticWallpaperBackground.draw`，即同一份「当前桌面壁纸→压暗69.3%→σ≈210px→120×264缓存→双线性静态绘制」逻辑，完全不再走 ColorOS 壁纸模糊服务/动态位图。卡片、文字、列表滑动、点击、Recycler 及进出动画不变。未开启/键缺失时完全不介入原速览。
- 第五项资源：独立进程只在开关为1时后台预渲染一份约124KB缓存（实机冷生成约0.36秒；启用设置变化时进程内观察者会提前生成，实测约0.10秒）；关闭开关不使用额外CPU/缓存。设备已验证首次开启通过 UI 写1、关闭写0、重启持久。开启后重新打开负一屏即显示静态背景；关闭后当前已运行进程会保留静态背景（避免半初始化占位），需重启速览进程或手机后回到原动态背景，界面说明已写明。**42.6 暗色背景修复**：mv.h 除 d()/e() 两张壁纸 View 外还有第三张全屏加载遮罩 f()；它的背景取主题资源 `setting_login_default_icon_color`（日间黑色、暗色白色），alpha 在 mv.h.m(progress) 中被设为0.4*progress。原 rv.h.f() 会调用 mv.h.i() 将它淡出，但静态 Hook 拦截 rv.h.f() 时跳过了这段，导致遮罩永久叠加：亮色是压暗的40%黑，暗色变成40%白，把暗绿静态壁纸抬到约RGB(110,115,107)的灰色。42.6 在静态接管时把已挂载的 f() 设 GONE/alpha0，暗色恢复为与通知中心相同的深暗绿静态底，亮色也恢复未被黑色遮罩压暗的原始静态颜色；卡片、过渡动画与锁屏不受影响。锁屏/通知/控制中心不受第五项影响。
- **第六项系统桌面应用抽屉具体实现**：ColorOS 系统桌面进程是 `com.android.launcher`（本模块原本已在该进程作用域，原有 StackHaptic Hook 保留）。反编译并运行时探针确认抽屉背景实际由 View `ur7`（类 `defpackage.ur7`，日志名 `OplusStaticBlurView`，全屏 1440×3168）承载：它实现 `fs0`，从壁纸模糊服务接收动态生成的 `Bitmap` 对，再通过 `rr7`/`sr7` 异步设置 `BitmapDrawable` 和主题前景遮罩；展开时由过渡控制器调整它的 alpha。模块只在第六键为1时：Hook `ur7.onBlurBitmapChanged(Bitmap,Bitmap,boolean)` 直接跳过动态位图应用，清除 `ur7` 前景遮罩，把背景换成自有 `StaticWallpaperDrawable`（同样调用 `StaticWallpaperBackground.draw`，同一份读取 FLAG_SYSTEM→压暗69.3%→CPU可分离高斯σ≈210px→120×264/126,720字节缓存→双线性静态绘制）。不触碰应用列表、图标、搜索、排序、点击、滚动和 alpha 动画。
- 第六项资源与恢复：桌面进程只在键为1时后台预渲染；先得到统一的124KB、120×264静态小缓存（实测冷生成约0.2–0.35秒），再把小缓存**一次性**放大成1440×3168的全屏显示位图（ARGB_8888、18,247,680字节≈17.4MiB，后台实测约0.09–0.13秒）并接管现有 `ur7`。设置观察者在 UI 开启后立即启动生成并接管；重启键1时在桌面进程启动阶段完成两张缓存，用户展开抽屉时已经可以直接1:1绘制。默认键0/缺失时不做任何预渲染或替换，原动态 `BitmapDrawable` 路径不变。开启后重新打开抽屉生效；运行中的桌面进程在键1→0后保留静态背景，重启桌面进程或手机后恢复系统原动态背景。亮/暗主题都验证，滚动应用列表背景保持静态。界面与提示已写明。与第五项/其它五项完全独立。
- **第六项滚动性能修复**：首版把120×264小缓存放到全屏 `ur7` 的自定义 Drawable 中，由launcher滚动重绘时每帧执行整屏双线性放大；同时 `Drawable.getBounds()` 每帧复制Rect、共享 `StaticWallpaperBackground.draw` 每帧 `new WeakReference(owner)`，还带save/clip/restore命令，导致明显滚动卡顿。修复后桌面进程在后台预派生与屏幕同尺寸的显示位图，热路径只做**零分配、无滤波、1:1不透明位图直绘**；不再调用getBounds/小图缩放/new对象。共享底层对sLastScrim也改为仅owner变化才替换（顺带减少通知/负一屏绘制分配）。壁纸变化时先继续显示旧显示缓存，待新小缓存发布后后台重建再替换，不阻塞界面。`onBlurBitmapChanged` 是壁纸服务后台线程回调，View替换已明确post到主线程，消除首版偶发 `CalledFromWrongThreadException`。显示位图只在第六项开启的launcher进程持有；通知/控制中心/负一屏小缓存仍各124KB，不使用这份显示位图。
- **第七项为什么能解除 B 站 60Hz**：实机 ColorOS 17 日志证明 B 站窗口请求的其实是 120Hz，系统的用户峰值/最低刷新率设置也都是120；真正压过它的是 `OplusFeatureMEMC_PW`。当安全设置 `osie_motion_fluency_switch=1`（MEMC 动态插帧）或 `osie_video_display_switch=1`（视频显示增强/SDR2HDR）任一开启时，进入 B 站约400ms后 handler 仍发送1001，调用 `setEnterScreenFrameRate` → `requestMemcRefreshRate(true, rate=2)`；日志显示 `rate: 120; mMemcMode:0`，因当前是 QHD 1440p（`getScreenResolution()==3`）无法进入 fullspeed 120 分支，就固定请求面板60Hz，`PRIORITY_MEMC` 覆盖 `PRIORITY_WINDOW_REQUEST=120`。仅关动态插帧或仅关视频显示增强一项都不够，必须两项均为0；两项都关后系统 `x7p bypass PW` / `requestMemcRefreshRate(open=false)`，B 站在不重启应用、不强制设置 `min_refresh_rate` 的情况下立即回到物理120Hz，日志为 `mSdr2hdrEnable=false, mMemcEnable=false`。
- 第七项实现：新记忆键 `fct_oldchip_bypass_video_refresh_limit` 仅在 UI 操作时写。开启时先在统一串行写线程把 `Settings.Secure` 的 `osie_motion_fluency_switch`、`osie_video_display_switch` 写0并回读，确认后才把记忆键写1；关闭时把两项恢复本次开启前的系统值（原厂/本机初始为1）回读，再写记忆键0。任一步失败会回滚两项系统值并让开关回弹，记忆键保持原状。首次键缺失/默认关闭不改写任何 OSIE 设置，B 站仍是系统原60Hz限帧；首次UI开启才写记忆键1。切换即时生效（B 站已在后台也立即解除；关闭后重新进入视频应用恢复原策略）。代价是这两项为全局视频增强，开启开关会全局关闭 MEMC 动态插帧与 SDR2HDR，不止影响 B 站；不改刷新率峰值/最低值、不改屏幕分辨率、不改系统APK/属性，也不涉及模块 Hook。设备实测默认缺键60Hz → UI开 key7=1/两项0后活动物理模式120Hz → UI关 key7=0/两项1后恢复60Hz → 再开并重启后 key7=1/两项0持续，B 站120Hz。
- 离开对应页面后恢复系统原始模糊判定，不修改系统属性、壁纸或系统文件。该功能已在 **一加 8 Pro（IN2023，Android 17 / ColorOS V17.0.1，SystemUI 17.99.02）** 上通过实机通知页、控制中心、锁屏（亮/暗）与重启回归。
- 实现依赖 ColorOS 17 的 `PlatformBlurManagerImpl`、`OplusSeparateNotificationAndQSManager`、`GaussBlurUtils`、`NotificationFeatureOption`、`NotificationMaterialColorModeController`、`MixColorTileDrawable`、`AutoBlurDrawable`、`KeyguardStyleWidget` 的 HAPJS `BlurDrawable`、`KeyguardClockBase` 的 `OplusLaunchableImageView`、速览进程的 `rv.h`/`mv.h`/`mv.o`/`rv.k` 以及 OplusLauncher 的混淆类 `ur7`/`rr7`/`sr7` 等私有实现，仅保证在该验证环境有效；其它 ColorOS 版本或其它一加机型可能因类名/资源 id/流程变化无效或配色不同。
- 对应设置键：`fct_oldchip_disable_notification_blur`、`fct_oldchip_disable_control_center_blur`、`fct_oldchip_disable_material_tint`、`fct_oldchip_disable_lockscreen_widget_blur`、`fct_oldchip_disable_assistant_blur`、`fct_oldchip_disable_app_drawer_blur`、`fct_oldchip_bypass_video_refresh_limit`（第七项同时联动 Secure 的 `osie_motion_fluency_switch`、`osie_video_display_switch`）。

## 设置、权限与生效

- 普通参数主要通过 `Settings.Global` 的 `fct_*` 键在 App 与注入进程间传递。部分原生键（如 `backstyle_pill_*`、`fct_pop_*`）沿用旧名称。
- 写入 App 自身设置通常需要 `WRITE_SECURE_SETTINGS`，部分功能还需要 Root（`su`）执行授权/系统命令。首次启动会在后台尝试用 Root 授予写入权限；缺少权限时写入会失败、开关回滚并提示，不会静默“打开后又关闭”。
- 开关先保存后生效：程序在后台做有界超时、回读校验与 Root 兜底；`su` 单次最多等待约 3 秒，超时会终止并短时退避，不再无限卡住。
- 某些 Hook 只在目标进程装载时安装：例如实况相机/相册功能在关闭状态下打开开关后，需要**重启对应相机/相册进程**（强制停止后重新打开）；窗口/全景、振感和调色盘在其回调内实时判断门控，可更快响应。实际生效仍取决于系统版本与 LSPosed 是否成功加载模块。
- 「作用域状态」只作可信证据提示：本 boot 内收到目标进程心跳才显示 READY；无 Root/无心跳或相机等无心跳进程显示 UNKNOWN，**仍可配置**，不代表已生效。它是诊断信息，不替代 LSPosed 中的实际勾选与真机测试。

## 构建

要求：JDK 17、Android SDK Platform 37 / 对应 Build-Tools，以及 Android SDK 环境。仓库已带 Gradle 8.13 Wrapper，无需系统级 Gradle。

```powershell
# 示例；工具可安装在别处，但不要把项目缓存/产物指向系统盘（如确需遵守本环境约定）
$env:JAVA_HOME = '<JDK 17>'
$env:ANDROID_HOME = '<Android SDK>'
$env:GRADLE_USER_HOME = '<D 盘的 Gradle 缓存目录>'
$env:TEMP = '<D 盘临时目录>'
$env:TMP = $env:TEMP

.\gradlew.bat :app:assembleRelease --console=plain
```

输出在 `app/build/outputs/apk/release/app-release.apk`。

### 签名

仓库**不保存** keystore 或口令，`debug` 使用 AGP 独立调试密钥。`release` 必须由外部注入：

- 环境变量：`FCT_KEYSTORE_FILE`、`FCT_KEYSTORE_PASSWORD`、`FCT_KEY_ALIAS`、`FCT_KEY_PASSWORD`；或
- `FCT_SIGNING_PROPERTIES` 指向仓库外未跟踪的 properties；或
- 仓库根未跟踪的 `keystore.properties`（已 `.gitignore`，模板见 `buildsupport/keystore.properties.example`）。

缺少签名配置时 `assembleRelease` 会明确失败；仅做无签名编译测试可用 `-Pfct.allowUnsignedRelease=true`（不要分发这种 APK）。keystore 文件会被原地只读引用，不要复制到工作树或报告。旧版本曾将签名配置硬编码入库，若该密钥曾公开暴露，请评估轮换并由发布者安全保管。

旧的 `buildsupport/build_apk.sh` 与 `build_zygisk.sh` 已停用（执行即失败）；它们属于旧源码树/旧版本，且不安全。Zygisk 双格式包与 RRO 目前不在主 Gradle APK 构建链内，需另行评审与构建。更多构建说明见 `buildsupport/README-build.md`。

## 隐私与网络

### 侧滑返回胶囊背景模糊：会临时截取屏幕

- 只有同时开启「全面屏手势」总开关和「背景模糊」时，模块才会在 `com.android.systemui` 进程内调用系统截屏接口读取当前屏幕的一帧，缩小并模糊后仅用作返回胶囊的背景。截屏包含当前屏幕上的全部可见内容，可能含密码、验证码、聊天或支付信息；请只在能接受该边界时开启。
- 截屏只缓存在 SystemUI 进程内存：连续绘制会续期，停止绘制约 **3 秒**后自动清除静态引用；关闭「背景模糊」或「全面屏手势」总开关、视图卸载或窗口不可见时立即失效；关闭后不会发起新截屏，旧截屏线程迟到的结果会被丢弃。首次读取配置前默认按关闭处理。
- **不写入外存、不保存到相册、不上传、不联网**。缓存摘除后由 Android GC 回收，实际释放时刻由系统决定；SystemUI 进程被终止时随进程释放。

### 其他数据

- 设置保存在系统 Settings 中；模块不包含遥测、广告、统计 SDK、WebView 或硬编码访问令牌。
- 关于页的制作者头像会从 `avatars.githubusercontent.com` 加载。在线更新会访问本仓库的 GitHub Release API 与 Release 下载/页面。
- 在线更新：版本号按数值语义比较；只接受本仓库官方 Release 的 HTTPS APK 资产并校验 GitHub API 提供的 `sha256:` 摘要。App 下载到自身 cache 目录，边下边算 SHA-256，校验成功后才通过只读 `FileProvider` 交给系统安装器并再次由用户确认；**不静默安装**。缺少可信摘要、资产不合规或校验失败时禁止自动下载，只提供官方发布页手动入口。摘要校验保证下载字节与 GitHub 发布元数据一致，不替代系统对 APK 签名的校验；信任根仍是 GitHub 发布账号与设备 TLS。

## 已知限制

- Hook 深度绑定 ColorOS/OPPO 私有实现，系统升级/换机型后可能失效，严重时影响系统界面、窗口、相机或系统服务；请谨慎授权作用域，并先在可恢复设备验证。
- 本工程是静态代码与构建层面的整改版；未在真机上完成全部 Hook、Root 授权、截图/安装与各机型回归。项目没有自动化设备测试。
- Zygisk 入口是旧的 2.09 独立窄实现，RRO 是胶囊颜色实验片段，均不等同于当前 50.7 主 APK。旧脚本已停用。
