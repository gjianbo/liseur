# Offline Markdown assets

| Package | Version | Origin | Licence |
| --- | --- | --- | --- |
| mermaid | 11.12.2 | npm, `dist/mermaid.min.js` | MIT |
| katex | 0.16.47 | npm, `dist/katex.min.*` | MIT |
| KaTeX fonts | 0.16.47 release | npm katex, `dist/fonts/*.woff2` | [SIL OFL 1.1](https://github.com/KaTeX/KaTeX/issues/339) |
| @highlightjs/cdn-assets | 11.11.1 | npm, `highlight.min.js` and GitHub styles | BSD 3-Clause |

Licence texts from the release archives are in `licenses/`. KaTeX CSS is
restricted to WOFF2, which the Android WebView supports. All three renderers,
their styles and fonts are loaded through the Markdown WebView's local HTTPS
origin. The renderer never fetches scripts or images from external sites.

The importer stores Mermaid fences as language-tagged code and TeX as escaped
inline or display markers in chapter HTML. The WebView renders the markers at
read time.
