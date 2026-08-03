<script lang="ts">
    import {createEventDispatcher} from "svelte";
    import type {ChooseSetting, ModuleSetting,} from "../../../integration/types";
    import {convertToSpacedString, spaceSeperatedNames} from "../../../theme/theme_config";
    import Dropdown from "./common/Dropdown.svelte";
    import {hasFeature} from "../../../skins/skin";

    export let setting: ModuleSetting;

    const cSetting = setting as ChooseSetting;

    const dispatch = createEventDispatcher();

    /**
     * Chips lay every option out at once, which only works while they fit on a couple of
     * rows. Past that the panel grows unusably tall and a dropdown is the better control,
     * so the chip layout is capped rather than applied to every choice setting.
     */
    const CHIP_LIMIT = 6;

    $: useChips = hasFeature("chip-choices") && cSetting.choices.length <= CHIP_LIMIT;

    function handleChange() {
        setting = { ...cSetting };
        dispatch("change");
    }

    function choose(option: string) {
        if (option === cSetting.value) {
            return;
        }

        cSetting.value = option;
        handleChange();
    }
</script>

{#if useChips}
    <div class="setting">
        <div class="choice-name">
            {$spaceSeperatedNames ? convertToSpacedString(cSetting.name) : cSetting.name}
        </div>
        <div class="chips">
            {#each cSetting.choices as option (option)}
                <button
                        class="chip"
                        class:active={option === cSetting.value}
                        type="button"
                        on:click={() => choose(option)}
                >
                    {$spaceSeperatedNames ? convertToSpacedString(option) : option}
                </button>
            {/each}
        </div>
    </div>
{:else}
    <div class="setting">
        <Dropdown
            on:change={handleChange}
            bind:value={cSetting.value}
            options={cSetting.choices}
            name={$spaceSeperatedNames ? convertToSpacedString(cSetting.name) : cSetting.name}
        />
    </div>
{/if}

<style lang="scss">
    .setting {
        padding: 7px 0px;
    }

    /* Rendered only for skins that request chip choices. */
    .choice-name {
        color: var(--clickgui-text-dimmed-color);
    }

    .chips {
        display: flex;
        flex-wrap: wrap;
    }

    .chip {
        border: none;
        cursor: pointer;
        background-color: var(--clickgui-selection-chip-background-color);
        color: var(--clickgui-selection-chip-color);

        &.active {
            background-color: var(--clickgui-selection-chip-selected-background-color);
            color: var(--clickgui-selection-chip-selected-color);
        }
    }
</style>
