package com.limelight.binding.video;

import java.io.ByteArrayOutputStream;

/**
 * Gives an HEVC SPS the conformance window its encoder left out, so the decoder shows exactly the picture that was asked
 * for.
 *
 * Why: the PC's AMD encoder (Mesa VCN through VAAPI, 2026-11-30) rounds the coded height up to a multiple of 16 in the
 * SPS it writes itself (640x360 becomes 640x368) and does not say that the extra rows are padding. Every decoder then
 * shows those rows, which hold no picture: an 8-row green band under the game. A coded size that is exactly the asked
 * size rounded up to a block (8 to 64) is that padding; the window here crops it at the right and the bottom, where
 * the padding always is. Anything this cannot read, or that already has a window, is left as it was.
 */
public final class HevcSpsCrop {
    private HevcSpsCrop() {}

    private static final int NAL_SPS = 33;

    /** [nal] (Annex B, with its start code) cropped to width x height; the same array when nothing is to be done. */
    public static byte[] fix(byte[] nal, int width, int height) {
        try {
            byte[] out = rewrite(nal, width, height);
            return out != null ? out : nal;
        } catch (RuntimeException e) {
            return nal;       // a SPS this cannot read goes to the decoder unchanged
        }
    }

    static byte[] rewrite(byte[] nal, int width, int height) {
        int sc = startCodeLength(nal);
        if (sc < 0 || nal.length < sc + 3) return null;
        if (((nal[sc] >> 1) & 0x3f) != NAL_SPS) return null;
        byte[] rbsp = unescape(nal, sc + 2);
        Bits r = new Bits(rbsp);
        r.skip(4);                                  // sps_video_parameter_set_id
        int maxSubLayersMinus1 = r.u(3);
        r.skip(1);                                  // sps_temporal_id_nesting_flag
        skipProfileTierLevel(r, maxSubLayersMinus1);
        r.ue();                                     // sps_seq_parameter_set_id
        int chroma = r.ue();
        if (chroma == 3 && r.u(1) == 1) chroma = 0; // separate colour planes: cropped in luma units
        int picW = r.ue();
        int picH = r.ue();
        int flagAt = r.pos;
        if (r.u(1) == 1) return null;               // the encoder gave a window: it knows best
        // Only the encoder's own rounding counts as padding: each coded side is the asked side rounded up to one block
        // size (8, 16, 32 or 64), nothing else (a stream that is really larger is left as it is).
        if (!roundedUp(picW, width) || !roundedUp(picH, height) || (picW == width && picH == height)) return null;
        int padW = picW - width, padH = picH - height;
        int subW = (chroma == 1 || chroma == 2) ? 2 : 1;
        int subH = chroma == 1 ? 2 : 1;
        if (padW % subW != 0 || padH % subH != 0) return null;
        int stop = lastOneBit(rbsp);                // rbsp_stop_one_bit: everything before it is kept bit for bit
        if (stop < r.pos) return null;

        Bits w = new Bits(new byte[rbsp.length + 8]);
        w.copy(rbsp, 0, flagAt);
        w.put(1, 1);                                // conformance_window_flag
        w.putUe(0);                                 // conf_win_left_offset
        w.putUe(padW / subW);                       // conf_win_right_offset
        w.putUe(0);                                 // conf_win_top_offset
        w.putUe(padH / subH);                       // conf_win_bottom_offset
        w.copy(rbsp, flagAt + 1, stop);
        w.put(1, 1);                                // rbsp_stop_one_bit
        while ((w.pos & 7) != 0) w.put(0, 1);       // rbsp_alignment_zero_bits

        ByteArrayOutputStream out = new ByteArrayOutputStream(nal.length + 8);
        out.write(nal, 0, sc + 2);                  // start code and NAL header as they came
        escape(w.buf, w.pos / 8, out);
        return out.toByteArray();
    }

    /** [coded] is [asked] itself, or [asked] rounded up to a multiple of 8, 16, 32 or 64. */
    static boolean roundedUp(int coded, int asked) {
        if (asked <= 0) return false;
        if (coded == asked) return true;
        for (int block = 8; block <= 64; block <<= 1) {
            if (coded == (asked + block - 1) / block * block) return true;
        }
        return false;
    }

    private static void skipProfileTierLevel(Bits r, int maxSubLayersMinus1) {
        r.skip(88);                                 // general profile space, tier, idc, compatibility and constraint flags
        r.skip(8);                                  // general_level_idc
        boolean[] profile = new boolean[maxSubLayersMinus1];
        boolean[] level = new boolean[maxSubLayersMinus1];
        for (int i = 0; i < maxSubLayersMinus1; i++) {
            profile[i] = r.u(1) == 1;
            level[i] = r.u(1) == 1;
        }
        if (maxSubLayersMinus1 > 0) for (int i = maxSubLayersMinus1; i < 8; i++) r.skip(2);
        for (int i = 0; i < maxSubLayersMinus1; i++) {
            if (profile[i]) r.skip(88);
            if (level[i]) r.skip(8);
        }
    }

    private static int startCodeLength(byte[] b) {
        if (b.length >= 4 && b[0] == 0 && b[1] == 0 && b[2] == 0 && b[3] == 1) return 4;
        if (b.length >= 3 && b[0] == 0 && b[1] == 0 && b[2] == 1) return 3;
        return -1;
    }

    /** The RBSP: emulation prevention bytes (00 00 03) taken out. */
    private static byte[] unescape(byte[] b, int from) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(b.length);
        int zeros = 0;
        for (int i = from; i < b.length; i++) {
            int v = b[i] & 0xff;
            if (zeros >= 2 && v == 3) { zeros = 0; continue; }
            out.write(v);
            zeros = v == 0 ? zeros + 1 : 0;
        }
        return out.toByteArray();
    }

    /** Emulation prevention bytes put back: 00 00 followed by 00..03 gets a 03 in between. */
    private static void escape(byte[] b, int len, ByteArrayOutputStream out) {
        int zeros = 0;
        for (int i = 0; i < len; i++) {
            int v = b[i] & 0xff;
            if (zeros >= 2 && v <= 3) { out.write(3); zeros = 0; }
            out.write(v);
            zeros = v == 0 ? zeros + 1 : 0;
        }
    }

    /** Bit index of the last 1 bit (the RBSP stop bit); -1 when there is none. */
    private static int lastOneBit(byte[] b) {
        for (int i = b.length - 1; i >= 0; i--) {
            int v = b[i] & 0xff;
            if (v != 0) return i * 8 + 7 - Integer.numberOfTrailingZeros(v);
        }
        return -1;
    }

    /** Reads and writes bits, most significant first. */
    private static final class Bits {
        final byte[] buf;
        int pos;

        Bits(byte[] buf) { this.buf = buf; }

        int u(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                if (pos >= buf.length * 8) throw new IllegalStateException("past the end");
                v = (v << 1) | ((buf[pos >> 3] >> (7 - (pos & 7))) & 1);
                pos++;
            }
            return v;
        }

        void skip(int n) {
            if (pos + n > buf.length * 8) throw new IllegalStateException("past the end");
            pos += n;
        }

        int ue() {
            int zeros = 0;
            while (u(1) == 0) if (++zeros > 31) throw new IllegalStateException("bad ue");
            return zeros == 0 ? 0 : (int) ((1L << zeros) - 1 + u(zeros));
        }

        void put(int v, int n) {
            for (int i = n - 1; i >= 0; i--) {
                if ((v >> i & 1) == 1) buf[pos >> 3] |= (byte) (0x80 >> (pos & 7));
                pos++;
            }
        }

        void putUe(int v) {
            int x = v + 1;
            int bits = 32 - Integer.numberOfLeadingZeros(x);
            put(0, bits - 1);
            put(x, bits);
        }

        void copy(byte[] src, int fromBit, int toBit) {
            for (int i = fromBit; i < toBit; i++) put((src[i >> 3] >> (7 - (i & 7))) & 1, 1);
        }
    }
}
