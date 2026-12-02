/**
 * App-wide external URLs. Mirrors the desktop `AppUrls` interface.
 * Desktop reads these from `app-urls.properties`; the extension keeps
 * them as constants since it has no classpath resources.
 */
interface AppUrlConfig {
  homeUrl: string;
  localizedWebBaseUrl: string | null;
  downloadUrl: string | null;
  changeLogUrl: string;
  issueTrackerUrl: string;
  supportEmailUrl: string;
}

export const AppUrls: AppUrlConfig = {
  homeUrl: "https://github.com/DestroyedTeam/NemessixPaste",
  // Keep localizedWebBaseUrl and downloadUrl nullable until a dedicated website
  // or direct download URL is configured, so callers fall back to homeUrl cleanly.
  localizedWebBaseUrl: null,
  downloadUrl: null,
  changeLogUrl: "https://github.com/DestroyedTeam/NemessixPaste/blob/main/CHANGELOG.md",
  issueTrackerUrl: "https://github.com/DestroyedTeam/NemessixPaste/issues",
  supportEmailUrl: "mailto:vincentadamnemessis@gmail.com",
};
