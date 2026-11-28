import { useQuery } from "@tanstack/react-query";
import { guideApi } from "./api";

/** The guide's server-written parts; the guide shows its generic text until they arrive, or when they cannot be read. */
export function useGuideParts() {
  return useQuery({
    queryKey: ["guide"],
    queryFn: guideApi.get,
    staleTime: 5 * 60_000,
  });
}
