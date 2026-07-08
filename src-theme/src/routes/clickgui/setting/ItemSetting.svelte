<script lang="ts">
    import {createEventDispatcher, onMount} from "svelte";
    import {slide} from "svelte/transition";
    import type {ItemSetting, ModuleSetting, NamedItem} from "../../../integration/types";
    import {getRegistryItems, itemTextureUrl} from "../../../integration/rest";
    import VirtualList from "./list/VirtualList.svelte";
    import ExpandArrow from "./common/ExpandArrow.svelte";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";
    import {setItem} from "../../../integration/persistent_storage";
    import BindDisplay from "./bind/BindDisplay.svelte";
    import {waitMatches} from "../../../integration/ws";
    import type {KeyboardKeyEvent, MouseButtonEvent} from "../../../integration/events";
    import {isClickGuiScreen, UNKNOWN_KEY} from "../../../util/utils";

    export let setting: ModuleSetting;
    export let path: string;

    const cSetting = setting as ItemSetting;
    const thisPath = `${path}.${cSetting.name}`;

    const dispatch = createEventDispatcher();

    let items: NamedItem[] = [];
    let renderedItems: NamedItem[] = [];
    let searchQuery = "";
    let expanded = localStorage.getItem(thisPath) === "true";

    let isHovered = false;
    let binding = false;

    // Bind state is persisted separately in the item setting's value if the
    // backend supports a bound key, otherwise kept locally for the UI.
    let boundKey: string = UNKNOWN_KEY;
    let modifiers: string[] = [];

    // Cast local bind modifiers to the BindModifier type expected by BindDisplay.
    $: typedModifiers = modifiers as ("Shift" | "Control" | "Alt" | "Super")[];

    $: setItem(thisPath, expanded.toString());

    onMount(async () => {
        const registryItems = await getRegistryItems("item");
        items = Object.entries(registryItems)
            .map(([identifier, item]) => ({
                value: identifier,
                name: item.name,
                icon: item.icon
            })) as NamedItem[];
        items = items.sort((a, b) => a.value.localeCompare(b.value));
    });

    $: {
        let filteredItems = items;
        if (searchQuery) {
            filteredItems = filteredItems.filter(i => i.name.toLowerCase().includes(searchQuery.toLowerCase()));
        }
        renderedItems = filteredItems;
    }

    $: selected = items.find(i => i.value === cSetting.value);

    function choose(item: NamedItem) {
        cSetting.value = item.value;
        setting = {...cSetting};
        expanded = false;
        dispatch("change");
    }

    function showFallbackIcon(event: Event) {
        const img = event.currentTarget as HTMLImageElement;
        img.src = itemTextureUrl("minecraft:grass_block");
    }

    const KEY_TOKEN_TO_MODIFIERS: Record<number, string> = {
        340: "Shift", 344: "Shift",
        341: "Control", 345: "Control",
        342: "Alt", 346: "Alt",
        343: "Super", 347: "Super",
    };

    const KEY_CODE_TO_MODIFIERS: Record<string, string> = {
        "key.keyboard.left.shift": "Shift", "key.keyboard.right.shift": "Shift",
        "key.keyboard.left.control": "Control", "key.keyboard.right.control": "Control",
        "key.keyboard.left.alt": "Alt", "key.keyboard.right.alt": "Alt",
        "key.keyboard.left.win": "Super", "key.keyboard.right.win": "Super",
    };

    const nextBindEvent = () => Promise.any([
        waitMatches("mouseButton", (e: MouseButtonEvent) =>
            isClickGuiScreen(e.screen) && !(e.button === 0 && isHovered)
        ),
        waitMatches("keyboardKey", (e: KeyboardKeyEvent) =>
            isClickGuiScreen(e.screen)
        ),
    ]);

    let addedModifiers = new Set<string>();
    let timeout: ReturnType<typeof setTimeout> | undefined = undefined;

    const handleBindEventIfNotModifier = (event: MouseButtonEvent | KeyboardKeyEvent) => {
        if (Object.hasOwn(event, "keyCode")) {
            const e = event as KeyboardKeyEvent;
            if (e.keyCode === 256) {
                handleActionChange(UNKNOWN_KEY);
                return;
            }
            const modifier = KEY_TOKEN_TO_MODIFIERS[e.keyCode];
            if (!modifier) {
                handleActionChange(e.key);
                return;
            }
            return {key: e.key, keyCode: e.keyCode, modifier};
        } else if (Object.hasOwn(event, "button")) {
            const e = event as MouseButtonEvent;
            handleActionChange(e.key);
        } else {
            throw new Error("Unexpected event: " + JSON.stringify(event));
        }
    }

    async function toggleBinding() {
        if (binding) {
            handleActionChange(UNKNOWN_KEY);
            return;
        }
        binding = true;

        let event = await nextBindEvent();
        if (!binding) return;

        let result = handleBindEventIfNotModifier(event);

        while (result) {
            if (timeout !== undefined) {
                clearTimeout(timeout);
            }
            const {key, modifier} = result;
            addedModifiers.add(modifier);
            addedModifiers = addedModifiers;

            timeout = setTimeout(() => {
                if (binding) {
                    handleActionChange(key);
                }
                timeout = undefined;
            }, 1000);

            event = await nextBindEvent();
            if (!binding) return;
            result = handleBindEventIfNotModifier(event);
        }
    }

    function handleActionChange(newBoundKey: string) {
        addedModifiers.delete(KEY_CODE_TO_MODIFIERS[newBoundKey]);
        boundKey = newBoundKey;
        modifiers = Array.from(addedModifiers);
        addedModifiers.clear();
        binding = false;
        dispatch("change");
    }
</script>

<div class="setting">
    <!-- svelte-ignore a11y-no-static-element-interactions -->
    <!-- svelte-ignore a11y-click-events-have-key-events -->
    <div class="head" class:expanded on:click={() => expanded = !expanded}>
        <div class="name">{$spaceSeperatedNames ? convertToSpacedString(cSetting.name) : cSetting.name}</div>
        <div class="selected">
            {#if selected}
                {#if selected.icon}
                    <img class="icon" src="{selected.icon}" alt={selected.value} on:error={showFallbackIcon}/>
                {/if}
                <div class="selected-name">{selected.name}</div>
            {:else}
                <div class="selected-name none">{cSetting.value ?? "—"}</div>
            {/if}
        </div>
        <ExpandArrow bind:expanded/>
    </div>
    {#if expanded}
        <div in:slide|global={{duration: 200, axis: "y"}} out:slide|global={{duration: 200, axis: "y"}}>
            <input type="text" placeholder="Search" class="search-input" bind:value={searchQuery} spellcheck="false">
            <div class="results">
                <VirtualList items={renderedItems} let:item>
                    <!-- svelte-ignore a11y-no-static-element-interactions -->
                    <!-- svelte-ignore a11y-click-events-have-key-events -->
                    <div class="item" class:active={item.value === cSetting.value} on:click={() => choose(item)}>
                        {#if item.icon}
                            <img class="icon" src="{item.icon}" alt={item.value} on:error={showFallbackIcon}/>
                        {/if}
                        <div class="item-name">{item.name}</div>
                    </div>
                </VirtualList>
            </div>
        </div>
    {/if}
    <div class="bind-row">
        <button
                class="change-bind"
                on:click={toggleBinding}
                on:mouseenter={() => isHovered = true}
                on:mouseleave={() => isHovered = false}
        >
            {#if !binding}
                <BindDisplay bind:modifiers={typedModifiers} bind:boundKey={boundKey}/>
            {:else if addedModifiers.size}
                <BindDisplay bind:modifiers={typedModifiers} boundKey="..." literal={true}/>
            {:else}
                <span>Press any key...</span>
            {/if}
        </button>
    </div>
</div>

<style lang="scss">
  .setting {
    padding: 7px 0;
  }

  .head {
    display: grid;
    grid-template-columns: max-content 1fr max-content;
    align-items: center;
    column-gap: 8px;
    cursor: pointer;
    transition: ease margin-bottom .2s;

    &.expanded {
      margin-bottom: 10px;
    }

    .name {
      color: var(--clickgui-text-color);
      font-size: 12px;
      font-weight: 600;
    }
  }

  .selected {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    column-gap: 5px;
    overflow: hidden;

    .selected-name {
      color: var(--clickgui-text-dimmed-color, var(--clickgui-text-color));
      font-size: 12px;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;

      &.none {
        opacity: .5;
      }
    }
  }

  .icon {
    height: 20px;
    width: 20px;
  }

  .results {
    height: 200px;
    overflow-y: auto;
    overflow-x: hidden;
    min-height: 100px;
    max-height: 500px;
    position: relative;
  }

  .item {
    display: grid;
    grid-template-columns: max-content 1fr;
    align-items: center;
    column-gap: 5px;
    cursor: pointer;
    margin: 2px 5px 2px 0;
    padding: 1px 3px;
    border-radius: 3px;

    &.active {
      background-color: rgba(255, 255, 255, 0.08);

      .item-name {
        color: var(--accent-color);
      }
    }

    .item-name {
      color: var(--clickgui-text-color);
      font-size: 12px;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }
  }

  .search-input {
    width: 100%;
    border: none;
    border-bottom: solid 1px var(--accent-color);
    font-family: "Inter", sans-serif;
    font-size: 12px;
    padding: 5px;
    color: var(--clickgui-text-color);
    margin-bottom: 5px;
    background-color: var(--clickgui-input-background-color);
  }

  .bind-row {
    margin-top: 6px;
  }

  .change-bind {
    background-color: transparent;
    border: solid 2px var(--accent-color);
    border-radius: 3px;
    cursor: pointer;
    padding: 4px;
    font-weight: 500;
    color: var(--clickgui-text-color);
    font-size: 12px;
    font-family: "Inter", sans-serif;
    width: 100%;
  }
</style>
