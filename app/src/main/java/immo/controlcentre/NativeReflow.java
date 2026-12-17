package immo.controlcentre;

import android.util.Log;
import android.view.View;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class NativeReflow {
    private final Method stockAnimator, create, start, cancel;
    private final Field itemAnimator;

    NativeReflow(ClassLoader loader, Class<?> personalComponent) throws ReflectiveOperationException {
        Class<?> type = loader.loadClass("com.oplus.systemui.qs.base.widget.recyclerview.OplusEditItemAnimator");
        stockAnimator = personalComponent.getDeclaredMethod("getItemSpringAnimator");
        stockAnimator.setAccessible(true);
        itemAnimator = ControlCentreModule.field(stockAnimator.getReturnType(), "itemAnimator");
        create = type.getMethod("createMoveAnimationHolder", View.class, boolean.class,
                boolean.class, int.class, int.class);
        start = create.getReturnType().getMethod("startSpringAnimation", long.class);
        cancel = create.getReturnType().getMethod("cancel");
    }

    Object animator(Object component) throws ReflectiveOperationException {
        return itemAnimator.get(stockAnimator.invoke(component));
    }

    Object move(Object animator, View view, float dx, float dy) {
        try {
            view.setTranslationX(dx);
            view.setTranslationY(dy);
            Object motion = create.invoke(animator, view, false, false, Math.round(dx), Math.round(dy));
            start.invoke(motion, 0L);
            return motion;
        } catch (ReflectiveOperationException | RuntimeException error) {
            view.setTranslationX(0);
            view.setTranslationY(0);
            Log.w(ControlCentreModule.TAG, "Unable to start the stock tile move", error);
            return null;
        }
    }

    void cancel(Object motion) {
        try {
            cancel.invoke(motion);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to stop the stock tile move", error);
        }
    }
}
