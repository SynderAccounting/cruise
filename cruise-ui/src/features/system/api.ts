import { apiClient } from "@/shared/api/client";

export interface SystemInfo {
  /** ISO instant of the last backend (re)start. */
  startedAt: string;
  version: string | null;
  /** ISO instant the running jar was built — effectively the deploy identity. */
  builtAt: string | null;
}

export const systemApi = {
  getInfo: () => apiClient.get<SystemInfo>("/api/system/info").then((r) => r.data),
};
