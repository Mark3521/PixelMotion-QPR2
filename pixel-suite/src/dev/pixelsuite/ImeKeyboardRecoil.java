package dev.pixelsuite;

import android.animation.ValueAnimator;
import android.content.res.Resources;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.view.animation.OvershootInterpolator;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Experimental IME show recoil for the SystemUI Shell DisplayImeController.
 *
 * This controller is used for display-level / multi-window IME animation paths.
 * The normal single-display InsetsController path may not pass through here.
 */
final class ImeKeyboardRecoil {
    private static final String TAG = "PixelSuite/IME";
    private static final float RECOIL_DP = 8f;

    private ImeKeyboardRecoil() { }

    static void install(ClassLoader loader) {
        try {
            Class<?> controller = Class.forName(
                    "com.android.wm.shell.common.DisplayImeController", false, loader);
            Field animationField = findField(controller, "mAnimation");
            Field frameField = findField(controller, "mImeFrame");

            int hooked = 0;
            for (Method method : controller.getDeclaredMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (!"startAnimation".equals(method.getName())
                        || parameters.length < 1 || parameters[0] != boolean.class) {
                    continue;
                }
                method.setAccessible(true);
                XposedBridge.hookMethod(method, new XC_MethodHook() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (param.hasThrowable() || !Boolean.TRUE.equals(param.args[0])) return;
                        try {
                            Object value = animationField.get(param.thisObject);
                            Object frameValue = frameField.get(param.thisObject);
                            if (!(value instanceof ValueAnimator) || !(frameValue instanceof Rect)) return;

                            int height = ((Rect) frameValue).height();
                            if (height <= 0) return;

                            DisplayMetrics metrics = Resources.getSystem().getDisplayMetrics();
                            float density = metrics == null || metrics.density <= 0f ? 1f : metrics.density;
                            float requestedPx = RECOIL_DP * density;
                            float ratio = Math.min(0.20f, requestedPx / height);
                            float tension = tensionForOvershoot(ratio);
                            ((ValueAnimator) value).setInterpolator(new OvershootInterpolator(tension));

                            android.util.Log.i(TAG, "Applied show recoil: target="
                                    + RECOIL_DP + "dp (" + Math.round(requestedPx)
                                    + "px), imeHeight=" + height + "px, tension=" + tension);
                        } catch (Throwable error) {
                            android.util.Log.w(TAG, "Unable to apply IME show recoil", error);
                        }
                    }
                });
                hooked++;
            }
            android.util.Log.i(TAG, "DisplayImeController hooks installed: " + hooked);
            if (hooked == 0) {
                android.util.Log.w(TAG, "No compatible startAnimation(boolean, ...) method found");
            }
        } catch (Throwable error) {
            android.util.Log.w(TAG, "DisplayImeController unavailable; IME recoil not installed", error);
        }
    }

    /** Finds the OvershootInterpolator tension whose peak exceeds 1 by the requested ratio. */
    private static float tensionForOvershoot(float target) {
        if (target <= 0f) return 0f;
        float low = 0f;
        float high = 5f;
        for (int i = 0; i < 28; i++) {
            float mid = (low + high) * 0.5f;
            if (peakOvershoot(mid) < target) low = mid;
            else high = mid;
        }
        return (low + high) * 0.5f;
    }

    private static float peakOvershoot(float tension) {
        OvershootInterpolator interpolator = new OvershootInterpolator(tension);
        float peak = 0f;
        for (int i = 0; i <= 1000; i++) {
            float value = interpolator.getInterpolation(i / 1000f);
            if (value > peak) peak = value;
        }
        return peak - 1f;
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        Class<?> current = type;
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }
}
