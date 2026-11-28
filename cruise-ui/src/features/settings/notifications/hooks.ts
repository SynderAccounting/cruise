import { useQuery } from "@tanstack/react-query";
import { notificationsApi } from "./api";

/** The catalog's query: read again after a settings save, which may connect or disconnect a channel. */
export const NOTIFICATION_CATALOG_KEY = ["notification-catalog"];

/** The events, channels, roles and built-in messages the Notifications section lists, for the open project. */
export function useNotificationCatalog(enabled = true) {
  return useQuery({
    queryKey: NOTIFICATION_CATALOG_KEY,
    queryFn: notificationsApi.catalog,
    staleTime: 60_000,
    enabled,
  });
}
