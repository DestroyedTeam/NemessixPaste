import { useEffect } from "react";
import { NotificationManager } from "@/shared/notification/notification-manager";
import { AppUrls } from "@/shared/app/app-urls";
import { openUrlInBrowser } from "@/shared/app/ui-support";
import { useI18n } from "@/shared/i18n/use-i18n";
import {
  drainOversizeNotices,
  enqueueOversizeNotice,
} from "@/shared/oversize-notice-queue";

/**
 * Drain oversize-paste notices persisted by the service worker and surface
 * them as in-panel notifications. A download CTA is shown only after the fork
 * publishes its own release URL; it must never point at an upstream package.
 *
 * The service worker always enqueues a notice first, then sends a drain ping.
 * We drain on mount (to catch any queued while the panel was closed) and on
 * each drain ping. This sidesteps the MV3 behavior where sendMessage resolves
 * with undefined when the offscreen listener receives but doesn't handle it.
 */
export function useOversizeNoticeListener(): void {
  const t = useI18n();
  useEffect(() => {
    const showNotice = (title: string, message: string) => {
      const downloadUrl = AppUrls.downloadUrl;
      const action = downloadUrl
        ? {
            label: t("install_desktop_client"),
            onClick: () => openUrlInBrowser(downloadUrl),
          }
        : undefined;
      NotificationManager.warning(title, message, null, action);
    };

    let cancelled = false;
    // Serialize drains via a promise chain. Without this, the mount drain and
    // an immediate drain ping can both read the queue before either removes
    // it, causing the same notice to be shown twice.
    let chain: Promise<unknown> = Promise.resolve();
    const drainAndShow = (): Promise<void> => {
      const next = chain.then(async () => {
        const pending = await drainOversizeNotices();
        if (cancelled) {
          // Unmounted mid-drain — put the already-drained notices back so the
          // next mount can replay them instead of silently losing them.
          for (const notice of pending) {
            await enqueueOversizeNotice(notice);
          }
          return;
        }
        for (const notice of pending) {
          showNotice(notice.title, notice.message);
        }
      });
      chain = next.catch(() => {});
      return next;
    };

    void drainAndShow();

    const listener = (message: { type: string }) => {
      if (message.type !== "OVERSIZE_NOTICE_DRAIN") return;
      void drainAndShow();
    };
    chrome.runtime.onMessage.addListener(listener);
    return () => {
      cancelled = true;
      chrome.runtime.onMessage.removeListener(listener);
    };
  }, [t]);
}
