package dev.pixelsuite;

/**
 * Desktop-only build: there is no settings UI, so all three supported
 * launcher animation groups remain enabled.
 */
public final class FeatureConfig {
    public static final String MOTION_ICON = "motion_icon_transition";
    public static final String MOTION_WORKSPACE = "motion_workspace_dip";
    public static final String MOTION_PAGE = "motion_page_recoil";

    private FeatureConfig() { }

    public static boolean enabled(String key, boolean fallback) {
        if (MOTION_ICON.equals(key)
                || MOTION_WORKSPACE.equals(key)
                || MOTION_PAGE.equals(key)) {
            return true;
        }
        return fallback;
    }
}
