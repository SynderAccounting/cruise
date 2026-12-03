import { useMemo } from "react";
import { useLocation, useNavigate } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { adminSettingsApi, ADMIN_SETTINGS_API } from "@/features/admin/settingsApi";
import { useClaudeSubscriptionPages } from "@/features/organization/hooks";
import { useCommandPalette, type CommandSource } from "@/shared/command/commands";
import { ADMIN_ROUTES, orgPath, projectPath } from "@/shared/routes";
import { useAuth, useOrgSlug } from "@/shared/hooks/useAuth";
import { useSettingsView, useSettingsViewKey } from "../hooks";
import { ORG_SECTION, orgSections, platformSections, workspaceSections } from "./sections";
import { settingsCommandGroups } from "./settingsSearch";
import { useSettingsAccess } from "./useSettingsAccess";

/**
 * Project [projectKey]'s settings in the ⌘K search, from any of its pages. A manager's settings view is read when the
 * search opens (the Settings page's own copy when it is already loaded); everyone else finds the sections they may open.
 * Until then the query is not observed at all, so a page's settings are neither read nor kept for a search nobody opened.
 * Undefined with no project to search in.
 */
export function useSettingsCommands(projectKey: string | undefined): CommandSource | undefined {
  const orgSlug = useOrgSlug();
  const access = useSettingsAccess();
  const open = useCommandPalette((s) => s.open);
  const navigate = useNavigate();
  const { data: view, isLoading } = useSettingsView("PROJECT", open && access.canSeeSettings && !!projectKey, open);
  const { canManage, canManageOrg, canSeePrompts, canSeeAgents, canSeeSettings, readOnly } = access;

  return useMemo(() => {
    if (!projectKey) return undefined;
    const sections = workspaceSections(canSeeSettings ? view : undefined, {
      canManage,
      canManageOrg,
      canSeePrompts,
      canSeeAgents,
      canSeeSettings,
      readOnly,
    });
    return (query: string) =>
      settingsCommandGroups(query, {
        sections,
        loading: canSeeSettings && isLoading,
        go: (search) => navigate(projectPath(orgSlug, projectKey, "settings", search)),
        sectionsHeading: "Settings sections",
        settingsHeading: "Settings",
      });
  }, [orgSlug, projectKey, view, isLoading, canManage, canManageOrg, canSeePrompts, canSeeAgents, canSeeSettings, readOnly, navigate]);
}

/**
 * Organization settings in the search while that page is open — its connections, its defaults for projects (the ones it
 * holds), its forms. A manager's, as the page is. Undefined anywhere else.
 */
export function useOrgSettingsCommands(): CommandSource | undefined {
  const orgSlug = useOrgSlug();
  const manager = useAuth((s) => s.hasRole("MANAGER"));
  const onPage = useLocation().pathname === orgPath(orgSlug, "settings") && manager;
  const navigate = useNavigate();
  const claudePages = useClaudeSubscriptionPages();
  const { data: view, isLoading } = useSettingsView("ORG", onPage, onPage);

  return useMemo(() => {
    if (!onPage) return undefined;
    const sections = orgSections(view, { claudePages });
    return (query: string) =>
      settingsCommandGroups(query, {
        sections,
        loading: isLoading,
        go: (search) => navigate(orgPath(orgSlug, "settings", search)),
        sectionsHeading: "Organization sections",
        settingsHeading: "Organization settings",
        listed: (entry, section) => section.id !== ORG_SECTION.defaults || entry.rowId !== null,
      });
  }, [orgSlug, onPage, view, isLoading, claudePages, navigate]);
}

/** Platform settings in the search while that page is open: the server's settings, by their sections. Undefined elsewhere. */
export function usePlatformSettingsCommands(): CommandSource | undefined {
  const onPage = useLocation().pathname === ADMIN_ROUTES.settings;
  const navigate = useNavigate();
  // The page's own query (its adapter's key), so the search reads what the page shows; observed on that page alone.
  const queryKey = useSettingsViewKey(ADMIN_SETTINGS_API.queryKey, "PLATFORM");
  const { data: view, isLoading } = useQuery({ queryKey, queryFn: adminSettingsApi.view, enabled: onPage, subscribed: onPage });

  return useMemo(() => {
    if (!onPage) return undefined;
    const sections = platformSections(view);
    return (query: string) =>
      settingsCommandGroups(query, {
        sections,
        loading: isLoading,
        go: (search) => navigate(`${ADMIN_ROUTES.settings}?${search}`),
        sectionsHeading: "Platform sections",
        settingsHeading: "Platform settings",
      });
  }, [onPage, view, isLoading, navigate]);
}
