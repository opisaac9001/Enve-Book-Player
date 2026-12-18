# Third-Party Notices

Enve Book Player includes or depends on software, models, fonts, recordings, and brand assets owned by other parties. Those materials are excluded from the Enve license and remain under the terms listed below.

This inventory describes the repository state audited on 2026-08-08. Versions are taken from `Package.resolved`, package manifests, and vendored provenance files. Full license texts distributed inside vendored source directories remain authoritative.

## Swift package dependencies

| Component | Pinned version | License | Source and required notice |
|---|---:|---|---|
| CryptoSwift | 1.10.0 | zlib-style license | [krzyzanowskim/CryptoSwift](https://github.com/krzyzanowskim/CryptoSwift). Redistributed products must acknowledge Marcin Krzyzanowski as required by the package license. |
| DifferenceKit | 1.3.0 | Apache-2.0 | [ra1028/DifferenceKit](https://github.com/ra1028/DifferenceKit) |
| FluidAudio | revision `5390df9752c8fc583596018360c5fd70d6fa6c75` | Apache-2.0 | [FluidInference/FluidAudio](https://github.com/FluidInference/FluidAudio). Also contains the separately listed FastCluster, VBx, and NeMo text-processing components. |
| Fuzi, Readium fork | 4.0.0 | MIT | [readium/Fuzi](https://github.com/readium/Fuzi) |
| GCDWebServer, Readium fork | 4.0.1 | BSD-3-Clause | [readium/GCDWebServer](https://github.com/readium/GCDWebServer) |
| Google Cast iOS SDK | 4.8.6 | Google Cast SDK terms | Official dynamic binary from [Google Cast](https://developers.google.com/cast/docs/ios_sender), pinned by the local `LocalPackages/GoogleCast` wrapper. Governed by the [Google Cast SDK terms](https://developers.google.com/cast/docs/terms). Preserve its bundled open-source notices, including embedded GTMSessionFetcher components. |
| ONNX Runtime Objective-C | 1.24.2 | MIT | [microsoft/onnxruntime](https://github.com/microsoft/onnxruntime/tree/v1.24.2). Used by QuartzNet alignment and Kokoro CPU speech synthesis. Retain the runtime's license and third-party notices in binary distributions. |
| Pulse | 5.2.3 | MIT | [kean/Pulse](https://github.com/kean/Pulse) |
| PulseLogHandler | 5.1.0 | MIT | [kean/PulseLogHandler](https://github.com/kean/PulseLogHandler) |
| Readium Swift Toolkit | 3.11.0 | BSD-3-Clause | [readium/swift-toolkit](https://github.com/readium/swift-toolkit) |
| SQLite.swift | 0.16.0 | MIT | [stephencelis/SQLite.swift](https://github.com/stephencelis/SQLite.swift). Resolved by Readium; it is not linked into the currently selected Enve products. |
| SwiftLog | 1.13.2 | Apache-2.0 | [apple/swift-log](https://github.com/apple/swift-log). Its `NOTICE.txt`, including the SwiftNIO-derived lock acknowledgement, must be retained. |
| SwiftSoup | revision `83336847e47b2f499330c15426ad2fb180e72d9b` | MIT | [scinfu/SwiftSoup](https://github.com/scinfu/SwiftSoup) |
| Zip | 2.1.2 | MIT, with zlib-licensed minizip files | [marmelroy/Zip](https://github.com/marmelroy/Zip). Minizip carries copyrights for Gilles Vollant, Even Rouault, Mathias Svensson, Nathan Moinvaziri, Terry Thorsen, and Info-ZIP in its source headers. |
| ZIPFoundation, Readium fork | 3.0.1 | MIT | [readium/ZIPFoundation](https://github.com/readium/ZIPFoundation) |

The local StoryAlign ONNX Runtime package contains the Objective-C inference bindings from upstream revision b7fb7f7dea8a2469e6335d95a61b8f36d0dc83b2. The package includes the original 1.24.2 binary archive (SHA-256 `f7100a992d2a8135168c8afd831e6a58b465349101982aa58b3e11d36e600b54`), the MIT license and the runtime’s third-party notices.

AMSMB2 declares Swift Atomics 1.2 or newer for its test target, and Readium declares the Swift-DocC plugin for package documentation. Neither is linked into the shipping Enve products or pinned in the application `Package.resolved` file.

## Local and vendored source

| Component | Location | License | Notes |
|---|---|---|---|
| Liseur reader behavior | Adapted wide-content fitting; revision `1822c64b6a462e6d9285a1b43e2ec7448e4a7719` | MIT | Copyright 2026 chmouel. See `BuildSupport/Liseur/UPSTREAM.md` and `LICENSE.txt`. |
| AMSMB2 4.0.3 | `LocalPackages/AMSMB2/` | MIT wrapper combined with LGPL-2.1-or-later libsmb2 | Exact copy of [amosavian/AMSMB2](https://github.com/amosavian/AMSMB2) commit `1726aaaf7adf63d7d1d2a0c5d1b0e635028215c0`. See its `PROVENANCE.md`. |
| libsmb2 | `LocalPackages/AMSMB2/Dependencies/libsmb2/` | LGPL-2.1-or-later for `lib/` and `include/`; BSD-2-Clause for examples | Exact copy of [sahlberg/libsmb2](https://github.com/sahlberg/libsmb2) commit `aff9fa6ba9f41cfd3c15d184554601ec3f6d8d03`. The iOS app embeds it inside `AMSMB2.framework`. Binary distributors must preserve LGPL notices and provide the corresponding source and the practical ability to rebuild or relink with a modified compatible library. |
| StoryAlign | `LocalPackages/StoryAlign/` | MIT | Copyright 2025-2026 Rich Waters; portions copyright 2023 Shane Friedman. |
| Vendored ZIPFoundation | `LocalPackages/StoryAlign/VendoredZIPFoundation/` | MIT | Copyright 2017-2024 Thomas Zoechling. |
| RAR Swift adapter | `LocalPackages/UnrarKit/` | Project-local adapter with retained BSD-style UnrarKit notice | `Package.swift` and `RARArchive.swift` are Enve-local code rather than a vendored abbeycode/UnrarKit revision. See its `PROVENANCE.md`. |
| UnRAR source 6.1.7, API 6.12 | `LocalPackages/UnrarKit/Sources/unrar-lib/` | UnRAR freeware license | Exact copy of the 147 portable source files in RARLAB archive `unrarsrc-6.1.7.tar.gz`, SHA-256 `de75b6136958173fdfc530d38a0145b72342cf0d3842bf7bb120d336602d88ed`, dated 2022-05-04. RARLAB distributes source archives rather than an authoritative Git history, so no commit applies. Copyright Alexander Roshal. It may be used for archive extraction but not to recreate the proprietary RAR compression algorithm. Modified redistribution must retain the paragraph required by `LocalPackages/UnrarKit/license.txt`. |
| Foliate JS | `ThirdParty/foliate-js/` | MIT | [johnfactotum/foliate-js](https://github.com/johnfactotum/foliate-js), commit `6b11e1744346f60504b727984f7d42f0fef3ab54`. The pinned source remains available for reference. |
| fflate | Foliate vendor directory | MIT | Copyright Arjun Barrett. [License](../android/BuildSupport/FoliateRuntime/fflate-LICENSE.txt). |
| zip.js | Foliate vendor directory | BSD-3-Clause | [gildas-lormeau/zip.js](https://github.com/gildas-lormeau/zip.js), version 2.7.52. [License](../android/BuildSupport/FoliateRuntime/zip.js-LICENSE.txt). |
| PDF.js | Foliate vendored source | Apache-2.0 | Copyright 2024 Mozilla Foundation. The PDF.js runtime files retain their license headers. |
| Adobe CMaps | Foliate vendored source | BSD-3-Clause-style terms | Copyright 1990-2009 Adobe Systems Incorporated. See `ThirdParty/foliate-js/vendor/pdfjs/cmaps/LICENSE`. |
| Foxit PDF standard fonts | Foliate vendored source | BSD-3-Clause | Copyright 2014 PDFium Authors. See `LICENSE_FOXIT`. |
| Liberation Sans fonts | Foliate vendored source | SIL Open Font License 1.1 | Copyright 2010 Google Corporation and 2012 Red Hat, Inc. Reserved font names apply. See `LICENSE_LIBERATION`. |
| Accessible DfA font | Readium resource bundle | SIL Open Font License 1.1 | Copyright Orange 2015, reserved font name Accessible-Dfa. The license is present in the Readium resource bundle. |
| IA Writer Duospace / IBM Plex-derived font | Readium resource bundle | SIL Open Font License 1.1 and Apache-2.0 portions | Copyright 2017 IBM. The license is present in the Readium resource bundle. |

## Word frequency data

The reader uses six tables adapted from [wordfreq 3.1.1](https://pypi.org/project/wordfreq/3.1.1/) by Robyn Speer and contributors. The tables contain hashed word keys and Zipf scores for English, Finnish, French, German, Spanish and Swedish. They retain the [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) license. The [credits](enve/Resources/ReadingFrequencyCredits.txt) list the original sources and attribution.

The [table generator](scripts/build-reading-frequencies.py) verifies the source wheel before conversion. Both apps ship the same tables.

## FluidAudio binary and model components

FluidAudio contains a prebuilt `NemoTextProcessing.xcframework` from [FluidInference/text-processing-rs](https://github.com/FluidInference/text-processing-rs) v0.3.0. The binary and its bundled grammars include Apache-2.0, MIT, or dual MIT/Apache-2.0 components, including NVIDIA NeMo Text Processing, rustfst, flate2, and their Rust dependency graph. FluidAudio also includes FastCluster under BSD-2-Clause-style terms and VBx under Apache-2.0. The source package's `ThirdPartyLicenses/` directory is the authoritative inventory.

Enve does not bundle the large TTS model weights in its source repository or application binary. Users may download these at runtime:

- [Kokoro 82M Core ML](https://huggingface.co/FluidInference/kokoro-82m-coreml), Apache-2.0.
- [Kokoro 82M v1.0 ONNX](https://huggingface.co/onnx-community/Kokoro-82M-v1.0-ONNX/tree/1939ad2a8e416c0acfeecc08a694d14ef25f2231), Apache-2.0. iOS 26.4 and later use the quantized CPU graph, its tokenizer and four English voice packs from this pinned revision. Model files are verified against their recorded SHA-256 digests before installation. The pronunciation frontend continues to use FluidAudio's English lexicon and separate G2P assets.
- [Pocket TTS](https://huggingface.co/kyutai/pocket-tts) by Kyutai, [Core ML conversion](https://huggingface.co/FluidInference/pocket-tts-coreml/tree/c2e998e269e4d4b51f74061faddb8450cd8f9a9a/v2.1/english) by FluidInference, and [the voice of Alba MacKenna](https://huggingface.co/kyutai/tts-voices#alba-mackenna). The downloadable pack and voice are licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
- [Supertonic 3 Core ML](https://huggingface.co/FluidInference/supertonic-3-coreml/tree/2b5b939dfa1bca362c5212dcafeb8aadde90b1bc), derived from Supertone’s Supertonic 3. The downloadable models and voice styles are subject to the [OpenRAIL-M license and use restrictions](https://huggingface.co/Supertone/supertonic-3/blob/main/LICENSE).

Downloading or redistributing a model creates obligations separate from distributing the Enve source. A binary release must show the applicable model license and use restrictions before or with the model download.

## Gradium Phonon narration

Enve bundles the single-threaded SIMD WebAssembly module and JavaScript bindings from [phonon-tts 0.7.0](https://www.npmjs.com/package/phonon-tts/v/0.7.0), built from [xn-ptts v0.7.0](https://github.com/gradium-ai/xn-ptts/tree/v0.7.0). Enve uses the Apache-2.0 option and retains the dependency notices in `enve/Resources/Phonon/`. The local adapter serves only the runtime and verified model files to WebKit.

On iOS 18 and later, readers may download [Phonon 31m English](https://huggingface.co/gradium/phonon-31m-en/tree/92741c5b07d085ff840e26fea8ce43110b87852f) and the Hugh and Spencer embeddings from the [Gradium voice catalog](https://huggingface.co/gradium/phonon-voices/tree/da6c9ec0d47be8df5c87c730a3aa97187f3229c3), both Apache-2.0. Model weights are downloaded separately and verified against SHA-256 digests.

## QuartzNet alignment model

The optional StoryAlign CTC engine downloads a pinned English QuartzNet ONNX checkpoint from Storyteller's model registry (project `67994333`, version `3023100`). The model SHA-256 is `3a4cf199c53475ae752694bb65989c05755bf6920d8ac8aaf51581a1021bdf2c`. Model weights are not included in this repository.

The exact exported checkpoint's license and downstream download/distribution requirements remain unconfirmed. Storyteller's source license and ONNX Runtime's MIT license do not establish the weights' license. Confirm the checkpoint's provenance and applicable terms, retain the required notices, and present any required terms with the download before releasing this engine.

## Bundled ambient recordings

The four ambient recordings under `enve/Resources/AmbientAudio/` are published under CC0 or an equivalent public-domain dedication by BigSoundBank / La Sonotheque. Attribution is not required, but is retained here for provenance.

| Bundled file | Recording | Author | Source |
|---|---|---|---|
| `ambient-rainfall.mp3` | Rain Under an Umbrella, sound 2679 | Pierre SIBANARCO | [BigSoundBank](https://bigsoundbank.com/rain-under-an-umbrella-s2679.html) |
| `ambient-fireplace.mp3` | Fireplace #5, sound 2857 | Joseph SARDIN | [BigSoundBank](https://bigsoundbank.com/fireplace-5-s2857.html) |
| `ambient-rainforest.mp3` | Forest, sound 0100 | Joseph SARDIN | [BigSoundBank](https://bigsoundbank.com/forest-s0100.html) |
| `ambient-ocean-waves.mp3` | Sea: Waves, sound 0266 | DenisChardonnet | [BigSoundBank](https://bigsoundbank.com/sea-waves-s0266.html) |

## Provider names and logos

Provider names and logos identify compatibility only. They do not imply sponsorship, partnership, or endorsement. All provider names and marks belong to their respective owners.

- Plex, the Plex Play logo, and Plex Media Server are trademarks of Plex and are used subject to the [Plex trademark guidelines](https://www.plex.tv/about/privacy-legal/plex-trademarks-and-guidelines/).
- The Komga icon is based on an icon by Freepik from Flaticon, as credited by the [Komga project](https://github.com/gotson/komga).
- Audiobookshelf, BookOrbit, Silo, Storyteller, Grimmory, Jellyfin, Kavita, Komga, Emby, Premiumize, Real-Debrid, TorBox, OPDS, and WebDAV names and logos are property of their respective owners.

The maintainer has confirmed that the bundled provider images are authorized for their current referential use in Enve. The detailed provenance and usage notes for each image are maintained in `docs/legal/THIRD_PARTY_AUDIT.md`. Redistribution must preserve the compatibility-only context, attribution, and no-endorsement statement.

## Distribution reminder

The public source repository is not itself a complete binary-distribution compliance package. Before distributing an app binary, the distributor must:

1. Bundle the complete required license and notice texts for every compiled dependency.
2. Make those notices reasonably accessible to users.
3. Fulfil LGPL source, modification, rebuilding, and relinking requirements for the exact distributed AMSMB2/libsmb2 build.
4. Present model license terms when optional model weights are downloaded.
5. Keep provider logos limited to their authorized identification and compatibility context, with applicable attribution and no suggestion of endorsement.
6. Preserve third-party license files in source archives and identify modifications where a license requires it.

## Mbed TLS

Settings pairing uses P-256 EC J-PAKE from Mbed TLS 3.6.8 under Apache-2.0. See the [license](LocalPackages/SettingsPairing/Sources/CSettingsPairing/mbedtls/LICENSE) and [upstream revision](LocalPackages/SettingsPairing/Sources/CSettingsPairing/mbedtls/UPSTREAM.txt).
