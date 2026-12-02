import { describe, expect, it, vi } from "vitest";
import manifest from "../../../../manifest.json";
import { AppUrls } from "../app-urls";
import { NemessixPasteWebService } from "../nemessix-paste-web-service";

describe("NemessixPaste extension identity", () => {
  it("brands the installed extension with its independent public key", () => {
    expect(manifest.name).toBe("NemessixPaste");
    expect(manifest.description).toBe("Cross-device LAN clipboard sync with NemessixPaste");
    expect(manifest.action.default_title).toBe("Open NemessixPaste");
    expect(manifest.key).toBe(
      "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAxf2jsVm6riGs9txsegeBzw+uMcfrNloBNO/k6OhMe+GoMNj8wO55NqOrykpEnSFeRSqVVO8LMbf8OWHybAC+AM2cn+eC8vELjVnXdHxpebr0L/TtGkTMSE237JkmAeWDdZxT4jhDrqZAq8p1m2Az+vocpvHCi4W2Aj8NQ9/+QpwGB4+grWdZUlQsXXDQ1IZ+lHJV5IahrlPGE6/7IWNKcNA+vMeoIeGNJL1JJzB2l5Ci+rksgQP+IM6y419dUSNK0lqAANvGVs/FxTfAkqgOnf7NkykuymA3YI0M3ZHofMIqJGHpDNeW0NBitHWEMEv/W4qtmHbWsVD5TQxo/ZOFtQIDAQAB",
    );
  });

  it("falls back to the project repository when no download URL is configured", async () => {
    const fetchMock = vi.fn();
    const originalFetch = globalThis.fetch;
    globalThis.fetch = fetchMock as typeof fetch;
    try {
      await NemessixPasteWebService.refresh();
      expect(fetchMock).not.toHaveBeenCalled();
      expect(AppUrls.downloadUrl).toBeNull();
      expect(NemessixPasteWebService.getWebUrl("en", "download")).toBe(AppUrls.homeUrl);
      expect(AppUrls.homeUrl).toBe("https://github.com/DestroyedTeam/NemessixPaste");
    } finally {
      globalThis.fetch = originalFetch;
    }
  });
});
