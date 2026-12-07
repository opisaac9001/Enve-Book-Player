# Vendored browser libraries

The web reader ships these third-party files unmodified. They are byte-for-byte copies of files under `ThirdParty/foliate-js/`
in this repository, which pins [johnfactotum/foliate-js](https://github.com/johnfactotum/foliate-js) at commit
`6b11e1744346f60504b727984f7d42f0fef3ab54`. `test/reader.test.mjs` compares the Foliate copies with that source and checks
that every checksum below is current.

To refresh a copy, replace it from the same pinned source and update its checksum. Do not edit the files in place.

## Foliate (MIT, `foliate/LICENSE.txt`, copyright 2022 John Factotum)

Foliate is the EPUB engine of the reader at `/reader/`.

| Path | Role | SHA-256 |
| --- | --- | --- |
| `foliate/view.js` | `<foliate-view>`: opens a book, navigation, progress, CFIs | `6619d5e9278a95bd5687938d2f3dee95cccc7ccee4c7e404d6924866403ce11e` |
| `foliate/epub.js` | EPUB package, spine, table of contents, resource loading | `559b201e531db41557a1376d8502d244ce4fbce2c00d3475ec938e362fef7592` |
| `foliate/epubcfi.js` | EPUB Canonical Fragment Identifiers | `0fdd0e1a2041255e4d60bcc8cad4c3293cbd4d8cb4fdecbc24435e0d4195662d` |
| `foliate/progress.js` | section and table-of-contents progress | `544f5e90babc0cb31c5caf971a5f06dd6249ec06600cb62f672fa7179811fde1` |
| `foliate/overlayer.js` | annotation overlay used by the view | `d3d3396e3083277ccbd4f17c407621159b22a407107e43ce75ca3014578094fb` |
| `foliate/text-walker.js` | text traversal used by the view | `ab2206caebec94313abdf58fa0c10db50855208611a2770333c853032dba7e59` |
| `foliate/paginator.js` | reflowable pagination and scrolling | `51cec81572d5d182e231fe68ce9c3b5489a0976b36172060516336ba893565ea` |
| `foliate/fixed-layout.js` | fixed-layout (pre-paginated) rendering | `7aee1d15d8e0479b8a6c59a20304b250dafc4c7dc158147a2b2c6bed9e180b4c` |

Foliate's other format readers (MOBI, FB2, comic archives), its dictionary, search, text-to-speech and OPDS modules are not
shipped. `view.js` refers to them only from code paths the reader never calls: the reader builds Foliate's `EPUB` object
itself and passes it to the view.

## zip.js and PDF.js

| Path | Upstream | Version | License | SHA-256 |
| --- | --- | --- | --- | --- |
| `zipjs/zip.js` | [gildas-lormeau/zip.js](https://github.com/gildas-lormeau/zip.js), `zip-no-worker-inflate` build as vendored by Foliate | 2.7.52 | BSD-3-Clause, `zipjs/LICENSE.txt` | `983ce42f4461c9d718c7f84cdce43dedb8215e1dbb3ce0f60008e315f5351269` |
| `pdfjs/pdf.mjs` | [mozilla/pdf.js](https://github.com/mozilla/pdf.js), `pdfjs-dist` as vendored by Foliate | 4.7.76 (build `8b73b828b`) | Apache-2.0, `pdfjs/LICENSE.txt` | `a61b937e4b39edb9d10adeace5011361ee877e6aaab53d0c964c4b586178b589` |
| `pdfjs/pdf.worker.mjs` | same | 4.7.76 | Apache-2.0 | `eb69f338a90aef4a8d6b21608c60c9b9f2169a2bb6d56d423a479a127df1bc12` |
| `pdfjs/text_layer_builder.css` | same | 4.7.76 | Apache-2.0 | `0deb4eb6a2b522646acbc43927e7d2a8b3ed6cfe30f77ba747ff2551b3e1b5e9` |
| `pdfjs/cmaps/` (169 files) | Adobe CMap resources distributed with `pdfjs-dist` | 4.7.76 | BSD-3-Clause-style, `pdfjs/cmaps/LICENSE` | `f4adb2fa441dbc7143dadebc93ab95e75b6ac4ac2ba13f97b9bf3bc8299cdfe2` (files concatenated in byte-sorted name order) |
| `pdfjs/standard_fonts/` (16 files) | Foxit and Liberation fonts distributed with `pdfjs-dist` | 4.7.76 | BSD-3-Clause (`LICENSE_FOXIT`), SIL OFL 1.1 (`LICENSE_LIBERATION`) | `25019472d94cabb35a655ed4dd5c18ee368bbf1304f970beefe21c8d0249b8ce` (files concatenated in byte-sorted name order) |

The zip.js build contains an inflate implementation that upstream describes as derived from JZlib (JCraft, Inc.), itself
based on zlib (Jean-loup Gailly and Mark Adler). The minified build carries no per-file headers, so the upstream source
files at tag `v2.7.52` remain the reference for those notices.

## How the reader uses them

Foliate's own guidance is that e-book content must never be shown without a Content Security Policy, because its frames use
`sandbox="allow-same-origin allow-scripts"` as a WebKit workaround and so do not isolate a book by themselves. The reader
therefore keeps three boundaries of its own around the unmodified engine:

- **Before Foliate.** Foliate is given a loader (`reader/foliate-book.mjs`), never the file. The loader reads the archive within
  fixed limits (`reader/archive.mjs`), parses every XML file with a strict pure-JavaScript reader (`reader/xml.mjs`) and returns
  only re-serialised package files, sanitised chapters (`reader/sanitize.mjs`), filtered stylesheets (`reader/css.mjs`), bitmap
  pictures recognised by signature, and fonts. Chapters are always returned as well-formed XHTML, so Foliate's fallback to the
  forgiving HTML parser for malformed chapters is never taken.
- **Around each chapter.** Every chapter document carries its own `Content-Security-Policy` with `script-src 'none'`,
  `connect-src 'none'`, `form-action 'none'` and only `blob:` pictures, fonts and styles.
- **Around the page.** `/reader/` is served with a policy that allows scripts only from this origin: no inline script, no
  `eval`, no `blob:` script and no WebAssembly compilation. Inline *styles* are allowed on that page alone because Foliate
  builds its layout with them. Every other page keeps the stricter application policy. The reader page uses
  `frame-ancestors 'self'` where every other page uses `'none'`: a chapter is a `blob:` document that inherits the reader
  page's policy, and its only ancestor is the reader page, so `'none'` makes Safari refuse to display it. `'self'` still
  forbids any other site from framing the reader.

What this deliberately leaves out of EPUBs: scripts; SVG documents and inline SVG drawings (bitmap pictures wrapped in SVG are
kept); audio, video and media overlays; links that leave the book (shown as plain text); remote resources of any kind; and
chapters that are not well-formed XHTML, which are replaced by a short notice.

- zip.js only lists and inflates EPUB entries, inside the limits above.
- PDF.js renders pages to a canvas and a text layer with `isEvalSupported: false`. The reader never builds the annotation
  layer, so links, form fields and document actions are not created, and the PDF scripting sandbox is not shipped.
- Because the policy forbids WebAssembly compilation, PDF.js cannot start its JPEG 2000 decoder; images in that one format
  are left blank while the rest of the page renders.
- The source-map files (`*.map`) and `annotation_layer_builder.css` from the pinned source are intentionally not copied.
