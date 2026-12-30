import { defineConfig } from "vite";

export default defineConfig({
  // Relative paths, so that the build runs from any folder of a host and from a KaiOS package.
  base: "./",
  // KaiOS 4 is Gecko 123.
  build: { target: "firefox123" },
  // The crypto library finds its WebAssembly beside itself, which pre-bundling would break.
  optimizeDeps: { exclude: ["@matrix-org/matrix-sdk-crypto-wasm"] },
});
