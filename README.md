# Morganite: Local Blossom Cache and Server for Android

Morganite is a Local Blossom Cache and Blossom Server for Android

# Current Features

Local cache (port `24242`):

- [x] Health check endpoint `HEAD /`
- [x] Blob Retrieval `GET` and `HEAD`
- [x] Range Requests
- [x] Proxy Hints `xs=<server>` and `as=<pubkey>`
- [x] LRU Cache (When the app reaches 1GB it prunes the least used blobs until 850MB)

More on how this works in the [Blossom repo](https://github.com/hzrd149/blossom/blob/master/implementations/local-blossom-cache.md)

Blossom server (port `24243`):

- [x] [BUD-01](https://github.com/hzrd149/blossom/blob/master/buds/01.md) `GET /<sha256>` and `HEAD /<sha256>` (public reads, Range requests)
- [x] [BUD-02](https://github.com/hzrd149/blossom/blob/master/buds/02.md) `PUT /upload` and `GET /list/<pubkey>`
- [x] [BUD-04](https://github.com/hzrd149/blossom/blob/master/buds/04.md) `PUT /mirror`
- [x] [BUD-05](https://github.com/hzrd149/blossom/blob/master/buds/05.md) `PUT /media` (stored as-is)
- [x] [BUD-06](https://github.com/hzrd149/blossom/blob/master/buds/06.md) `HEAD /upload`
- [x] [BUD-09](https://github.com/hzrd149/blossom/blob/master/buds/09.md) `PUT /report`
- [x] `DELETE /<sha256>`
- [x] Uploads are stored separately from the cache and are never pruned
- [x] Writes are restricted to the public keys you allowlist (kind 24242 authorization events)

Blobs that are missing from both stores are still fetched through the cache's BUD-10
`xs`/`as` hints, so a client can ask the server for any blob it can find elsewhere.

## Blossom server

The server listens on `24243` next to the cache on `24242`. To let someone upload:

1. Turn on "Serve uploads from this device".
2. Add their public key (`npub` or hex) to the allowlist.
3. If the device is reachable through a tunnel or reverse proxy, set the public URL so
   returned blob descriptors point at the right address.

Without a public URL the server answers with the address the request came in on.

Uploads live in `files/uploads` and are kept until their owner deletes them. A blob
uploaded by several keys stays until the last one deletes it.

# Download

[<img src="https://github.com/greenart7c3/Amber/blob/master/assets/zapstore.svg"
alt="Get it on Zap Store"
height="70">](https://zapstore.dev/apps/naddr1qvzqqqr7pvpzqateqake4lc2fn77lflzq30jfpk8uhvtccalc66989er8cdmljceqqvkxmmd9enhyet9deshyaphvvejumt0wfnkzmnfw3jsul8nrx)
[<img src="https://github.com/greenart7c3/Amber/blob/master/assets/obtainium.png"
alt="Get it on Obtaininum"
height="70">](https://github.com/ImranR98/Obtainium)
[<img src="https://github.com/machiav3lli/oandbackupx/raw/034b226cea5c1b30eb4f6a6f313e4dadcbb0ece4/badge_github.png" alt="Get it on GitHub"
height="70">](https://github.com/greenart7c3/Citrine/releases)

# Contributing

[Issues](https://github.com/greenart7c3/Morganite/issues) and [pull requests](https://github.com/greenart7c3/Morganite/pulls) are very welcome.

# Contributors

<a align="center" href="https://github.com/greenart7c3/Morganite/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=greenart7c3/Morganite" />
</a>
