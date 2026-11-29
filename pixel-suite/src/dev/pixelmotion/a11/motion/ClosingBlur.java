package dev.pixelmotion.a11.motion;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Adds a masked, short-lived blur around the desktop icon while an app closes.
 * Four non-overlapping effect layers leave the active app's home icon unobscured.
 * Blur fade-out has its own clock so it can outlast the window-to-icon spring.
 */
final class ClosingBlur {
    private static final int MAX_BLUR_RADIUS_PX = 30;
    private static final long CLOSING_BLUR_DURATION_MS = 800L;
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
                    Object floating = closingIcon(p.thisObject, floatingIcon, listeners, opening, original);
                    if (floating instanceof View) {
                        Object source = original.get(floating);
                        if (source instanceof View) attach(p.thisObject, (View) floating, (View) source);
                    }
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

    private static void attach(Object spring, View floatingIcon, View homeIcon) throws Throwable {
        if (ACTIVE.containsKey(spring)) return;
        BlurSession session = BlurSession.create(homeIcon);
        if (session == null) {
            Motion.log("closing blur skipped: unable to determine icon exclusion bounds");
            return;
        }
        Method addAnimatorListener = findMethod(
                spring.getClass(), "addAnimatorListener", Animator.AnimatorListener.class);
        session.setOnClosed(() -> ACTIVE.remove(spring));
        session.start();
        addAnimatorListener.invoke(spring, new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                // Keep this spring marked active until the independent blur fade ends.
            }
            @Override public void onAnimationCancel(Animator animation) {
                session.close();
            }
        });
        ACTIVE.put(spring, true);
        if (!loggedAttach) {
            loggedAttach = true;
            Motion.log("closing blur masked around active home icon; fade=" 
                    + CLOSING_BLUR_DURATION_MS + "ms");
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
        private final List<Object> layers = new ArrayList<>();
        private final Object transaction;
        private ValueAnimator fade;
        private boolean closed;
        private Runnable onClosed;

        private BlurSession(Object transaction) { this.transaction = transaction; }

        void setOnClosed(Runnable callback) { onClosed = callback; }

        static BlurSession create(View icon) throws Throwable {
            View root = icon.getRootView();
            if (root == null || icon.getWindowToken() == null) return null;

            int[] rootLocation = new int[2];
            int[] iconLocation = new int[2];
            root.getLocationOnScreen(rootLocation);
            icon.getLocationOnScreen(iconLocation);
            int width = root.getWidth();
            int height = root.getHeight();
            if (width <= 0 || height <= 0 || icon.getWidth() <= 0 || icon.getHeight() <= 0) return null;

            // Convert the icon's visible bounds into the parent SurfaceControl's coordinates.
            int left = Math.max(0, Math.min(width, iconLocation[0] - rootLocation[0]));
            int top = Math.max(0, Math.min(height, iconLocation[1] - rootLocation[1]));
            int right = Math.max(left, Math.min(width, left + icon.getWidth()));
            int bottom = Math.max(top, Math.min(height, top + icon.getHeight()));
            if (right <= left || bottom <= top) return null;

            Object viewRoot = invoke(root, "getViewRootImpl");
            Object parentSurface = invoke(viewRoot, "getSurfaceControl");
            if (parentSurface == null) return null;

            Class<?> builderType = Class.forName("android.view.SurfaceControl$Builder", false, null);
            Class<?> transactionType = Class.forName(
                    "android.view.SurfaceControl$Transaction", false, null);
            Object transaction = transactionType.getDeclaredConstructor().newInstance();
            BlurSession session = new BlurSession(transaction);

            // Four cropped effect layers form a rectangular frame around the icon.
            session.addLayer(builderType, parentSurface, "top", 0, 0, width, top);
            session.addLayer(builderType, parentSurface, "bottom", 0, bottom, width, height - bottom);
            session.addLayer(builderType, parentSurface, "left", 0, top, left, bottom - top);
            session.addLayer(builderType, parentSurface, "right", right, top, width - right, bottom - top);
            if (session.layers.isEmpty()) return null;
            session.setRadius(MAX_BLUR_RADIUS_PX);
            return session;
        }

        private void addLayer(Class<?> builderType, Object parent, String name,
                int x, int y, int width, int height) throws Throwable {
            if (width <= 0 || height <= 0) return;
            Object builder = builderType.getDeclaredConstructor().newInstance();
            invoke(builder, "setName", "PixelMotion closing blur " + name);
            invoke(builder, "setParent", parent);
            invoke(builder, "setOpaque", false);
            invoke(builder, "setEffectLayer");
            Object layer = invoke(builder, "build");
            invoke(transaction, "setPosition", layer, (float) x, (float) y);
            invoke(transaction, "setWindowCrop", layer, new Rect(0, 0, width, height));
            layers.add(layer);
        }

        void start() {
            if (closed) return;
            fade = ValueAnimator.ofInt(MAX_BLUR_RADIUS_PX, 0);
            fade.setDuration(CLOSING_BLUR_DURATION_MS);
            fade.setInterpolator(new DecelerateInterpolator(1.2f));
            fade.addUpdateListener(animator -> {
                if (!closed) setRadius((Integer) animator.getAnimatedValue());
            });
            fade.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) { close(); }
                @Override public void onAnimationCancel(Animator animation) { close(); }
            });
            fade.start();
        }

        private void setRadius(int radius) {
            if (closed) return;
            try {
                for (Object layer : layers) {
                    invoke(transaction, "setBackgroundBlurRadius", layer, radius);
                    if (radius > 0) invoke(transaction, "show", layer);
                    else invoke(transaction, "hide", layer);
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
            if (fade != null && fade.isRunning()) fade.cancel();
            try {
                for (Object layer : layers) {
                    invoke(transaction, "setBackgroundBlurRadius", layer, 0);
                    invoke(transaction, "hide", layer);
                    invoke(transaction, "remove", layer);
                }
                invoke(transaction, "apply");
            } catch (Throwable error) {
                Motion.log("closing blur cleanup failed: " + error);
            }
            for (Object layer : layers) {
                try { invoke(layer, "release"); } catch (Throwable ignored) {}
            }
            if (onClosed != null) onClosed.run();
        }
    }
}
