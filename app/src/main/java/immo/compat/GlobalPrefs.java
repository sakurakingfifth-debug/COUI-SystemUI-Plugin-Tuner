package immo.compat;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 把 SharedPreferences 的读写映射到 Settings.Global。
 *
 * <p>Yamada 原本靠 libxposed 的 remote preferences 在主 App 和 SystemUI 之间同步设置，
 * 我们模块是老的 XposedBridge，没有这条通道。Settings.Global 本来就是全系统可见、
 * 还能被 root/我们自己的 App 写，正好当这条通道用。
 *
 * <p>只需要支持 Yamada 用到的两种类型（boolean / int），其余接口做成空实现。
 */
public final class GlobalPrefs implements SharedPreferences {

    /** 与 App 侧共用同一组键。 */
    public static final String ENABLED = "enabled";
    public static final String CASCADE = "opening_cascade";
    public static final String FREE = "free_position";
    public static final String DEVICE_SPACE = "device_space";

    static final String K_ENABLED = "fct_cc_enabled";
    static final String K_CASCADE = "fct_cc_cascade";
    static final String K_FREE = "fct_cc_free";

    private final Context context;
    private final Map<OnSharedPreferenceChangeListener, Object> listeners = new WeakHashMap<>();

    public GlobalPrefs(Context context) {
        this.context = context;
    }

    private static String key(String name) {
        if (ENABLED.equals(name)) {
            return K_ENABLED;
        }
        if (CASCADE.equals(name)) {
            return K_CASCADE;
        }
        return "fct_cc_" + name;
    }

    @Override
    public Map<String, ?> getAll() {
        return Collections.emptyMap();
    }

    @Override
    public String getString(String name, String defValue) {
        try {
            String v = Settings.Global.getString(context.getContentResolver(), key(name));
            return v == null ? defValue : v;
        } catch (Throwable t) {
            return defValue;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public Set<String> getStringSet(String name, Set<String> defValues) {
        return defValues;
    }

    @Override
    public int getInt(String name, int defValue) {
        try {
            return Settings.Global.getInt(context.getContentResolver(), key(name), defValue);
        } catch (Throwable t) {
            return defValue;
        }
    }

    @Override
    public long getLong(String name, long defValue) {
        try {
            return Settings.Global.getLong(context.getContentResolver(), key(name), defValue);
        } catch (Throwable t) {
            return defValue;
        }
    }

    @Override
    public float getFloat(String name, float defValue) {
        try {
            return Settings.Global.getFloat(context.getContentResolver(), key(name), defValue);
        } catch (Throwable t) {
            return defValue;
        }
    }

    @Override
    public boolean getBoolean(String name, boolean defValue) {
        try {
            return Settings.Global.getInt(context.getContentResolver(), key(name), defValue ? 1 : 0) != 0;
        } catch (Throwable t) {
            return defValue;
        }
    }

    @Override
    public boolean contains(String name) {
        try {
            return Settings.Global.getString(context.getContentResolver(), key(name)) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public Editor edit() {
        return new Editor();
    }

    @Override
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        listeners.put(listener, this);
    }

    @Override
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
        listeners.remove(listener);
    }

    /** 只实现 putBoolean / putInt / commit，Yamada 用不到别的。 */
    public final class Editor implements SharedPreferences.Editor {
        private final java.util.HashMap<String, Object> pending = new java.util.HashMap<>();

        @Override
        public Editor putString(String name, String value) {
            pending.put(name, value);
            return this;
        }

        @Override
        public Editor putStringSet(String name, Set<String> values) {
            return this;
        }

        @Override
        public Editor putInt(String name, int value) {
            pending.put(name, value);
            return this;
        }

        @Override
        public Editor putLong(String name, long value) {
            pending.put(name, value);
            return this;
        }

        @Override
        public Editor putFloat(String name, float value) {
            pending.put(name, value);
            return this;
        }

        @Override
        public Editor putBoolean(String name, boolean value) {
            pending.put(name, value ? 1 : 0);
            return this;
        }

        @Override
        public Editor remove(String name) {
            pending.remove(name);
            return this;
        }

        @Override
        public Editor clear() {
            pending.clear();
            return this;
        }

        @Override
        public boolean commit() {
            boolean ok = true;
            for (Map.Entry<String, Object> e : pending.entrySet()) {
                try {
                    String k = key(e.getKey());
                    Object v = e.getValue();
                    if (v instanceof Integer) {
                        ok &= Settings.Global.putInt(context.getContentResolver(), k, (Integer) v);
                    } else if (v instanceof String) {
                        ok &= Settings.Global.putString(context.getContentResolver(), k, (String) v);
                    } else if (v instanceof Long) {
                        ok &= Settings.Global.putLong(context.getContentResolver(), k, (Long) v);
                    }
                } catch (Throwable t) {
                    ok = false;
                }
            }
            pending.clear();
            return ok;
        }

        @Override
        public void apply() {
            commit();
        }
    }
}
