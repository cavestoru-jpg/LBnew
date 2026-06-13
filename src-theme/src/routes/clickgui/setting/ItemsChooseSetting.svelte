<script lang="ts">
    import {createEventDispatcher, onMount} from "svelte";
    import {slide} from "svelte/transition";
    import type {ItemsChooseSetting, ModuleSetting, NamedItem} from "../../../integration/types";
    import {getRegistryItems, itemTextureUrl} from "../../../integration/rest";
    import VirtualList from "./list/VirtualList.svelte";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";

    export let setting: ModuleSetting;
    export let path: string;

    const cSetting = setting as ItemsChooseSetting;
    const thisPath = `${path}.${cSetting.name}`;

    const dispatch = createEventDispatcher();

    let registry: Map<string, NamedItem> = new Map();
    let allItems: NamedItem[] = [];
    let renderedItems: NamedItem[] = [];
    let searchQuery = "";
    let adding = false;

    onMount(async () => {
        const registryItems = await getRegistryItems("item");
        allItems = Object.entries(registryItems)
            .map(([identifier, item]) => ({
                value: identifier,
                name: item.name,
                icon: item.icon
            })) as NamedItem[];
        allItems = allItems.sort((a, b) => a.value.localeCompare(b.value));
        registry = new Map(allItems.map(i => [i.value, i]));
    });

    $: {
        let filteredItems = allItems.filter(i => !cSetting.value.includes(i.value));
        if (searchQuery) {
            filteredItems = filteredItems.filter(i => i.name.toLowerCase().includes(searchQuery.toLowerCase()));
        }
        renderedItems = filteredItems;
    }

    $: chosen = cSetting.value.map(id => registry.get(id) ?? ({value: id, name: id, icon: undefined} as NamedItem));

    function addItem(item: NamedItem) {
        if (cSetting.value.includes(item.value)) {
            return;
        }
        cSetting.value = [...cSetting.value, item.value];
        setting = {...cSetting};
        adding = false;
        searchQuery = "";
        dispatch("change");
    }

    function removeItem(index: number) {
        cSetting.value = cSetting.value.filter((_, i) => i !== index);
        setting = {...cSetting};
        dispatch("change");
    }

    function moveItem(index: number, direction: number) {
        const target = index + direction;
        if (target < 0 || target >= cSetting.value.length) {
            return;
        }
        const next = [...cSetting.value];
        [next[index], next[target]] = [next[target], next[index]];
        cSetting.value = next;
        setting = {...cSetting};
        dispatch("change");
    }

    function showFallbackIcon(event: Event) {
        const img = event.currentTarget as HTMLImageElement;
        img.src = itemTextureUrl("minecraft:grass_block");
    }
</script>

<div class="setting" data-path={thisPath}>
    <div class="head">
        <div class="name">{$spaceSeperatedNames ? convertToSpacedString(cSetting.name) : cSetting.name}</div>
        <div class="count">{cSetting.value.length}</div>
    </div>

    {#if chosen.length > 0}
        <div class="chosen">
            {#each chosen as item, index (item.value)}
                <div class="row" in:slide|global={{duration: 150, axis: "y"}}>
                    {#if item.icon}
                        <img class="icon" src="{item.icon}" alt={item.value} on:error={showFallbackIcon}/>
                    {:else}
                        <div class="icon"></div>
                    {/if}
                    <div class="row-name">{item.name}</div>
                    <button class="row-button" title="Move up" on:click={() => moveItem(index, -1)}>▲</button>
                    <button class="row-button" title="Move down" on:click={() => moveItem(index, 1)}>▼</button>
                    <button class="row-button remove" title="Remove" on:click={() => removeItem(index)}>✕</button>
                </div>
            {/each}
        </div>
    {/if}

    {#if adding}
        <div in:slide|global={{duration: 200, axis: "y"}} out:slide|global={{duration: 200, axis: "y"}}>
            <input type="text" placeholder="Search" class="search-input" bind:value={searchQuery} spellcheck="false">
            <div class="results">
                <VirtualList items={renderedItems} let:item>
                    <!-- svelte-ignore a11y-no-static-element-interactions -->
                    <!-- svelte-ignore a11y-click-events-have-key-events -->
                    <div class="pick" on:click={() => addItem(item)}>
                        {#if item.icon}
                            <img class="icon" src="{item.icon}" alt={item.value} on:error={showFallbackIcon}/>
                        {:else}
                            <div class="icon"></div>
                        {/if}
                        <div class="row-name">{item.name}</div>
                    </div>
                </VirtualList>
            </div>
        </div>
    {/if}

    <button class="add-button" on:click={() => adding = !adding}>
        {adding ? "Cancel" : "+ Add item"}
    </button>
</div>

<style lang="scss">

  .setting {
    padding: 7px 0;
  }

  .head {
    display: flex;
    justify-content: space-between;
    margin-bottom: 6px;

    .name {
      color: var(--clickgui-text-color);
      font-size: 12px;
      font-weight: 600;
    }

    .count {
      color: var(--clickgui-text-color);
      font-size: 12px;
      opacity: .5;
    }
  }

  .chosen {
    margin-bottom: 6px;
  }

  .row, .pick {
    display: grid;
    grid-template-columns: max-content 1fr max-content max-content max-content;
    align-items: center;
    column-gap: 5px;
    margin: 2px 5px 2px 0;
    padding: 1px 3px;
    border-radius: 3px;
  }

  .pick {
    grid-template-columns: max-content 1fr;
    cursor: pointer;

    &:hover {
      background-color: rgba(255, 255, 255, 0.08);
    }
  }

  .icon {
    height: 20px;
    width: 20px;
  }

  .row-name {
    color: var(--clickgui-text-color);
    font-size: 12px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }

  .row-button {
    border: none;
    background: none;
    color: var(--clickgui-text-color);
    font-size: 10px;
    opacity: .45;
    cursor: pointer;
    padding: 2px 3px;

    &:hover {
      opacity: 1;
    }

    &.remove:hover {
      color: #e0635f;
    }
  }

  .add-button {
    width: 100%;
    border: none;
    border-radius: 3px;
    background-color: var(--clickgui-input-background-color);
    color: var(--accent-color);
    font-family: "Inter", sans-serif;
    font-size: 12px;
    font-weight: 600;
    padding: 5px;
    cursor: pointer;

    &:hover {
      filter: brightness(1.2);
    }
  }

  .results {
    height: 200px;
    overflow-y: auto;
    overflow-x: hidden;
    min-height: 100px;
    max-height: 500px;
    position: relative;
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
</style>
