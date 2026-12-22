package com.limelight.nvstream.http

import org.bouncycastle.crypto.engines.AESLightEngine
import org.bouncycastle.crypto.params.KeyParameter
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.util.Random

/** The cipher of the pairing exchange, held against the one used up to 1.6.18. */
class PairingAesTest {
    private fun before(encrypt: Boolean, input: ByteArray, key: ByteArray): ByteArray {
        val size = (input.size + 15) and 15.inv()
        val from = input.copyOf(size)
        val to = ByteArray(size)
        val aes = AESLightEngine().apply { init(encrypt, KeyParameter(key)) }
        for (at in 0 until size step 16) aes.processBlock(from, at, to, at)
        return to
    }

    @Test fun theSameAsBefore() {
        val random = Random(7)
        for (length in 0..80) {
            val key = ByteArray(16).also { random.nextBytes(it) }
            val data = ByteArray(length).also { random.nextBytes(it) }
            assertArrayEquals("writing $length", before(true, data, key), PairingManager.encryptAes(data, key))
            assertArrayEquals("reading $length", before(false, data, key), PairingManager.decryptAes(data, key))
        }
    }
}
