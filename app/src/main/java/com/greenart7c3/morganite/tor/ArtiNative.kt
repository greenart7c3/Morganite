package com.greenart7c3.morganite.tor

@Suppress("TooManyFunctions")
object ArtiNative {
    init {
        System.loadLibrary("morganite_arti")
    }

    external fun getVersion(): String

    external fun setLogCallback(callback: ArtiLogCallback)

    external fun initialize(dataDir: String): Int

    external fun isBootstrapped(): Int

    external fun bootstrapProgressPermille(): Int

    external fun startSocksProxy(port: Int, username: String, password: String): Int

    external fun stopSocksProxy(): Int

    external fun startOnionService(virtualPort: Int, targetPort: Int): Int

    external fun getOnionHostname(): String

    external fun stopOnionService(): Int

    external fun setDormant(dormant: Int): Int

    external fun destroy(): Int
}

fun interface ArtiLogCallback {
    fun onLogLine(line: String)
}
