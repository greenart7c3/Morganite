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

- [x] [BUD-01](https://github.com/hzrd149/blossom/blob/master/buds/01.md) `GET /<sha256>` and `HEAD /<sha256>` (public reads, Range requests), CORS, and `OPTIONS` feature discovery (`Allow`, 405 for unsupported methods)
- [x] [BUD-02](https://github.com/hzrd149/blossom/blob/master/buds/02.md) `PUT /upload` (`201 Created` for new blobs, `200 OK` for existing ones)
- [x] [BUD-03](https://github.com/hzrd149/blossom/blob/master/buds/03.md) author server lists (`kind:10063`) for `as` hints
- [x] [BUD-04](https://github.com/hzrd149/blossom/blob/master/buds/04.md) `PUT /mirror` (legacy)
- [x] [BUD-05](https://github.com/hzrd149/blossom/blob/master/buds/05.md) `PUT /media` and `HEAD /media` (stored as-is, no optimisation)
- [x] [BUD-06](https://github.com/hzrd149/blossom/blob/master/buds/06.md) `HEAD /upload`
- [ ] [BUD-07](https://github.com/hzrd149/blossom/blob/master/buds/07.md) payments (not offered)
- [x] [BUD-08](https://github.com/hzrd149/blossom/blob/master/buds/08.md) `nip94` tags in blob descriptors
- [x] [BUD-09](https://github.com/hzrd149/blossom/blob/master/buds/09.md) `PUT /report`
- [x] [BUD-10](https://github.com/hzrd149/blossom/blob/master/buds/10.md) `blossom:` URIs as mirror sources
- [x] [BUD-11](https://github.com/hzrd149/blossom/blob/master/buds/11.md) kind 24242 authorization tokens
- [x] [BUD-12](https://github.com/hzrd149/blossom/blob/master/buds/12.md) `GET /list/<pubkey>` (`cursor`/`limit` paging) and `DELETE /<sha256>`
- [x] [BUD-13](https://github.com/hzrd149/blossom/blob/master/buds/13.md) `PUT /<sha256>` uploads and `POST /<sha256>` mirroring
- [x] Uploads are stored separately from the cache and are never pruned
- [x] Uploads and mirrors are restricted to the public keys you allowlist (kind 24242 authorization events)

Blobs that are missing from both stores are still fetched through the cache's BUD-10
`xs`/`as` hints, so a client can ask the server for any blob it can find elsewhere.

## Blossom server

The server listens on `24243` next to the cache on `24242`. To let someone upload:

1. Turn on "Serve uploads from this device".
2. Add their public key (`npub` or hex) to the allowlist.
3. If the device is reachable through a tunnel or reverse proxy, set the public URL so
   returned blob descriptors point at the right address.

Without a public URL the server answers with the address the request came in on. When
the public URL is set, authorization events whose `server` tag names it are accepted
even if the proxy rewrites the `Host` header.

Uploads live in `files/uploads` and are kept until their owner deletes them. A blob
uploaded by several keys stays until the last one deletes it. Owners can delete their
blobs even after being removed from the allowlist.

Authorization tokens must have a `created_at` in the past (no clock skew is tolerated,
as BUD-11 requires). Mirroring (`PUT /mirror`, `POST /<sha256>`) refuses to fetch from
this device or the local network, including after DNS resolution and on redirects. Plain
`http://` sources are only reachable for `.onion` hosts, as Android's network security
policy blocks other cleartext traffic.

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

## Translations

Translations are maintained directly in the repository under `app/src/main/res/values-<locale>/strings.xml` for the same 14 languages supported by Amber (`de`, `en-rGB`, `es`, `fr`, `in`, `it`, `ja`, `ko`, `pt-rBR`, `ru`, `th`, `tr`, `vi`, `zh`), plus default English in `app/src/main/res/values/strings.xml`.

- To improve a translation, edit the locale's `strings.xml` and open a PR.
- When adding or changing an English string in `app/src/main/res/values/strings.xml`, update every supported `values-<locale>/strings.xml` file in the same change. Follow Android XML escaping rules (`\'` for apostrophes, `&amp;`/`&lt;` for XML entities) and preserve positional format placeholders (`%1$s`, `%1$d`, `%2$s`).

# Contributors

<a align="center" href="https://github.com/greenart7c3/Morganite/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=greenart7c3/Morganite" />
</a>
