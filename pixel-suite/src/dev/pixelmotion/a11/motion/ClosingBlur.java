package dev.pixelmotion.a11.motion;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.graphics.RectF;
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
        Class<?> manager = Motion.load("com.android.launcher3.QuickstepTransitionManager", loader);
        int count = 0;
        for (Method candidate : manager.getDeclaredMethods()) {
            if (!"getClosingWindowAnimators".equals(candidate.getName())) continue;
            candidate.setAccessible(true);
            XposedBridge.hookMethod(candidate, new XC_MethodHook() {
                @Override protected void afterHookedMethod(MethodHookParam p) {
                    if (p.hasThrowable() || !Motion.onUiThread() || p.getResult() == null) return;
                    try {
                        attach(p.thisObject, p.getResult(), p.args, loader);
                    } catch (Throwable error) {
                        Motion.log("closing blur attach failed: " + error);
                    }
                }
            });
            count++;
        }
        if (count == 0) throw new NoSuchMethodException("QuickstepTransitionManager.getClosingWindowAnimators");
        Motion.log("closing blur hook installed (" + count + " method(s))");
    }

    private static void attach(Object manager, Object spring, Object[] args, ClassLoader loader)
            throws Throwable {
        if (ACTIVE.containsKey(spring) || hasTranslucentClosingTarget(args)) return;

        Class<?> updateListener = Motion.load(
                "com.android.quickstep.util.RectFSpringAnim$OnUpdateListener", loader);
        Method addUpdate = findMethod(spring.getClass(), "addOnUpdateListener", updateListener);
        Method addAnimatorListener = findMethod(
                spring.getClass(), "addAnimatorListener", Animator.AnimatorListener.class);

        BlurSession session = BlurSession.create(manager);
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
            Motion.log("closing blur attached to home spring");
        }
    }

    private static boolean hasTranslucentClosingTarget(Object[] args) {
        if (args == null) return false;
        for (Object arg : args) {
            if (arg == null || !arg.getClass().isArray()) continue;
            int length = java.lang.reflect.Array.getLength(arg);
            for (int i = 0; i < length; i++) {
                Object target = java.lang.reflect.Array.get(arg, i);
                if (target == null) continue;
                try {
                    Field mode = findField(target.getClass(), "mode");
                    Field translucent = findField(target.getClass(), "isTranslucent");
                    if (mode != null && translucent != null && mode.getInt(target) == 2
                            && translucent.getBoolean(target)) return true;
                } catch (Throwable ignored) {}
            }
        }
        return false;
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

        static BlurSession create(Object manager) throws Throwable {
            Field launcherField = findField(manager.getClass(), "mLauncher");
            Object launcher = launcherField == null ? null : launcherField.get(manager);
            Object dragLayer = invoke(launcher, "getDragLayer");
            Object viewRoot = invoke(dragLayer, "getViewRootImpl");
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
