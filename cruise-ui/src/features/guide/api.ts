import { apiClient } from "@/shared/api/client";

/** The parts of the guide an administrator writes; null when not set. */
export interface GuideParts {
  /** Markdown: how to install the command line. */
  cliInstall: string | null;
}

export const guideApi = {
  get: () => apiClient.get<GuideParts>("/api/guide").then((r) => r.data),
};
