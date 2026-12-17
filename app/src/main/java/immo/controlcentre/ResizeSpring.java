package immo.controlcentre;

import android.util.Log;
import android.view.MotionEvent;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

final class ResizeSpring {
    interface Frame {
        void size(float width, float height);
    }

    static final class Api {
        private final Class<?> observer;
        private final Constructor<?> constructor, point;
        private final Field startX, startY, currentX, currentY, animX, animY, velocity;
        private final Method drag, dragTo, stableList, cancel;
        private final Method overDistance, curveRatio;
        private final AnimationCallbacks animationCallbacks;

        Api(ClassLoader loader) throws ReflectiveOperationException {
            String name = "com.coui.appcompat.animation.COUISpringDragHelper";
            Class<?> type = loader.loadClass(name);
            Class<?> observerType;
            Constructor<?> engineConstructor;
            try {
                observerType = loader.loadClass(name + "$SpringChangeObserver");
                engineConstructor = type.getConstructor(observerType, ArrayList.class, float.class, float.class,
                        float.class, float.class, float.class, float.class, float.class, float.class);
            } catch (ClassNotFoundException | NoSuchMethodException unavailable) {
                observerType = null;
                Class<?> concreteObserver = type.getField("mSpringChangeObserver").getType();
                if (!concreteObserver.getName().endsWith(".DragResizeHelper$springDragHelper$2$1")) {
                    throw unavailable;
                }
                engineConstructor = type.getConstructor(concreteObserver, ArrayList.class);
            }
            observer = observerType;
            constructor = engineConstructor;
            point = loader.loadClass(name + "$Vec2").getConstructor(float.class, float.class);
            startX = type.getField("mStartX");
            startY = type.getField("mStartY");
            currentX = type.getField("mCurX");
            currentY = type.getField("mCurY");
            animX = type.getField("mAnimX");
            animY = type.getField("mAnimY");
            velocity = type.getField("mVelocityTracker");
            drag = type.getMethod("springDrag", MotionEvent.class);
            dragTo = type.getMethod("dragTo", float.class, float.class, boolean.class);
            stableList = type.getMethod("setStableList", ArrayList.class);
            cancel = animX.getType().getMethod("cancelComplete");
            overDistance = observer == null ? type.getMethod("setOverDistance", float.class) : null;
            curveRatio = observer == null ? type.getMethod("setCurveRatio", float.class) : null;
            animationCallbacks = observer == null ? new AnimationCallbacks(animX.getType().getSuperclass()) : null;
        }

        ResizeSpring begin(float width, float height, List<float[]> stops, float overtravel,
                           Frame frame, Runnable end,
                           MotionEvent event) {
            try {
                ResizeSpring spring = new ResizeSpring(this, width, height, stops, overtravel, frame, end);
                return spring.send(event) ? spring : null;
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(ControlCentreModule.TAG, "Unable to start the ColorOS resize spring", error);
                return null;
            }
        }
    }

    private record AnimationCallbacks(Field updates, Field ends, Field running,
                                      Class<?> updateType, Class<?> endType) {
        AnimationCallbacks(Class<?> player) throws ReflectiveOperationException {
            this(player.getField("mUpdateListeners"), player.getField("mEndListeners"),
                    player.getField("mRunning"),
                    player.getClassLoader().loadClass(player.getName() + "$OnAnimationUpdateListener"),
                    player.getClassLoader().loadClass(player.getName() + "$OnAnimationEndListener"));
        }

        @SuppressWarnings("unchecked")
        static void replaceListener(Field field, Object player, Object listener) throws ReflectiveOperationException {
            List<Object> bindings = (List<Object>) field.get(player);
            if (bindings.size() != 1) throw new IllegalStateException("Unexpected ColorOS animation callbacks");
            bindings.set(0, listener);
        }
    }

    private final Api api;
    private final Object engine;
    private final Runnable end;
    private boolean closed;
    private boolean settling;

    private ResizeSpring(Api api, float width, float height, List<float[]> stops, float overtravel,
                         Frame frame, Runnable end) throws ReflectiveOperationException {
        this.api = api;
        this.end = end;
        ArrayList<Object> points = new ArrayList<>();
        for (float[] dimensions : stops) points.add(api.point.newInstance(dimensions[0], dimensions[1]));
        if (api.animationCallbacks != null) {
            // This constructor ties its listeners to the stock tile container. Wire the two
            // native animations to the grid before sending the first touch event.
            engine = api.constructor.newInstance(null, points);
            api.overDistance.invoke(engine, overtravel);
            api.curveRatio.invoke(engine, .55f);
            bindAnimationCallbacks(frame, width, height);
        } else {
            engine = api.constructor.newInstance(observer(frame), points, .2f, .1f, .2f, .35f,
                    overtravel, overtravel, 2000f, 8f);
        }
        api.startX.setFloat(engine, width);
        api.startY.setFloat(engine, height);
        api.currentX.setFloat(engine, width);
        api.currentY.setFloat(engine, height);
    }

    private Object observer(Frame frame) {
        return Proxy.newProxyInstance(api.observer.getClassLoader(), new Class<?>[]{api.observer},
                (proxy, method, args) -> switch (method.getName()) {
                    case "onSizeChange" -> {
                        if (!closed) frame.size((float) args[0], (float) args[1]);
                        yield null;
                    }
                    case "onStateChange" -> {
                        if (!closed && (int) args[0] == 0) end.run();
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "ControlCentre resize spring listener";
                    default -> null;
                });
    }

    private void bindAnimationCallbacks(Frame frame, float width, float height) throws ReflectiveOperationException {
        AnimationCallbacks callbacks = api.animationCallbacks;
        Object[] players = {api.animX.get(engine), api.animY.get(engine)};
        float[] dimensions = {width, height};
        Object finish = Proxy.newProxyInstance(callbacks.endType.getClassLoader(), new Class<?>[]{callbacks.endType},
                (proxy, method, args) -> {
                    if ("onAnimationEnd".equals(method.getName()) && !closed && settling && !(boolean) args[1]
                            && !animationRunning()) end.run();
                    return null;
                });
        for (int i = 0; i < players.length; i++) {
            int axis = i;
            Object update = Proxy.newProxyInstance(callbacks.updateType.getClassLoader(),
                    new Class<?>[]{callbacks.updateType}, (proxy, method, args) -> {
                        if ("onAnimationUpdate".equals(method.getName()) && !closed) {
                            dimensions[axis] = (float) args[1];
                            frame.size(dimensions[0], dimensions[1]);
                        }
                        return null;
                    });
            AnimationCallbacks.replaceListener(callbacks.updates, players[i], update);
            AnimationCallbacks.replaceListener(callbacks.ends, players[i], finish);
        }
    }

    private boolean animationRunning() throws ReflectiveOperationException {
        Field running = api.animationCallbacks.running;
        return running.getBoolean(api.animX.get(engine)) || running.getBoolean(api.animY.get(engine));
    }

    boolean send(MotionEvent event) {
        try {
            api.drag.invoke(engine, event);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "ColorOS resize spring stopped", error);
            close();
            return false;
        }
    }

    boolean follow(MotionEvent event, float offsetX, float offsetY) {
        try {
            if (api.velocity.get(engine) instanceof android.view.VelocityTracker tracker) {
                tracker.addMovement(event);
            }
            api.dragTo.invoke(engine, event.getRawX() + offsetX, event.getRawY() + offsetY, false);
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to update the ColorOS resize spring", error);
            close();
            return false;
        }
    }

    boolean settle(MotionEvent event, float width, float height) {
        try {
            ArrayList<Object> target = new ArrayList<>();
            target.add(api.point.newInstance(width, height));
            api.stableList.invoke(engine, target);
            if (!send(event)) return false;
            if (api.animationCallbacks != null) {
                settling = true;
                if (!animationRunning()) end.run();
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to settle the resize spring", error);
            close();
            return false;
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        try {
            api.cancel.invoke(api.animX.get(engine));
            api.cancel.invoke(api.animY.get(engine));
            if (api.velocity.get(engine) instanceof android.view.VelocityTracker tracker) {
                tracker.recycle();
                api.velocity.set(engine, null);
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(ControlCentreModule.TAG, "Unable to stop the resize spring", error);
        }
    }
}
