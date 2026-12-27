package com.vankhanh.iptv.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

internal object AppGuard {
    private val dPkg = intArrayOf(57, 8, 25, 175, 248, 250, 198, 222, 170, 174, 178, 129, 216, 106, 96, 105, 92)
    private val dUrl = intArrayOf(
        50, 19, 0, 241, 253, 161, 135, 154, 176, 174, 171, 199, 145, 106, 100, 117, 95, 85, 49, 34,
        59, 25, 27, 234, 252, 235, 201, 215, 178, 253, 131, 130, 151, 40, 98, 64, 64, 80, 32, 52,
        12, 7, 30, 229, 250, 208, 159, 235, 129, 250, 173, 161, 170, 93, 55, 72, 83, 86, 34, 118,
        22, 31, 225, 244, 246, 206, 199, 181, 189, 244, 140, 144, 100, 110, 105, 69, 66, 109, 61, 110, 31
    )
    private val dDev = intArrayOf(12, 163, 247, 239, 174, 208, 192, 118, 99, 161, 180)
    private val dTel = intArrayOf(106, 84, 70, 180, 186, 174, 158, 135, 247, 255)
    private val dBank = intArrayOf(
        23, 37, 84, 195, 239, 245, 195, 143, 226, 255, 239, 219, 195, 55, 37, 43, 24, 2, 116, 113,
        118, 61, 188, 6, 252, 191, 231, 209, 5, 114, 142, 133, 211
    )

    private fun decode(arr: IntArray): String {
        val out = ByteArray(arr.size)
        for (i in arr.indices) {
            out[i] = (arr[i] xor ((0x5A + i * 13) and 0xFF)).toByte()
        }
        return String(out, Charsets.UTF_8)
    }

    fun defaultRemoteUrl(): String = decode(dUrl)
    fun devName(): String = decode(dDev)
    fun phone(): String = decode(dTel)
    fun bankLine(): String = decode(dBank)

    @Suppress("DEPRECATION")
    fun verifyIntegrity(context: Context): Boolean {
        if (context.packageName != decode(dPkg)) return false
        return runCatching {
            val pm = context.packageManager
            val hasSig = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signers = info.signingInfo?.apkContentsSigners
                signers != null && signers.isNotEmpty()
            } else {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                val sigs = info.signatures
                sigs != null && sigs.isNotEmpty()
            }
            hasSig
        }.getOrDefault(false)
    }
}
