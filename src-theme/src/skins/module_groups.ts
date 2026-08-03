import type {Module} from "../integration/types";

/**
 * Splits a category's modules into named groups, for skins that render a tab strip and
 * group captions inside each panel.
 *
 * WHY PATTERNS AND NOT A CURATED LIST
 *
 * LiquidBounce's module API carries no sub-category: a module is `{name, category, enabled,
 * description, aliases, tag, ...}` and nothing more. So a design that groups modules inside
 * a panel has to derive the grouping from something, and the only real signal available is
 * the name.
 *
 * Hand-writing a module-to-group table would look tidier and be wrong within one release:
 * every module added upstream, every fork module, and every renamed module would fall out
 * of the table. Matching on name patterns instead means the grouping is computed from live
 * data, so an unknown module still lands somewhere sensible.
 *
 * Two rules keep this safe:
 *   - anything unmatched falls into a trailing catch-all, so a module can never disappear;
 *   - a panel with fewer than two non-empty groups renders flat, with no tab strip, so
 *     small categories are not padded out with decoration.
 */
export interface ModuleGroup {
    name: string;
    modules: Module[];
}

interface GroupRule {
    name: string;
    test: RegExp;
}

/**
 * Ordered per category; first match wins. Categories absent from this map render flat.
 */
const RULES: Record<string, GroupRule[]> = {
    Combat: [
        {name: "Auto", test: /^Auto/},
        {name: "Anti", test: /^Anti/}
    ],
    Movement: [
        {name: "Bypasses", test: /^(Anti|No|Bypass)/},
        {name: "Auto", test: /^Auto/}
    ],
    Render: [
        {name: "ESP", test: /ESP$|^ESP|Chams|Tracers|NameTags|HoleESP|Trajectories/},
        {name: "Camera", test: /Camera|Zoom|Fov|Perspective|FreeLook/}
    ],
    World: [
        {name: "Auto", test: /^Auto/},
        {name: "Scaffold", test: /Scaffold|Tower|Bridge/}
    ],
    Player: [
        {name: "Inventory", test: /Inventory|Chest|Item|Armor|Hotbar/},
        {name: "Auto", test: /^Auto/}
    ],
    Misc: [
        {name: "Anti", test: /^Anti/},
        {name: "Auto", test: /^Auto/},
        {name: "Chat", test: /Chat|Message|Spam/}
    ],
    Exploit: [
        {name: "Anti", test: /^Anti/},
        {name: "Packet", test: /Packet|Blink|Lag|Timer/}
    ]
};

/** Where everything unmatched goes. Always last, always rendered. */
const CATCH_ALL = "Other";

/**
 * Returns the groups for a panel. An array of length 1 means "render flat" — the caller
 * should not draw a tab strip or a caption for a single group.
 */
export function groupModules(category: string, modules: Module[]): ModuleGroup[] {
    const rules = RULES[category];

    if (!rules) {
        return [{name: category, modules}];
    }

    const buckets = new Map<string, Module[]>();
    for (const rule of rules) {
        buckets.set(rule.name, []);
    }
    buckets.set(CATCH_ALL, []);

    for (const module of modules) {
        const rule = rules.find(r => r.test.test(module.name));
        buckets.get(rule ? rule.name : CATCH_ALL)!.push(module);
    }

    const groups = [...buckets]
        .map(([name, items]) => ({name, modules: items}))
        .filter(group => group.modules.length > 0);

    // A lone group is not a grouping — fall back to a flat panel rather than showing a
    // one-item tab strip.
    return groups.length > 1 ? groups : [{name: category, modules}];
}
