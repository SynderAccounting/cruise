import { useQuery } from "@tanstack/react-query";
import { systemApi } from "./api";

/** Backend start time + build info. Polled so a backend restart becomes visible without a reload. */
export function useSystemInfo() {
  return useQuery({
    queryKey: ["system", "info"],
    queryFn: systemApi.getInfo,
    refetchInterval: 60_000,
  });
}
