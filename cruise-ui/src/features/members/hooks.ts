import axios from "axios";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { membersApi, type UpdateMemberRequest } from "./api";
import { readMe } from "@/shared/api/me";
import { useAuth } from "@/shared/hooks/useAuth";

/** The Members list. My profile refreshes it too: a manager's own role pick shows there. */
export const MEMBERS_KEY = ["org", "members"];

export function useMembers(enabled = true) {
  return useQuery({
    queryKey: MEMBERS_KEY,
    queryFn: membersApi.list,
    enabled,
    // A refusal is an answer, not a hiccup: asking again changes nothing.
    retry: (failures, error) => !(axios.isAxiosError(error) && error.response?.status === 403) && failures < 1,
  });
}

export function useUpdateMember() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ userId, data }: { userId: string; data: UpdateMemberRequest }) => membersApi.update(userId, data),
    onSuccess: (updated) => {
      qc.invalidateQueries({ queryKey: MEMBERS_KEY });
      // A manager who changed their own roles holds the new ones at once: the sidebar and every role-gated control read
      // the auth store, which /api/auth/me fills.
      if (useAuth.getState().user?.email === updated.email) void readMe();
    },
  });
}

/** Removes a person from the organization — their account stays, only the membership goes. */
export function useRemoveMember() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (userId: string) => membersApi.remove(userId),
    onSuccess: () => qc.invalidateQueries({ queryKey: MEMBERS_KEY }),
  });
}
