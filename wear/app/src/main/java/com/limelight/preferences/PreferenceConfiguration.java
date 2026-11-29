package com.limelight.preferences;

/**
 * The stream settings the decoder reads. Moonlight's phone app fills this from its settings screen; on the watch it is
 * set by the game screen (io.ocwatch.app.game): lowest latency first, sized for the round 438 px panel.
 * (Adapted from moonlight-android, GPL-3.0.)
 */
public class PreferenceConfiguration {
    public enum FormatOption {
        AUTO,
        FORCE_AV1,
        FORCE_HEVC,
        FORCE_H264,
    }

    public static final int FRAME_PACING_MIN_LATENCY = 0;
    public static final int FRAME_PACING_BALANCED = 1;
    public static final int FRAME_PACING_CAP_FPS = 2;
    public static final int FRAME_PACING_MAX_SMOOTHNESS = 3;

    public int width = 854, height = 480;
    public int fps = 60;
    public int bitrate = 6000;           // Kbps
    public FormatOption videoFormat = FormatOption.AUTO;
    public int framePacing = FRAME_PACING_MIN_LATENCY;
    public boolean fullRange = false;
    public boolean enablePerfOverlay = true;   // numbers kept current; shown only when the wearer asks (long press)
}
