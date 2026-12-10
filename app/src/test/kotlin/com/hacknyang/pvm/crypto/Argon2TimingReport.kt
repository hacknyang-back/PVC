package com.hacknyang.pvm.crypto

import org.junit.Test

/**
 * PERF reference only: Argon2id time on the development PC's JVM. The pass condition (h) is the
 * time and memory on real phones, which this cannot replace.
 */
class Argon2TimingReport {
    @Test
    fun report() {
        val secret = "40718263".toByteArray()
        val salt = ByteArray(16) { 1 }
        for (params in listOf(Argon2Params(19 * 1024, 2, 1), Argon2Params.DEFAULT, Argon2Params(128 * 1024, 3, 1))) {
            Kdf.argon2id(secret, salt, params) // warm-up
            val runs = 5
            val start = System.nanoTime()
            repeat(runs) { Kdf.argon2id(secret, salt, params) }
            val ms = (System.nanoTime() - start) / 1_000_000.0 / runs
            val fullSearchCpuDays = 1e8 * ms / 1000.0 / 86400.0
            println(
                "ARGON2ID m=${params.memoryKiB / 1024}MiB t=${params.iterations} p=${params.parallelism}: " +
                    "%.0f ms per guess on this PC (single thread, Bouncy Castle on JVM); ".format(ms) +
                    "10^8 guesses = %.0f CPU-days on one such core".format(fullSearchCpuDays),
            )
        }
    }
}
