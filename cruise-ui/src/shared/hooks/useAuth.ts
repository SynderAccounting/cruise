import { create } from "zustand";
import { persist } from "zustand/middleware";
import type { MembershipSummary, ProjectSummary, UserResponse } from "../api/auth";
import { isProjectRole } from "../roles";

interface AuthState {
  accessToken: string | null;
  refreshToken: string | null;
  user: UserResponse | null;
  /**
   * The organization this tab works in: the one its address names (`/o/{slug}`), which `OrgScope` sets; none outside an
   * organization's pages. Every API call names it, and the person's rights on a page come from it. Never stored, as
   * [currentProjectId] is not.
   */
  currentOrgId: string | null;
  /**
   * The project this tab works in: the one its address names, which `ProjectScope` sets; none on the organization's pages.
   * Every API call names it and the live topics follow it. Never stored — each tab takes it from its own address, so two
   * tabs on two projects never send each other's.
   */
  currentProjectId: string | null;
  /** Whether `user` was read from the server since this tab opened, not only restored from the last session's storage. */
  userFresh: boolean;
  /**
   * Whether the latest read of the person failed — the server is restarting, say — while `readMe` tries again. What waits
   * for a fresh read goes on with the stored person meanwhile; where they cannot decide — none is stored, or their stored
   * list lacks the project an address names — it says Cruise cannot be reached.
   */
  userUnreachable: boolean;
  /**
   * When the server took the last project this tab set; Infinity until it has. A `/me` sent before then may answer with
   * the one before, and does not undo it.
   */
  lastProjectSavedAt: number;
  setTokens: (accessToken: string, refreshToken: string) => void;
  /**
   * Keeps [user] as a `/me` sent at [readAt] read them — all but the last project, when this tab set one the server had not
   * taken by then.
   */
  setUser: (user: UserResponse, readAt?: number) => void;
  /** Notes that the latest read of the person failed. */
  setUserUnreachable: () => void;
  setCurrentOrg: (orgId: string | null) => void;
  setCurrentProject: (projectId: string | null) => void;
  /** Notes that [projectId] is now the project the person opened last, as the server is told. */
  setLastProject: (projectId: string) => void;
  /** Notes that the server took [projectId] as the project the person opened last. */
  lastProjectSaved: (projectId: string) => void;
  logout: () => void;
  isAuthenticated: () => boolean;
  hasLiveSession: () => boolean;
  /**
   * Whether the person holds [role] where this tab works: ADMIN and USER on the platform; MANAGER in the tab's
   * organization; a project role in the tab's project. Never from another organization's membership.
   */
  hasRole: (role: string) => boolean;
}

/** What decides where the tab works: the person, and the organization and project its address names. */
type Scope = Pick<AuthState, "user" | "currentOrgId" | "currentProjectId">;

/** The tab's organization among the person's; undefined outside an organization's pages. */
export function currentMembership(state: Pick<AuthState, "user" | "currentOrgId">): MembershipSummary | undefined {
  return state.currentOrgId ? state.user?.organizations?.find((membership) => membership.id === state.currentOrgId) : undefined;
}

/** The tab's project, in the tab's organization; undefined outside a project's pages. */
export function currentProject(state: Scope): ProjectSummary | undefined {
  return state.currentProjectId ? currentMembership(state)?.projects.find((project) => project.id === state.currentProjectId) : undefined;
}

/** The tab's organization, as a hook. */
export function useCurrentMembership(): MembershipSummary | undefined {
  return useAuth(currentMembership);
}

/** The slug of the tab's organization, which every link to one of its pages names; "" outside an organization's pages. */
export function useOrgSlug(): string {
  return useAuth((s) => currentMembership(s)?.slug ?? "");
}

/** [user] with [projectId] as the project they opened last — overall, and in the organization that has it. */
function withLastProject(user: UserResponse, projectId: string): UserResponse {
  return {
    ...user,
    lastProjectId: projectId,
    organizations: user.organizations?.map((membership) =>
      membership.projects.some((project) => project.id === projectId) ? { ...membership, lastProjectId: projectId } : membership,
    ),
  };
}

/** What is kept between sessions: the tokens and the person — never the tab's project. */
type StoredAuth = Pick<AuthState, "accessToken" | "refreshToken" | "user">;

function jwtExpMs(jwt: string | null): number | null {
  if (!jwt) return null;
  try {
    const payload = jwt.split(".")[1];
    const json = atob(payload.replace(/-/g, "+").replace(/_/g, "/"));
    const { exp } = JSON.parse(json);
    return typeof exp === "number" ? exp * 1000 : null;
  } catch {
    return null;
  }
}

export const useAuth = create<AuthState>()(
  persist(
    (set, get) => ({
      accessToken: null,
      refreshToken: null,
      user: null,
      currentOrgId: null,
      currentProjectId: null,
      userFresh: false,
      userUnreachable: false,
      lastProjectSavedAt: 0,
      setTokens: (accessToken, refreshToken) =>
        set({ accessToken, refreshToken }),
      setUser: (user, readAt) =>
        set((state) => {
          // The server may have read the person before it took the last project this tab set: this tab's is the newer.
          const local = state.user?.lastProjectId;
          const newer = readAt !== undefined && local && state.lastProjectSavedAt > readAt;
          return { user: newer ? withLastProject(user, local) : user, userFresh: true, userUnreachable: false };
        }),
      setUserUnreachable: () => set({ userUnreachable: true }),
      setCurrentOrg: (orgId) => set({ currentOrgId: orgId }),
      setCurrentProject: (projectId) => set({ currentProjectId: projectId }),
      setLastProject: (projectId) =>
        set((state) => (state.user ? { user: withLastProject(state.user, projectId), lastProjectSavedAt: Infinity } : {})),
      lastProjectSaved: (projectId) =>
        set((state) => (state.user?.lastProjectId === projectId ? { lastProjectSavedAt: Date.now() } : {})),
      logout: () => {
        const { refreshToken } = get();
        if (refreshToken) endServerSession(refreshToken);
        set({
          accessToken: null,
          refreshToken: null,
          user: null,
          currentOrgId: null,
          currentProjectId: null,
          userFresh: false,
          userUnreachable: false,
          lastProjectSavedAt: 0,
        });
      },
      isAuthenticated: () => get().accessToken !== null,
      // True only if at least one of (access, refresh) is still unexpired —
      // i.e. the session can actually be continued without a full re-login.
      hasLiveSession: () => {
        const { accessToken, refreshToken } = get();
        if (!accessToken && !refreshToken) return false;
        const now = Date.now();
        const accessExp = jwtExpMs(accessToken);
        const refreshExp = jwtExpMs(refreshToken);
        if (accessExp !== null && now < accessExp) return true;
        if (refreshExp !== null && now < refreshExp) return true;
        // If we can't parse expiry (e.g. opaque token), fall back to "present".
        return accessExp === null && refreshExp === null;
      },
      // From the person's memberships, never from the roles `/me` was answered with: that read may have run in another
      // organization or project than the one this tab has open.
      hasRole: (role) => {
        const state = get();
        if (!state.user) return false;
        if (role === "MANAGER") return currentMembership(state)?.manager === true;
        if (isProjectRole(role)) return currentProject(state)?.roles.includes(role) === true;
        return state.user.roles.includes(role);
      },
    }),
    {
      name: "cruise-auth",
      // The tab's organization and project come from its address alone: they are never stored, and a copy stored before
      // A stored value from the old layout that still holds a project is not read back. Nor is how the reads of the person in this tab went.
      partialize: (state): StoredAuth => ({ accessToken: state.accessToken, refreshToken: state.refreshToken, user: state.user }),
      merge: (persisted, current) => {
        const stored = (persisted ?? {}) as Partial<StoredAuth>;
        return { ...current, accessToken: stored.accessToken ?? null, refreshToken: stored.refreshToken ?? null, user: stored.user ?? null };
      },
    }
  )
);

/**
 * Ends [refreshToken]'s session on the server as well, fire and forget: signing out used to forget the tokens in this browser
 * only, and a copy of the refresh token kept renewing itself. Nothing waits for the answer, and a failure changes nothing here.
 */
function endServerSession(refreshToken: string) {
  try {
    void fetch(`${import.meta.env.VITE_API_URL || ""}/api/auth/logout`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ refreshToken }),
      keepalive: true,
    }).catch(() => undefined);
  } catch {
    // A browser that refuses the request has nothing to undo: the tokens are forgotten here all the same.
  }
}

/**
 * A refresh token is used once: when another tab of this browser refreshes, this one takes the new tokens
 * from the shared storage at once instead of refreshing later with the used one, which would end the session for every tab.
 * A sign-out in another tab empties this one's tokens too.
 */
if (typeof window !== "undefined") {
  window.addEventListener("storage", (event) => {
    if (event.key !== "cruise-auth") return;
    try {
      const stored = event.newValue ? (JSON.parse(event.newValue) as { state?: Partial<StoredAuth> }).state : undefined;
      const accessToken = stored?.accessToken ?? null;
      const refreshToken = stored?.refreshToken ?? null;
      if (refreshToken !== useAuth.getState().refreshToken) useAuth.setState({ accessToken, refreshToken });
    } catch {
      // An entry this tab cannot read leaves its own tokens as they are.
    }
  });
}
