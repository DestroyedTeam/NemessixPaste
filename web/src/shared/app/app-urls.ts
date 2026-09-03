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
  // The private fork has neither a localized website nor published release assets.
  // Keep both nullable so callers cannot invent an upstream or broken download URL.
  localizedWebBaseUrl: null,
  downloadUrl: null,
  changeLogUrl: "https://github.com/DestroyedTeam/NemessixPaste/blob/main/CHANGELOG.md",
  issueTrackerUrl: "https://github.com/DestroyedTeam/NemessixPaste/issues",
  supportEmailUrl: "mailto:vincentadamnemessis@gmail.com",
};
