<script lang="ts">
    import {createEventDispatcher} from "svelte";
    import {slide} from "svelte/transition";
    import type {GroupListSetting, ModuleSetting} from "../../../integration/types";
    import GenericSetting from "./common/GenericSetting.svelte";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";

    export let setting: ModuleSetting;
    export let path: string;

    const cSetting = setting as GroupListSetting;
    const thisPath = `${path}.${cSetting.name}`;

    const dispatch = createEventDispatcher();

    /**
     * Re-inject the (possibly stale, see refetch in Module.svelte) edited subtree into the
     * parent tree on every child change — the same pattern ConfigurableSetting uses.
     */
    function handleChange() {
        setting = {...cSetting};
        dispatch("change");
    }

    function entryDisplayName(index: number): string {
        return `${index + 1}`;
    }

    function addEntry() {
        if (cSetting.value.length === 0) {
            return;
        }
        // The server rebuilds entries positionally from this array — cloning the last entry
        // and appending it is all that is needed to create a new one
        // Mirror the server-side factory naming ("Bind-N"), so freshly added entries look
        // the same as the ones recreated on reload
        const template = structuredClone(cSetting.value[cSetting.value.length - 1]);
        const baseName = cSetting.value[0].name.replace(/\d+$/, "");
        template.name = `${baseName}${cSetting.value.length + 1}`;
        cSetting.value = [...cSetting.value, template];
        setting = {...cSetting};
        dispatch("change");
    }

    function removeEntry(index: number) {
        if (cSetting.value.length <= 1) {
            return;
        }
        cSetting.value = cSetting.value.filter((_, i) => i !== index);
        setting = {...cSetting};
        dispatch("change");
    }
</script>

<div class="setting" data-path={thisPath}>
    <div class="head">
        <div class="name">{$spaceSeperatedNames ? convertToSpacedString(cSetting.name) : cSetting.name}</div>
        <div class="count">{cSetting.value.length}</div>
    </div>

    {#each cSetting.value as entry, index (index)}
        <div class="entry" in:slide|global={{duration: 150, axis: "y"}}>
            <div class="entry-head">
                <div class="entry-title">#{entryDisplayName(index)}</div>
                {#if cSetting.value.length > 1}
                    <button class="remove-button" title="Remove" on:click={() => removeEntry(index)}>✕</button>
                {/if}
            </div>
            <div class="entry-body">
                <GenericSetting path={`${thisPath}.${index}`} bind:setting={cSetting.value[index]}
                                on:change={handleChange}/>
            </div>
        </div>
    {/each}

    <button class="add-button" on:click={addEntry}>+ Add</button>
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

  .entry {
    border-left: solid 2px var(--accent-color);
    border-radius: 2px;
    padding-left: 7px;
    margin: 4px 0;
  }

  .entry-head {
    display: flex;
    justify-content: space-between;
    align-items: center;

    .entry-title {
      color: var(--clickgui-text-color);
      font-size: 11px;
      font-weight: 600;
      opacity: .6;
    }
  }

  .remove-button {
    border: none;
    background: none;
    color: var(--clickgui-text-color);
    font-size: 11px;
    opacity: .45;
    cursor: pointer;
    padding: 2px 4px;

    &:hover {
      opacity: 1;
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
    margin-top: 4px;

    &:hover {
      filter: brightness(1.2);
    }
  }
</style>
