import { AppUrls } from "./app-urls";
import { getActiveLanguage } from "@/shared/i18n/i18n-core";

/**
 * Mirrors the Kotlin [NemessixPasteWebService]. A localized site is optional;
 * until the fork publishes one, every web link resolves to the canonical
 * NemessixPaste repository rather than an upstream NemessixPaste download.
 *
 * The desktop app fetches `/api/meta.json` and caches `localePathMap`;
 * we do the same here (lazy, in-memory) with a hard-coded fallback for
 * the cold-start case (no network or before refresh completes).
 */

interface WebLocale {
  code: string;
  label: string;
  path: string;
}

interface WebMeta {
  locales: WebLocale[];
}

let localePathMap: Record<string, string> = {};
let inFlightRefresh: Promise<void> | null = null;

async function refresh(): Promise<void> {
  const localizedWebBaseUrl = AppUrls.localizedWebBaseUrl;
  if (!localizedWebBaseUrl) return;
  if (inFlightRefresh) return inFlightRefresh;
  inFlightRefresh = (async () => {
    try {
      const response = await fetch(`${localizedWebBaseUrl.replace(/\/$/, "")}/api/meta.json`, {
        cache: "no-cache",
      });
      if (!response.ok) return;
      const meta = (await response.json()) as WebMeta;
      localePathMap = Object.fromEntries(meta.locales.map((l) => [l.code, l.path]));
    } catch (e) {
      console.warn("[NemessixPasteWebService] Failed to fetch web meta:", e);
    } finally {
      inFlightRefresh = null;
    }
  })();
  return inFlightRefresh;
}

function resolveLocalePath(language: string): string {
  const map = localePathMap;
  if (Object.keys(map).length > 0) {
    return map[language] ?? map["en"] ?? "/en/";
  }
  // Fallback before meta.json loads, matching the desktop default.
  // Matches both "zh" (Simplified) and "zh_hant" (Traditional).
  return language.startsWith("zh") ? "/" : "/en/";
}

export const NemessixPasteWebService = {
  refresh,

  /** Build a localized URL when the fork publishes a site; otherwise use its repository. */
  getWebUrl(language: string, path = ""): string {
    const localizedWebBaseUrl = AppUrls.localizedWebBaseUrl;
    if (!localizedWebBaseUrl) return AppUrls.homeUrl;
    return `${localizedWebBaseUrl.replace(/\/$/, "")}${resolveLocalePath(language)}${path}`;
  },

  /** Shortcut that reads the active UI language from storage. */
  async getLocalizedUrl(path = ""): Promise<string> {
    return this.getWebUrl(await getActiveLanguage(), path);
  },
};
