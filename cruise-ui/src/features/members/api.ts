import { apiClient } from "@/shared/api/client";

/** What a person is in their organization: a MANAGER runs it, a MEMBER works in the projects given to them. */
export type OrgRole = "MEMBER" | "MANAGER";

export interface OrgProject {
  id: string;
  key: string;
  name: string;
  /** Whether the project follows its organization's QA: false once QA was switched off for it. */
  qa: boolean;
}

export interface MemberProjectAccess {
  projectId: string;
  roles: string[];
  /** Whether their GitHub token for this project is saved — tokens are per project. */
  hasGithubToken: boolean;
}

export interface Member {
  userId: string;
  email: string;
  firstName: string | null;
  lastName: string | null;
  /** GOOGLE when a Google sign-in made the account, LOCAL when a manager added it. */
  authProvider: string;
  /** How the person can sign in now: PASSWORD, GOOGLE, GITHUB, ATLASSIAN — in that order. */
  signInMethods: string[];
  enabled: boolean;
  orgRole: OrgRole;
  joinedAt: string | null;
  /** Their access to the live projects; a manager reaches every project whatever is listed. */
  projects: MemberProjectAccess[];
  /** The live projects they saved a GitHub token of their own for, with or without an access row there. */
  githubTokenProjectIds?: string[];
  canDisable: boolean;
  /** A platform admin disabled the account: only a platform admin enables it again. */
  disabledByPlatform?: boolean;
  /** Whether the caller may remove them from the organization: the target is not the caller, and a platform ADMIN
   *  target needs a platform ADMIN caller. */
  canRemove: boolean;
}

export interface MembersList {
  /** The organization's live projects, oldest first. */
  projects: OrgProject[];
  members: Member[];
}

/** `access: true` gives the project with exactly `roles` (none is access with no role); `false` takes it away. */
export interface ProjectAccessChange {
  projectId: string;
  access: boolean;
  roles?: string[];
}

/** A change to one person: a field left out stays as it is, and so does a project not listed. */
export interface UpdateMemberRequest {
  firstName?: string;
  lastName?: string;
  orgRole?: OrgRole;
  enabled?: boolean;
  projects?: ProjectAccessChange[];
}

export const membersApi = {
  list: () => apiClient.get<MembersList>("/api/org/members").then((r) => r.data),

  update: (userId: string, data: UpdateMemberRequest) =>
    apiClient.patch<Member>(`/api/org/members/${userId}`, data).then((r) => r.data),

  /** Takes them out of the organization: their access, agents and ownership of open tasks — not their account. */
  remove: (userId: string) => apiClient.delete(`/api/org/members/${userId}`),
};
