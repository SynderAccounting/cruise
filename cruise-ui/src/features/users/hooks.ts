import { useMutation, useQuery, useQueryClient, type QueryClient } from "@tanstack/react-query";
import { profileApi, signInMethodsApi, tokensApi, type UpdateProfileRequest, type UserTokens } from "./api";
import { MEMBERS_KEY } from "@/features/members/hooks";
import { readMe } from "@/shared/api/me";
import { useAuth } from "@/shared/hooks/useAuth";

// ── Own account ──────────────────────────────────────────────────────────────

export const MY_PROFILE_KEY = ["my-profile"];

export function useMyProfile(enabled = true) {
  return useQuery({ queryKey: MY_PROFILE_KEY, queryFn: profileApi.get, enabled });
}

/** The person's name. */
export function useUpdateMyProfile() {
  const qc = useQueryClient();
  const authUser = useAuth((s) => s.user);
  const setUser = useAuth((s) => s.setUser);
  return useMutation({
    mutationFn: ({ data }: { data: UpdateProfileRequest }) => profileApi.update(data),
    onSuccess: (profile) => {
      // The sidebar reads the auth store, which was filled at login: the person is read again, and their new name shows.
      if (authUser) setUser({ ...authUser, roles: profile.roles });
      void readMe();
      qc.setQueryData(MY_PROFILE_KEY, profile);
      // The name shows on the Members page.
      qc.invalidateQueries({ queryKey: MEMBERS_KEY });
    },
  });
}

/** The person's tokens: whether each project's is saved, never a value. */
export const MY_TOKENS_KEY = ["my-tokens"];

export function useMyTokens(enabled = true) {
  return useQuery({ queryKey: MY_TOKENS_KEY, queryFn: tokensApi.get, enabled });
}

/** A token saved or cleared: the answer is the new list; the role's hint, Members and a project's People say who has one. */
function tokensChanged(qc: QueryClient, tokens: UserTokens) {
  qc.setQueryData(MY_TOKENS_KEY, tokens);
  qc.invalidateQueries({ queryKey: MY_PROFILE_KEY });
  qc.invalidateQueries({ queryKey: MEMBERS_KEY });
  qc.invalidateQueries({ queryKey: ["project", "people"] });
}

/** A project's GitHub token saved, or — blank — cleared. */
export function useSetProjectGithubToken() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ projectId, githubToken }: { projectId: string; githubToken: string }) => tokensApi.setProject(projectId, githubToken),
    onSuccess: (tokens) => tokensChanged(qc, tokens),
  });
}

/** One token saved for several projects at once: all of them, or none. */
export function useSetGithubTokenForProjects() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ projectIds, githubToken }: { projectIds: string[]; githubToken: string }) => tokensApi.setProjects(projectIds, githubToken),
    onSuccess: (tokens) => tokensChanged(qc, tokens),
  });
}

// ── How the person signs in ────────────────────────────────────────────────────

export const SIGN_IN_METHODS_KEY = ["sign-in-methods"];

export function useSignInMethods() {
  return useQuery({ queryKey: SIGN_IN_METHODS_KEY, queryFn: signInMethodsApi.get });
}

export function useUnlinkSignInMethod() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: signInMethodsApi.unlink,
    onSuccess: () => qc.invalidateQueries({ queryKey: SIGN_IN_METHODS_KEY }),
  });
}
