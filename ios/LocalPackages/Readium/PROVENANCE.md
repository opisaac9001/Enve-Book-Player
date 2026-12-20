# Readium archive support

`Toolkit` pins [Readium Swift Toolkit 3.11.0](https://github.com/readium/swift-toolkit/tree/d82f44f4f05d87add9e22a8b75abbd61dce745dd) as a submodule. The local manifest builds the four products Enve uses from those unmodified sources. Keep the resource declarations in sync with the upstream manifest when updating Readium.

Readium uses the Minizip C module for random access to local publications. Its upstream manifest obtains that module through the Swift Zip product. Enve builds only the C reader and uses ReadiumZIPFoundation for extraction through `ImportLimits`. This removes the Swift extractor affected by [GHSA-g454-wj9r-jpg4](https://github.com/advisories/GHSA-g454-wj9r-jpg4).

The files `ioapi.c`, `unzip.c`, `include/ioapi.h` and `include/unzip.h` come from [Zip 2.1.2, Zip/minizip](https://github.com/marmelroy/Zip/tree/67fa55813b9e7b3b9acee9c0ae501def28746d76/Zip/minizip). The local umbrella header exposes only the reader. The target links the system zlib and disables Minizip password support. See the source headers, `Minizip/LICENSE` and `Toolkit/LICENSE` for attribution and license terms.

One source change in `unzip.c` keeps the CRC table initialization under the same `NOUNCRYPT` guard as the field declaration. No ZIP writer or password implementation is built.
