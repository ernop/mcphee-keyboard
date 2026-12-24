# Handwritten PNG & AI Image Output

McPhee Keyboard provides two explicit, first-class output methods for turning McPhee-proofread text into crisp PNG images directly from the keyboard (`McP` panel → `PNG` tab), from Full-Screen Writer (`WritingComposerActivity` → `PNG` button), from Settings (`PNG Studio`), or via Android `ACTION_SEND` text shares.

## 1. Local On-Device Phone Output (`LocalHandwritingRenderer`)

- **100% offline, deterministic, card-filling photorealistic rendering:** Uses exact binary-search font scaling (`HandwritingLayoutPlanner`) so short, medium, and long notes all scale up cleanly to fill the chosen output card without dropping or splitting normal words. Bundles eight open-source (SIL OFL 1.1 / Apache 2.0) handwriting typefaces in `app/src/main/assets/fonts/` (`LICENSES.txt`):
  - `Natural Pen` (default, strong `Caveat-Variable.ttf` at `wght=680` with OpenType contextual alternates and live pressure buckets)
  - `Fountain Script` (`DancingScript-Bold.otf`)
  - `Vintage Cursive` (`Satisfy-Regular.ttf`)
  - `Notebook Pen` (`EduTASBeginner.ttf` at `wght=640`)
  - `Bold Marker` (`Kalam-Bold.ttf`)
  - `Brush Pen` (`KaushanScript-Regular.otf`)
  - `Hand Print` (`PatrickHand-Regular.ttf`)
  - `Book Italic` (`EBGaramond12-Italic.otf`)
- **Photorealistic paper, lighting & ink:** Multi-octave procedural cotton-rag paper texture, natural upper-left daylight wash, optical `BlurMaskFilter` drop shadows on tactile studio surfaces (`Sunlit Cotton`, `Ruled Notebook`, `Index Card`, `Dot Grid`, `Warm Parchment`, plus full-bleed `Clean White` for printing), vertical fountain-pen ink-pooling gradients (`Iron-Gall`, `Sumi Black`, `Oxford Blue`, `Walnut Sepia`, `Forest Ink`), and strong `FILL_AND_STROKE` nib richness.
- **Persistent Default Card Size:** Six selectable card sizes (`Note 4:3` default at 1440×1080, `Square 1:1`, `Card 3:4`, `4x6 Print` 1800×1200 @ 300 DPI, `Tall 9:16`, and snug `Auto Fit`), persisted in `settings.json` and preserved across style presets in the keyboard `PNG` tab, PNG Studio, and Settings.
- **Six 1-tap presets:** `Fountain Letter`, `Vintage Cursive`, `Notebook Pen`, `Bold Script`, `Marker Card`, and `Brush Washi`.

## 2. Multi-Provider AI Image Clients (`ImageProviderClient`)

Proper fail-closed Kotlin clients matching MultiImageClient's verified provider wire contracts, auth headers, model slugs, and prompt limits:

- **Google Nano Banana (`GOOGLE_GEMINI`):** `POST /v1beta/models/{model}:generateContent` with `x-goog-api-key`, `responseModalities = ["IMAGE"]`, uppercase `imageSize` (`1K`/`2K`/`4K`, plus `8K` on `gemini-nano-banana-3` only), `thinkingConfig.thinkingLevel` (`MINIMAL`/`MEDIUM`/`HIGH`; omitted on `gemini-3-pro-image`, never `thinkingBudget`), and skips response parts with `thought == true`. Models: `gemini-nano-banana-3`, `gemini-nano-banana-2.1`, `gemini-3-pro-image`.
- **OpenAI GPT Image (`OPENAI_GPT_IMAGE`):** `POST /v1/images/generations` with `Authorization: Bearer`, canonical multiples-of-16 sizes `< 3840`, `xhigh`/`max` restricted to `gpt-image-2.5*`/`2.6*`, `32,000` char limit, never sends `input_fidelity`. Models: `gpt-image-2.6-sunburst`, `gpt-image-2.6-flare`, `gpt-image-2.5-sunburst`, `gpt-image-2.5-flare`, `gpt-image-2`.
- **xAI Grok API (`XAI_GROK`):** `POST /v1/images/generations` with `Authorization: Bearer`, `aspect_ratio`, lowercase `resolution` (`1k`/`2k`), `quality` on `grok-imagine-image-2.0` only, never sends `size` or `style`. Models: `grok-imagine-image-2.0`, `grok-imagine-image`.
- **Ideogram (`IDEOGRAM`):** `Api-Key` header + `multipart/form-data` to `/v2/image/generate/ideogram-4-6`, `/v2/image/generate/ideogram-4-5` (strict `IDEOGRAM_V45_TEXT_SIZES`), or `/v1/ideogram-v3/generate` (`WxH` aspect ratio, `magic_prompt = OFF`), enforcing `10,000` char limit on 4.5/4.6 and failing closed when `is_image_safe == false`.
- **Recraft (`RECRAFT`):** `POST /v1/images/generations` with `Authorization: Bearer`, omitting V2/V3 `style`/`substyle`/`artistic_level` fields on V4/V4.1 models. Models: `recraftv4_1_pro`, `recraftv4_1`, `recraftv4_pro`, `recraftv4`, `recraftv3`.
- **BFL FLUX (`BFL_FLUX`):** `POST /v1/{model}` with `x-key`, strict OpenAPI fields on `flux-3-image`/`flux-3-image-klein`, async `polling_url` polling validated to trusted `*.bfl.ai` HTTPS hosts before sending `x-key`. Models: `flux-3-image`, `flux-3-image-klein`, `flux-2-max`, `flux-2-pro`, `flux-2-flex`.

## 3. Editable Outer Prompts & Security Boundaries

- **Multiple editable outer prompts (`ImagePromptPreset`):** Stored under `imageGen.prompts` in `filesDir/settings.json` (`settings.example.json` checked in, pushable from PC via `scripts/push-llm-settings.sh`). Uses `{{input}}` verbatim substitution, configurable default aspect ratio, and optional preferred provider. Ships with 8 default designs (`Fountain Letter`, `Index Card`, `Dot-Grid Notebook`, `Sumi Brush`, `Vintage Postcard`, `Architect Vellum`, `Gallery Italic`, `Chalkboard`) and full Add/Edit/Delete/Reset UI in both `SettingsActivity` and `HandwritingOutputActivity`.
- **Security & delivery:** Per-provider API keys stored separately in `imageGen.apiKeysByProvider` (`0600` CE app-private storage, excluded from backups), 3xx redirects blocked on authenticated calls, CDN image downloads never carry provider API keys, returned rasters sniffed by magic bytes and normalized to PNG under a 134 MP guard (`PngStorageHelper`), and emitted via `InputConnectionCompat.commitContent` (`FileProvider` path `handwriting_pngs/`), clipboard + Paste History, `ACTION_SEND`, or `MediaStore` (`Pictures/McPheeNotes/`). The Studio and the keyboard's `PNG` tab keep a local preview in memory and store a file only for a picture that is sent, copied, saved or shared. An AI picture is shown and then stored at once; on full storage it stays on screen and a notice says that it is not stored.
