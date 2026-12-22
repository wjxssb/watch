package com.limelight.binding.crypto;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * The self-signed certificate this app pairs with, written out by hand: the platform can read, sign and check one but
 * has no public way to make one with a key it hands out. BouncyCastle did this before, for half of the app's code;
 * SelfSignedTest holds the two against each other, byte for byte.
 */
final class SelfSigned {
    private SelfSigned() {}

    /** X.509 v3 without extensions, RSA with SHA-256, issuer and subject both CN=[commonName]. */
    static byte[] certificate(KeyPair pair, String commonName, BigInteger serial, Date from, Date to) throws GeneralSecurityException {
        byte[] sha256WithRsa = item(0x30, new byte[] {6, 9, 42, (byte) 0x86, 72, (byte) 0x86, (byte) 0xF7, 13, 1, 1, 11, 5, 0});
        byte[] cn = item(0x30, new byte[] {6, 3, 85, 4, 3}, item(0x0C, commonName.getBytes(StandardCharsets.UTF_8)));
        byte[] name = item(0x30, item(0x31, cn));
        byte[] body = item(0x30,
                item(0xA0, new byte[] {2, 1, 2}), // version 3
                item(0x02, serial.toByteArray()),
                sha256WithRsa, name, item(0x30, time(from), time(to)), name,
                pair.getPublic().getEncoded());
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(pair.getPrivate());
        signature.update(body);
        return item(0x30, body, sha256WithRsa, item(0x03, new byte[] {0}, signature.sign()));
    }

    /** As OpenSSL writes it: lines of 64, ending in a bare newline. */
    static String pem(byte[] der) {
        return "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der) + "\n-----END CERTIFICATE-----\n";
    }

    /** Two digits for the year up to 2049, four from then on (RFC 5280, 4.1.2.5). */
    private static byte[] time(Date at) {
        SimpleDateFormat format = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        String text = format.format(at);
        boolean two = text.compareTo("2050") < 0;
        return item(two ? 0x17 : 0x18, (two ? text.substring(2) : text).getBytes(StandardCharsets.US_ASCII));
    }

    /** One DER item: its tag, its length, and [parts] one after another. */
    private static byte[] item(int tag, byte[]... parts) {
        int length = 0;
        for (byte[] p : parts) length += p.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(length + 4);
        out.write(tag);
        if (length >= 0x80) {
            int bytes = length > 0xFFFF ? 3 : length > 0xFF ? 2 : 1;
            out.write(0x80 | bytes);
            for (int i = bytes - 1; i >= 0; i--) out.write(length >> (8 * i));
        } else out.write(length);
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }
}
