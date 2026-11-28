import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { invitationApi, ORG_INVITATIONS, type CreateInvitationRequest, type InvitationRef, type InvitationsScope } from "./api";

/** The invitations of [scope] — the organization's, unless a project's People page asks for its own. */
export function useInvitations(enabled = true, scope: InvitationsScope = ORG_INVITATIONS) {
  return useQuery({ queryKey: scope.key, queryFn: scope.list, enabled });
}

export function useCreateInvitation(scope: InvitationsScope = ORG_INVITATIONS) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (data: CreateInvitationRequest) => scope.create(data),
    onSuccess: () => qc.invalidateQueries({ queryKey: scope.key }),
  });
}

export function useResendInvitation(scope: InvitationsScope = ORG_INVITATIONS) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => scope.resend(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: scope.key }),
  });
}

export function useNewInvitationLink(scope: InvitationsScope = ORG_INVITATIONS) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => scope.newLink(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: scope.key }),
  });
}

export function useRevokeInvitation(scope: InvitationsScope = ORG_INVITATIONS) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: string) => scope.revoke(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: scope.key }),
  });
}

/** Invitation's own read: the token from the link's fragment, public, so it needs no sign-in. */
export function usePreviewInvitation(token: string | null) {
  return useQuery({
    queryKey: ["invitation-preview", token],
    queryFn: () => invitationApi.preview(token as string),
    enabled: token !== null,
    retry: false,
    // A stranger tabbing back to a link they are not signing in from should not re-trigger the preview rate limit.
    refetchOnWindowFocus: false,
  });
}

export function useAcceptInvitation() {
  return useMutation({ mutationFn: (body: InvitationRef) => invitationApi.accept(body) });
}

export function useDeclineInvitation() {
  return useMutation({ mutationFn: (body: InvitationRef) => invitationApi.decline(body) });
}
