/**
 * Active skin, and the structural features it asks for.
 *
 * A skin is normally just a stylesheet. Some designs, though, need markup the stock
 * components do not produce — grouped module lists, chip rows instead of dropdowns. Those
 * components read the flags below so the change is scoped to one skin and the default
 * theme keeps rendering exactly as it did.
 *
 * The attribute is stamped onto <html> at build time by the skin plugin in vite.config.ts,
 * so this resolves once, at module load, and never changes at runtime.
 */
const active = typeof document === "undefined" ? "" : document.documentElement.dataset.skin ?? "";

const FEATURES: Record<string, ReadonlySet<string>> = {
    onyx: new Set([
        // Modules inside a panel are split into named groups with a tab strip above them.
        "panel-groups",
        // Choice settings render as a row of chips instead of a dropdown.
        "chip-choices",
        // Dropdown triggers show the label and the value at opposite ends.
        "split-dropdown"
    ])
};

export const skin = active;

export function hasFeature(name: string): boolean {
    return FEATURES[active]?.has(name) ?? false;
}
