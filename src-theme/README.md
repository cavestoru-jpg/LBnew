# LiquidBounce Default Theme

This repository contains the source code for the LiquidBounce Default Theme, built using [Svelte](https://svelte.dev/). 
It is intended for development, customization, and distribution through the LiquidBounce theme system and marketplace.

---

## Getting Started with a Custom Theme

If you want to create your own LiquidBounce theme, the recommended starting point is to **fork the official default theme repository**:

https://github.com/CCBlueX/LiquidBounce-Theme

Forking this repository gives you a fully working baseline with proper project structure, build configuration, and marketplace integration already set up. From there, you can modify the UI, styles, and components to create your own custom theme while staying compatible with LiquidBounce’s theming system.

---

## Skins

A **skin** is a second theme built from this same source tree. It is a pure stylesheet
layer — no markup, no runtime code, no client API of its own — so a skin works against any
LiquidBounce build that serves the documented theme contract, including upstream.

```
src/skins/<name>/     stylesheet layer
themes/<name>/        metadata.json, plus any assets that override public/
```

Selecting a skin is done with Vite's `--mode`:

```bash
npm run build            # stock theme        -> dist/
npm run build:glacier    # Glacier skin       -> dist-glacier/
npm run dev:glacier      # dev server, skinned
```

The build stamps `data-skin="<name>"` onto `<html>` and every rule in the skin is gated on
that attribute, so an unskinned build emits no skin CSS at all — `npm run build` produces
exactly what it produced before any skin existed.

### Glacier

Frosted-glass skin. Translucent panes over the game, lit top rims, ink-tinted cast shadows,
fine grain, and an ice-blue accent.

Two constraints shaped it, both worth knowing before editing:

* **The accent and tint are the user's, not the skin's.** The client writes
  `--accent-color` and `--surface-color` as inline styles on `<html>` at runtime. Inline
  styles outrank any stylesheet, so those two are never restated in the skin — the entire
  palette is derived from them with `color-mix`, and the whole theme re-tunes itself when
  the player changes Accent or Tint.
* **`backdrop-filter` is nearly absent, deliberately.** The theme renders into a
  transparent surface composited over the game, so no part of the world exists inside the
  page. Blur can only ever see other in-page pixels, and behind a ClickGUI panel that is a
  flat scrim — blurring a flat colour returns the same flat colour. The depth therefore
  comes from alpha, edges and shadow. Blur is used only on modals, dropdowns, the search
  panel and module descriptions, where genuinely non-uniform content sits behind.

The HUD is tuned separately from the menus: no blur, no tiled texture, no cast shadows, and
a text shadow on every readout, because those elements are composited over uncontrolled and
moving scenery every frame.

### Onyx

Monochrome ClickGUI skin. Detached pill rows inside softly-rounded slabs, a status dot on
the leading edge and a gear on the trailing edge of every module, and an **inverted** enabled
state — the row fills with the accent and its text goes dark, rather than the label changing
colour.

The shipped accent is `#ffffff`, so a fresh install is fully achromatic. The accent is still
read from `--accent-color` rather than hard-coded, so setting Accent to any colour re-tints
every enabled row, slider fill, active tab and selected list item at once.

Three details are worth knowing before editing it:

* **`.name` is two different things.** It is the module row inside `.module`, *and* the
  label on every setting row inside an expanded module's tray. Every rule that targets a
  module row uses `.module > .name`; a descendant selector there restyles the inside of an
  expanded module as though it were a module itself.
* **The status dot lives on `::before`, which the component also uses.** `.name.highlight`
  reuses that pseudo-element for the search-selection ring, so the skin moves the ring onto
  the row itself with an inset `box-shadow` and keeps `::before` for the dot.
* **The gear is an image swap, not new markup.** `.has-settings .name::after` already exists
  to hold the settings affordance; the skin only replaces its `background-image`.

Not reproducible from CSS, because the client's ClickGUI has no markup for them: per-panel
sub-tabs, group captions between blocks of modules, and split label-left / value-right
dropdown triggers (the trigger renders as one `Name • Value` string).

### Installing a built skin

```bash
npm run build:glacier    # or build:onyx
```

Copy the **contents** of `dist-<name>/` into a folder inside the client's themes
directory. `.client theme browse` opens that directory — its location depends on the game
directory in use, e.g. `<gameDir>/LiquidBounce/themes/`.

```
themes/glacier/metadata.json     <- correct
themes/glacier/index.html
themes/glacier/assets/

themes/glacier/dist-glacier/...  <- wrong; the client only reads <folder>/metadata.json
```

The folder name itself is free — `ThemeManager` scans every directory and takes the theme's
identity from `metadata.json`. Then, in game:

```
.client theme reload
.client theme set glacier
```

`theme set` matches on the `id` field in `metadata.json`, not on the folder name.
`.client theme list` shows everything that loaded successfully; a theme that fails to load
is reported in the client log rather than in chat.

---

## Development

### Prerequisites

Ensure the following software is installed before proceeding:

- Node.js (latest LTS or stable release recommended)

### Setup

1. **Install dependencies**

    ```bash
    npm install
    ```

2. **Launch LiquidBounce**

    Start the LiquidBounce client before running the development server.

3. **Start the development server**

    ```bash
    npm run dev
    ```

4. **Set the theme in the client**

    Use the live development URL provided by the dev server (for example, http://localhost:5173/):

    ```
    .client theme set <live-url>
    ```


5. **Open the theme in a browser**

    Run the following command in the client and select the UI you want to open in your system browser:

    ```
    .client integration menu
    ```

### Building for Production

Follow these steps to create a production-ready build of the theme.

1. **Build the theme**

    ```bash
    npm run build
    ```

2. **Locate the build output**

    - The production build is generated in the `dist` directory

    - This directory contains the optimized and minified theme files

3. **Deploy to the themes directory**

    - Copy the entire dist directory into your LiquidBounce themes directory

    - You can open the themes directory by running:
   
    ```
    .client theme browse
    ```

    - Rename the dist folder to your desired theme name

4. **Apply the theme**

    ```
    .client theme set <your-theme-name>
    ```

## Marketplace Publishing

To publish the theme to the LiquidBounce Marketplace, complete the following steps.

1. **Generate an API token**

    - Visit: https://liquidbounce.net/account

    - Generate an API token from your account settings

2. **Obtain the marketplace item ID**

    - Navigate to: https://liquidbounce.net/marketplace

    - Open your marketplace item page

    - Copy the value from the Item ID field displayed on the right side

3. **Configure the repository**

    - Add `API_TOKEN` as a repository secret under Settings → Secrets and variables → Actions

    - Update the following values in `.github/workflows/build.yml`:

      - `MARKETPLACE_ITEM_ID`

      - `ZIP_NAME`

4. **Enable publishing**

    - Uncomment the GitHub release and marketplace upload steps in:
   
    ```
    .github/workflows/build.yml
    ```

Once configured, the workflow will automatically build and publish the theme when triggered.
