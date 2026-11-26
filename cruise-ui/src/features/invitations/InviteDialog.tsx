import type { OrgProject } from "@/features/members/api";
import { ResponsiveDialog } from "@/shared/ui/ResponsiveDialog";
import { useOrganization } from "@/features/organization/hooks";
import type { InvitationSendResult, InvitationsScope } from "./api";
import { InviteForm, type InviteFormInitial } from "./InviteForm";

/**
 * Invite as a modal over Members — a sheet from the bottom on a phone — opened by **Invite people** (a blank form) or
 * **Invite again** on a declined row (prefilled with [initial]). On a project's People page it invites to that
 * [project] alone, through its [scope]. Closing it forgets the link — nothing of the sent state outlives
 * it.
 */
export function InviteDialog({
  projects,
  project,
  scope,
  initial,
  onClose,
  onSent,
}: {
  projects: OrgProject[];
  project?: OrgProject;
  scope?: InvitationsScope;
  initial?: InviteFormInitial;
  onClose: () => void;
  onSent?: (result: InvitationSendResult) => void;
}) {
  const { data: organization } = useOrganization();
  const organizationName = organization?.name ?? "your organization";

  return (
    <ResponsiveDialog
      width={project ? 560 : 672}
      title={project ? `Invite to ${project.name}` : `Invite to ${organizationName}`}
      description={
        project ? `They join ${organizationName} as a member, with access to ${project.name} only.` : "They join with the role and projects you pick here."
      }
      onClose={onClose}
    >
      <InviteForm
        projects={projects}
        project={project}
        scope={scope}
        initial={initial}
        onSent={onSent}
        onCancel={onClose}
        onDone={onClose}
      />
    </ResponsiveDialog>
  );
}
