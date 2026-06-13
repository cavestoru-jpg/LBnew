<script lang="ts">
    import {createEventDispatcher, onMount} from "svelte";
    import {slide} from "svelte/transition";
    import type {ItemChooseSetting, ModuleSetting, NamedItem} from "../../../integration/types";
    import {getRegistryItems, itemTextureUrl} from "../../../integration/rest";
    import VirtualList from "./list/VirtualList.svelte";
    import ExpandArrow from "./common/ExpandArrow.svelte";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";
    import {setItem} from "../../../integration/persistent_storage";

    export let setting: ModuleSetting;
    export let path: string;

    const cSetting = setting as ItemChooseSetting;
    const thisPath = `${path}.${cSetting.name}`;

    const dispatch = createEventDispatcher();

    let items: NamedItem[] = [];
    let renderedItems: NamedItem[] = [];
    let searchQuery = "";
    let expanded = localStorage.getItem(thisPath) === "true";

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
</style>
