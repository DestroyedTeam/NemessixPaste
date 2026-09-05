import { describe, expect, it, vi } from "vitest";
import manifest from "../../../../manifest.json";
import { AppUrls } from "../app-urls";
import { NemessixPasteWebService } from "../nemessix-paste-web-service";

describe("NemessixPaste extension identity", () => {
  it("brands the installed extension while retaining the compatibility key", () => {
    expect(manifest.name).toBe("NemessixPaste");
    expect(manifest.description).toContain("NemessixPaste");
    expect(manifest.action.default_title).toBe("Open NemessixPaste");
    expect(manifest.key).toBe(
      "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAtV+dMYIzcX3QQEdzq2wJ0ng6OWmDIqGbVmKKxYji9WF7JjdFJwswnm1KOD48LUcTYMQlGai+wIMMLLaRII434RiqQ2HjWQZUOfPQCnnwJMehOgmisQltiCNlUwfnOgl7ACKjm+v+k2Fzvq7fMrwyHay6GiqAvkZ0tqWf6snNt4rjdS/7DDCZWULah72v3WN8FqCMyJ2ldI45JO2R6Q1EMgQZFCyff1bWcpBiQtu2DH0WviijPWO/xg/lwQ2lDnW6zR2TJqDCFGZ5eLJXEMF7wISx2cHViVkbLHSzKtILPTAKy5F7CxkfJsD10VIraoAYCC/4x5qMLHin3/57EYuitwIDAQAB",
    );
  });

  it("never manufactures an upstream download URL when no fork release exists", async () => {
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
