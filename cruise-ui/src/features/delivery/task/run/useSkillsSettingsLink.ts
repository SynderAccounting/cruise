import { PROJECT_SECTION } from "@/features/settings/workspace/sections";
import { useSettingsAccess } from "@/features/settings/workspace/useSettingsAccess";
import { useOrgSlug } from "@/shared/hooks/useAuth";
import { projectPath, useProjectKey } from "@/shared/routes";

/** Where the project's Phases & skills are, for whoever may open its settings; null for anyone else. */
export function useSkillsSettingsLink(): string | null {
  const { canSeeSettings } = useSettingsAccess();
  const orgSlug = useOrgSlug();
  const projectKey = useProjectKey();
  return canSeeSettings && projectKey ? projectPath(orgSlug, projectKey, "settings", `section=${PROJECT_SECTION.skills}`) : null;
}
