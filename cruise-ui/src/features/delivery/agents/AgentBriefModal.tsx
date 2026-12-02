import { useQuery } from "@tanstack/react-query";
import { deliveryApi } from "../api";
import { HowToUseModal } from "@/shared/ui/HowToUseModal";
import type { AgentBrief } from "./agentBriefs";
import { errorText } from "./errorText";

/** Agent brief [brief] as the portal serves it — the text its agent reads — while it loads, and why when it cannot be read. */
export function AgentBriefModal({ brief, onClose }: { brief: AgentBrief; onClose: () => void }) {
  const briefText = useQuery({
    queryKey: ["delivery", "agent-brief", brief.key],
    queryFn: () => deliveryApi.agentBrief(brief.key),
    staleTime: 300_000,
  });
  return (
    <HowToUseModal
      title={brief.title}
      content={briefText.data ?? (briefText.isError ? `Could not load the brief: ${errorText(briefText.error)}` : "Loading…")}
      onClose={onClose}
    />
  );
}
