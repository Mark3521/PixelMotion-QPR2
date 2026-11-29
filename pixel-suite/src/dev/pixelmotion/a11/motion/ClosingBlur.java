package dev.pixelmotion.a11.motion;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.view.View;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.WeakHashMap;

/**
 * Adds a short-lived blur layer to the Launcher surface while an app closes
 * back to its home icon. The blur is driven by RectFSpringAnim's own progress,
 * not by a guessed fixed-duration animator.
 */
final class ClosingBlur {
    private static final int MAX_BLUR_RADIUS_PX = 30;
    private static final WeakHashMap<Object, Boolean> ACTIVE = new WeakHashMap<>();
    private static boolean loggedAttach;

    private ClosingBlur() {}

    static void install(ClassLoader loader) throws Throwable {
        Class<?> spring = Motion.load("com.android.quickstep.util.RectFSpringAnim", loader);
        Class<?> floatingIcon = Motion.load("com.android.launcher3.views.FloatingIconView", loader);
        Class<?> deviceProfile = Motion.load("com.android.launcher3.DeviceProfile", loader);
        Field listeners = Motion.field(spring, "mAnimatorListeners");
        Field opening = Motion.field(floatingIcon, "mIsOpening");
        Field original = Motion.field(floatingIcon, "mOriginalIcon");
        Method start = Motion.method(spring, "start", android.content.Context.class,
                deviceProfile, android.graphics.PointF.class);

        XposedBridge.hookMethod(start, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                if (!Motion.onUiThread() || p.thisObject.getClass() != spring) return;
                try {
                    Object icon = closingIcon(p.thisObject, floatingIcon, listeners, opening, original);
                    if (icon instanceof View) attach(p.thisObject, (View) icon, loader);
                } catch (Throwable error) {
                    Motion.log("closing blur attach failed: " + error);
                }
            }
        });
        Motion.log("closing blur hook installed on RectFSpringAnim.start");
    }

    private static Object closingIcon(Object spring, Class<?> floatingIcon, Field listeners,
            Field opening, Field original) throws IllegalAccessException {
        for (Object entry : (java.util.List<?>) listeners.get(spring)) {
            if (floatingIcon.isInstance(entry) && !opening.getBoolean(entry)
                    && original.get(entry) != null) return entry;
        }
        return null;
    }

    private static void attach(Object spring, View icon, ClassLoader loader) throws Throwable {
        if (ACTIVE.containsKey(spring)) return;

        Class<?> updateListener = Motion.load(
                "com.android.quickstep.util.RectFSpringAnim$OnUpdateListener", loader);
        Method addUpdate = findMethod(spring.getClass(), "addOnUpdateListener", updateListener);
        Method addAnimatorListener = findMethod(
                spring.getClass(), "addAnimatorListener", Animator.AnimatorListener.class);

        BlurSession session = BlurSession.create(icon);
        if (session == null) return;

        Object listener = Proxy.newProxyInstance(loader, new Class<?>[]{updateListener},
                new InvocationHandler() {
                    @Override public Object invoke(Object proxy, Method method, Object[] values) {
                        if (values != null) {
                            for (int i = values.length - 1; i >= 0; i--) {
                                if (values[i] instanceof Number) {
                                    session.update(((Number) values[i]).floatValue());
                                    break;
                                }
                            }
                        }
                        if (method.getReturnType() == boolean.class) return false;
                        if (method.getReturnType() == int.class) return 0;
                        if (method.getReturnType() == float.class) return 0f;
                        return null;
                    }
                });

        addUpdate.invoke(spring, listener);
        addAnimatorListener.invoke(spring, new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                session.close();
                ACTIVE.remove(spring);
            }
            @Override public void onAnimationCancel(Animator animation) {
                session.close();
                ACTIVE.remove(spring);
            }
        });
        ACTIVE.put(spring, true);
        if (!loggedAttach) {
            loggedAttach = true;
            Motion.log("closing blur attached to app-to-icon spring");
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, parameterTypes);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException(type.getName() + "." + name);
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    private static Object invoke(Object target, String name, Object... args) throws Throwable {
        if (target == null) throw new IllegalStateException("null receiver for " + name);
        for (Class<?> current = target.getClass(); current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!name.equals(method.getName()) || method.getParameterTypes().length != args.length) continue;
                Class<?>[] types = method.getParameterTypes();
                boolean matches = true;
                for (int i = 0; i < types.length; i++) {
                    if (args[i] == null) continue;
                    Class<?> expected = wrap(types[i]);
                    if (!expected.isAssignableFrom(args[i].getClass())) { matches = false; break; }
                }
                if (!matches) continue;
                method.setAccessible(true);
                return method.invoke(target, args);
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name);
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == boolean.class) return Boolean.class;
        if (type == int.class) return Integer.class;
        if (type == float.class) return Float.class;
        if (type == long.class) return Long.class;
        if (type == double.class) return Double.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        return type;
    }

    private static final class BlurSession {
        private final Object layer;
        private final Object transaction;
        private boolean closed;

        private BlurSession(Object layer, Object transaction) {
            this.layer = layer;
            this.transaction = transaction;
        }

        static BlurSession create(View icon) throws Throwable {
            View root = icon.getRootView();
            Object viewRoot = invoke(root, "getViewRootImpl");
            Object parentSurface = invoke(viewRoot, "getSurfaceControl");
            if (parentSurface == null) return null;

            Class<?> builderType = Class.forName("android.view.SurfaceControl$Builder", false, null);
            Object builder = builderType.getDeclaredConstructor().newInstance();
            invoke(builder, "setName", "PixelMotion closing blur");
            invoke(builder, "setParent", parentSurface);
            invoke(builder, "setOpaque", false);
            invoke(builder, "setEffectLayer");
            Object layer = invoke(builder, "build");

            Class<?> transactionType = Class.forName(
                    "android.view.SurfaceControl$Transaction", false, null);
            Object transaction = transactionType.getDeclaredConstructor().newInstance();
            BlurSession result = new BlurSession(layer, transaction);
            result.update(0f);
            return result;
        }

        void update(float rawProgress) {
            if (closed) return;
            try {
                float progress = Math.max(0f, Math.min(1f, rawProgress));
                // A symmetric envelope makes the blur appear as the app uncovers
                // the launcher, then clear again before the home screen settles.
                float envelope = 4f * progress * (1f - progress);
                int radius = Math.round(MAX_BLUR_RADIUS_PX * envelope);
                invoke(transaction, "setBackgroundBlurRadius", layer, radius);
                if (radius > 0) {
                    invoke(transaction, "show", layer);
                } else {
                    invoke(transaction, "hide", layer);
                }
                invoke(transaction, "apply");
            } catch (Throwable error) {
                Motion.log("closing blur frame failed: " + error);
                close();
            }
        }

        void close() {
            if (closed) return;
            closed = true;
            try {
                invoke(transaction, "setBackgroundBlurRadius", layer, 0);
                invoke(transaction, "hide", layer);
                invoke(transaction, "remove", layer);
                invoke(transaction, "apply");
            } catch (Throwable error) {
                Motion.log("closing blur cleanup failed: " + error);
            }
            try { invoke(layer, "release"); } catch (Throwable ignored) {}
        }
    }
}
