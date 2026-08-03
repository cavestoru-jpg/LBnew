/// <reference types="svelte" />
/// <reference types="vite/client" />

// Resolved by a Vite alias to the active skin's stylesheet, or to an empty file when
// building the unskinned default theme. See `vite.config.ts`.
declare module "@skin";
