# Xposed 入口与反射用到的类必须保留
-keep class com.panl.hook.plugin.tuner.MainHook { *; }
-keep class com.panl.hook.plugin.tuner.Const { *; }
-keep class com.panl.hook.plugin.tuner.Prefs { *; }
-keep class com.panl.hook.plugin.tuner.Remote { *; }
-keep class com.panl.hook.plugin.tuner.widget.PreviewCard { *; }
-keep class com.panl.hook.plugin.tuner.widget.PSlider { *; }
-keep class com.panl.hook.plugin.tuner.widget.PuiSwitch { *; }
-keepclassmembers class * extends android.view.View {
    <init>(android.content.Context, android.util.AttributeSet);
}
-dontwarn de.robv.android.xposed.**

# POP 实况照片：钩子类被反射/DexKit 间接使用，整体保留
-keep class com.revo.livephoto6s.** { *; }
-keep class com.panl.hook.plugin.tuner.AppCtx { *; }
-dontwarn org.luckypray.**
