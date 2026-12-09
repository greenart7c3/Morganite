## Morganite 0.0.7

- New Blossom server on port 24243 (next to the local cache on 24242): upload, mirror, media, list, delete and report endpoints (BUD-01/02/04/05/06/09)
- Uploads are stored apart from the cache and are never pruned; uploads and mirrors are restricted to the public keys you allowlist, and owners can always delete their own blobs
- Missing blobs are still served through the cache's `xs`/`as` proxy hints
- Optionally set a public URL so returned blob descriptors point at the right address
- Fix starting the servers again after stopping them: a restarted Ktor engine now binds its port again
- Fix HTML and XML blobs failing with a 500 error, and HEAD responses sending two conflicting `Content-Length` headers (both servers)
- Each Blossom endpoint now advertises its methods on `OPTIONS` (`Allow`) and answers unsupported ones with 405, as BUD-01 requires
- Follow the current Blossom spec: BUD-13 `PUT /<sha256>` uploads and `POST /<sha256>` mirroring (http(s) URLs and `blossom:` URIs), BUD-12 `cursor`/`limit` paging for `/list`, `201 Created` for new blobs, 409/411/502 status codes, origin MIME types for mirrors, and `.bin` URLs for unknown types
- Stricter for clients: authorization tokens dated in the future are rejected, and mirrors refuse to fetch from the device or the local network
- Built-in Tor now runs Arti (Tor in Rust) in-process instead of tor-android's C tor, as in Citrine; its SOCKS proxy only accepts Morganite's per-start credentials, so other apps cannot use it
- Optionally expose the Blossom server over Tor: it gets a stable .onion address (shown in the Tor section) through an onion service running in Arti
- Security: fetches from `xs`/`as` hints (cache and Blossom server) now refuse this device and the local network, like mirrors already did, so neither port can be used to read pages from your LAN
- New file browser: see everything in the Blossom uploads and the cache, with image, video, audio-cover and text previews, details (type, size, date, hash, URL, owners, reports), and actions to open, share, copy or delete a file
- Drop Crowdin and translate the app directly in the repository across the 14 supported languages (matching Amber)

## Morganite 0.0.6

- Fix crash on startup when port 24242 is already used by another app: the error is now shown as a dialog and a notification on a new "Server errors" channel instead of killing the process
- New translations for Spanish, Brazilian Portuguese and Chinese

Download it with [Zapstore](https://zapstore.dev/apps/com.greenart7c3.morganite), [Obtainium](https://github.com/ImranR98/Obtainium) or download it directly in the [releases page](https://github.com/greenart7c3/Morganite/releases/tag/v0.0.6)

### Verifying the release

In order to verify the release, you'll need to have `gpg` or `gpg2` installed on your system. Once you've obtained a copy (and hopefully verified that as well), you'll first need to import the keys that have signed for this release if you haven't done so already:

``` bash
gpg --keyserver hkps://keys.openpgp.org --recv-keys 44F0AAEB77F373747E3D5444885822EED3A26A6D
```

Once you have his PGP key you can verify the release (assuming `manifest-v0.0.6.txt` and `manifest-v0.0.6.txt.sig` are in the current directory) with:

``` bash
gpg --verify manifest-v0.0.6.txt.sig manifest-v0.0.6.txt
```

That will verify the signature on the main manifest page which ensures integrity and authenticity of the binaries you've downloaded locally. Next, depending on your operating system you should then re-calculate the sha256 sum of the binary, and compare that with the following hashes:

``` bash
cat manifest-v0.0.6.txt
```

## Morganite 0.0.5

- Allow fetching blobs from .onion (Tor hidden service) Blossom servers
- Fix .onion blob fetch timeouts with Tor-aware timeouts and retries
- Honor Range requests on cache miss so video players can seek into uncached blobs
- Fill the cache from a background full download instead of ranged slices

Download it with [Zapstore](https://zapstore.dev/apps/com.greenart7c3.morganite), [Obtainium](https://github.com/ImranR98/Obtainium) or download it directly in the [releases page](https://github.com/greenart7c3/Morganite/releases/tag/v0.0.5)

### Verifying the release

In order to verify the release, you'll need to have `gpg` or `gpg2` installed on your system. Once you've obtained a copy (and hopefully verified that as well), you'll first need to import the keys that have signed for this release if you haven't done so already:

``` bash
gpg --keyserver hkps://keys.openpgp.org --recv-keys 44F0AAEB77F373747E3D5444885822EED3A26A6D
```

Once you have his PGP key you can verify the release (assuming `manifest-v0.0.5.txt` and `manifest-v0.0.5.txt.sig` are in the current directory) with:

``` bash
gpg --verify manifest-v0.0.5.txt.sig manifest-v0.0.5.txt
```

That will verify the signature on the main manifest page which ensures integrity and authenticity of the binaries you've downloaded locally. Next, depending on your operating system you should then re-calculate the sha256 sum of the binary, and compare that with the following hashes:

``` bash
cat manifest-v0.0.5.txt
```

## Morganite 0.0.4

- Verify blob hashes during download in a single pass before caching
- Track cache size incrementally to avoid directory rescans on every blob save
- Increase buffer sizes and move blocking network calls to I/O threads for better performance
- Reuse Tika instances for faster MIME-type detection
- Persist logs to a local Room database instead of logcat
- Expose logs as StateFlow for the log viewer
- Remove permission result logging in MainActivity
- Update deployment target selection state in IDE configuration

Download it with [Zapstore](https://zapstore.dev/apps/com.greenart7c3.morganite), [Obtainium](https://github.com/ImranR98/Obtainium) or download it directly in the [releases page](https://github.com/greenart7c3/Morganite/releases/tag/v0.0.4)

### Verifying the release

In order to verify the release, you'll need to have `gpg` or `gpg2` installed on your system. Once you've obtained a copy (and hopefully verified that as well), you'll first need to import the keys that have signed this release if you haven't done so already:

``` bash
gpg --keyserver hkps://keys.openpgp.org --recv-keys 44F0AAEB77F373747E3D5444885822EED3A26A6D
```

Once you have his PGP key you can verify the release (assuming `manifest-v0.0.4.txt` and `manifest-v0.0.4.txt.sig` are in the current directory) with:

``` bash
gpg --verify manifest-v0.0.4.txt.sig manifest-v0.0.4.txt
```

That will verify the signature on the main manifest page which ensures integrity and authenticity of the binaries you've downloaded locally. Next, depending on your operating system you should then re-calculate the sha256 sum of the binary, and compare that with the following hashes:

``` bash
cat manifest-v0.0.4.txt
```

## Morganite 0.0.3

- Start Tor on demand and stop it when idle to save battery
- Disconnect the nostr relay after author lookup to stop background drain
- Fix battery drain from an unfiltered logcat stream and leaked HTTP clients
- Release replaced OkHttp clients off the main thread
- Fetch the user's inbox relays before querying the blossom server list
- Download the blob on HEAD requests when it is not cached locally
- Add a clear storage button with a confirmation dialog
- Restore the client-side log filter so logs show again
- Update receiver registration to use ContextCompat

Download it with [Zapstore](https://zapstore.dev/apps/com.greenart7c3.morganite), [Obtainium](https://github.com/ImranR98/Obtainium) or download it directly in the [releases page](https://github.com/greenart7c3/Morganite/releases/tag/v0.0.3)

If you like my work consider making a [donation](https://greenart7c3.com)

### Verifying the release

In order to verify the release, you'll need to have `gpg` or `gpg2` installed on your system. Once you've obtained a copy (and hopefully verified that as well), you'll first need to import the keys that have signed this release if you haven't done so already:

``` bash
gpg --keyserver hkps://keys.openpgp.org --recv-keys 44F0AAEB77F373747E3D5444885822EED3A26A6D
```

Once you have his PGP key you can verify the release (assuming `manifest-v0.0.3.txt` and `manifest-v0.0.3.txt.sig` are in the current directory) with:

``` bash
gpg --verify manifest-v0.0.3.txt.sig manifest-v0.0.3.txt
```

You should see the following if the verification was successful:

``` bash
gpg: Signature made Fri 13 Sep 2024 08:06:52 AM -03
gpg:                using RSA key 44F0AAEB77F373747E3D5444885822EED3A26A6D
gpg: Good signature from "greenart7c3 <greenart7c3@proton.me>"
```

That will verify the signature on the main manifest page which ensures integrity and authenticity of the binaries you've downloaded locally. Next, depending on your operating system you should then re-calculate the sha256 sum of the binary, and compare that with the following hashes:

``` bash
cat manifest-v0.0.3.txt
```
