import {defineConfig, type Plugin} from 'vite'
import {svelte} from '@sveltejs/vite-plugin-svelte'
import {cpSync, existsSync, readFileSync} from 'node:fs'
import {fileURLToPath} from 'node:url'
import {resolve} from 'node:path'

const root = fileURLToPath(new URL('.', import.meta.url))

/**
 * A skin is a pure stylesheet layer under `src/skins/<name>` plus a theme manifest under
 * `themes/<name>`. It is selected with Vite's `--mode`, which keeps the scripts free of
 * shell-specific environment syntax:
 *
 *     npm run build           -> stock LiquidBounce theme, into dist/
 *     npm run build:glacier   -> Glacier theme, into dist-glacier/
 *
 * The two stock modes never name a skin, so an unmodified build emits no skin CSS, stamps
 * no attribute, and produces exactly what it produced before any skin existed.
 */
function skinFor(mode: string): string {
    return mode === 'production' || mode === 'development' ? '' : mode
}

/**
 * Turns a build into a distributable theme of its own: activates the skin's CSS via an
 * attribute on <html>, then overlays the skin's manifest and assets on top of `public/`.
 */
function skinPlugin(name: string): Plugin {
    const overlay = resolve(root, 'themes', name)
    const manifest = resolve(overlay, 'metadata.json')

    return {
        name: 'liquidbounce-skin',

        buildStart() {
            if (!existsSync(manifest)) {
                this.error(
                    `Skin "${name}" has no manifest at themes/${name}/metadata.json. ` +
                    `The client reads that file to register the theme.`
                )
            }
        },

        transformIndexHtml(html) {
            // Every selector in the skin is gated on this attribute, so stamping it here
            // is what switches the whole theme on.
            return html.replace(/<html\b([^>]*)>/i, `<html$1 data-skin="${name}">`)
        },

        // Without this the dev server would serve public/metadata.json, and the app would
        // ask the client for the colours of a theme it is not currently rendering.
        configureServer(server) {
            server.middlewares.use((req, res, next) => {
                if (req.url?.split('?')[0] !== '/metadata.json') {
                    return next()
                }

                res.setHeader('Content-Type', 'application/json')
                res.end(readFileSync(manifest))
            })
        },

        closeBundle() {
            // Runs after Vite has copied public/, so the overlay wins.
            cpSync(overlay, resolve(root, `dist-${name}`), {recursive: true})
        }
    }
}

// https://vitejs.dev/config/
export default defineConfig(({mode}) => {
    const skin = skinFor(mode)

    return {
        plugins: [svelte(), ...(skin ? [skinPlugin(skin)] : [])],
        base: "",
        resolve: {
            alias: {
                // Static, synchronous import of the active skin — no async chunk, so there
                // is never a frame where the unskinned theme is visible.
                "@skin": skin
                    ? resolve(root, 'src/skins', skin, 'index.scss')
                    : resolve(root, 'src/skins/none.scss')
            }
        },
        build: {
            outDir: skin ? `dist-${skin}` : 'dist'
        },
        css: {
            preprocessorOptions: {
                scss: {
                    api: "modern"
                }
            }
        }
    }
})
