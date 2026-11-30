package com.limelight.binding.video;

public interface PerfOverlayListener {
    void onPerfUpdate(final String text);

    /** OpenCode Watch: the same numbers, each by itself (the watch shows only the ones the wearer picked). */
    default void onPerfNumbers(float renderedFps, float receivedFps, float dropsPercent, int rttMs, int rttVarianceMs,
                               float hostMs, float decodeMs, String resolution, String decoder) {}
}
