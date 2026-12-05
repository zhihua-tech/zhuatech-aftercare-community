import { defineConfig } from "vite";
export default defineConfig({
  plugins: [
    {
      name: "fusion-offline-fonts",
      enforce: "pre",
      transform(code, id) {
        if (!id.endsWith("/vendor/aliyun-wind.css")) return;
        return code
          .replace(/@font-face\s*\{[^}]*\}/g, (block) =>
            block.includes("font-family: WindIcon")
              ? '@font-face{font-family:WindIcon;src:url(/fonts/aliyun-wind-icons.woff2) format("woff2");font-display:swap;}'
              : block.includes("font-family: NextIcon")
              ? '@font-face{font-family:NextIcon;src:url(/fonts/aliyun-wind.woff2) format("woff2");font-display:swap;}'
              : "",
          )
          .replace(
            /font-family:\s*Roboto,/g,
            "font-family: -apple-system, BlinkMacSystemFont,",
          );
      },
    },
  ],
  server: { proxy: { "/api": "http://127.0.0.1:18960" } },
  css: { lightningcss: { errorRecovery: true } },
  build: { chunkSizeWarningLimit: 1600 },
});
