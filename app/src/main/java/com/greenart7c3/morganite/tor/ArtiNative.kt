package com.greenart7c3.morganite.tor

/**
 * JNI bridge to the Arti (Tor in Rust) wrapper built from `tools/arti`
 * (`libmorganite_arti.so`, committed under `app/src/main/jniLibs`).
 * Ported from Citrine's ArtiNative: a Tor client behind a SOCKS5 proxy, and an
 * onion service that exposes the Blossom server.
 *
 * The native TorClient is created by [initialize] and kept until [destroy];
 * the SOCKS proxy and the onion service start and stop independently of it.
 */
object ArtiNative {
    init {
        System.loadLibrary("morganite_arti")
    }

    external fun getVersion(): String

    external fun setLogCallback(callback: ArtiLogCallback)

    /**
     * Creates the Tor client (state + cache under [dataDir]) and starts the
     * directory download in the background. Returns as soon as the client exists.
     *
     * @return 0 on success, negative on error.
     */
    external fun initialize(dataDir: String): Int

    /** 1 when Tor can carry traffic, 0 while still bootstrapping, -1 without a client. */
    external fun isBootstrapped(): Int

    /** Directory download progress in permille (0..1000), -1 without a client. */
    external fun bootstrapProgressPermille(): Int

    /**
     * Binds the SOCKS5 proxy on 127.0.0.1:[port], replacing any previous listener.
     * Clients must authenticate with [username] / [password] (RFC 1929).
     * @return 0 on success, negative on error (-3: the port could not be bound,
     * -4: empty or over-long credentials).
     */
    external fun startSocksProxy(port: Int, username: String, password: String): Int

    /** Stops the SOCKS5 listener; the Tor client stays alive. */
    external fun stopSocksProxy(): Int

    /**
     * Launches the onion service, forwarding its [virtualPort] to
     * 127.0.0.1:[targetPort] where the Blossom server listens. The identity key
     * lives in the client keystore, so the .onion address survives restarts;
     * read it with [getOnionHostname]. A running service is torn down first and
     * relaunched with the new target port.
     * @return 0 on success, negative on error.
     */
    external fun startOnionService(virtualPort: Int, targetPort: Int): Int

    /**
     * The service's .onion address ("<56 chars>.onion"), read from the client
     * keystore; empty while the identity key does not exist yet.
     */
    external fun getOnionHostname(): String

    /** Stops the onion service; the Tor client stays alive. */
    external fun stopOnionService(): Int

    /**
     * Sets Arti's dormant mode: 1 = soft dormant (pauses periodic background tasks and
     * channel padding), 0 = normal active mode.
     * @return 0 on success, -1 when no client exists.
     */
    external fun setDormant(dormant: Int): Int

    /** Drops the Tor client so the next [initialize] starts over (fresh circuits). */
    external fun destroy(): Int
}

/** Receives Arti's log lines from the native layer (called by name from Rust). */
fun interface ArtiLogCallback {
    fun onLogLine(line: String)
}
