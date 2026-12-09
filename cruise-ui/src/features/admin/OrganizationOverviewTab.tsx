import { Link } from "react-router-dom";
import type { AdminOrganizationDetail, ConnectionPresence } from "./api";
import { EngineSubscriptions } from "./EngineSubscriptions";
import { formatDate } from "./format";
import { OrganizationIntegrations } from "./OrganizationIntegrations";
import { OutboundExemption } from "./OutboundExemption";
import { QaSwitch } from "./QaSwitch";
import { SessionLimit } from "./SessionLimit";
import { ADMIN_ROUTES } from "@/shared/routes";

function connectionLabel(c: ConnectionPresence): string {
  if (c.organization) return "Set";
  if (c.projects > 0) return `Set in ${c.projects} project${c.projects === 1 ? "" : "s"}`;
  return "Not set";
}

function Field({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className="flex flex-col gap-0.5 py-2">
      <dt className="text-xs font-medium uppercase tracking-wide text-gray-500">{label}</dt>
      <dd className="text-sm text-gray-900 [overflow-wrap:anywhere]">{children}</dd>
    </div>
  );
}

function Card({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <section className="min-w-0 rounded-xl border border-gray-200 bg-surface p-4 tablet:p-5">
      <h3 className="text-base font-semibold text-gray-900">{title}</h3>
      <dl className="mt-2 divide-y divide-gray-100">{children}</dl>
    </section>
  );
}

/** "Suspended Dec 4, 2026 by ada@…: reason", "Archived Dec 4, 2026 by bea@…: Closed by its manager", or the status alone. */
function statusLine(organization: AdminOrganizationDetail): string {
  const word = organization.status === "SUSPENDED" ? "Suspended" : organization.status === "ARCHIVED" ? "Archived" : null;
  if (!word || !organization.statusChangedAt) return organization.status.charAt(0) + organization.status.slice(1).toLowerCase();
  const by = organization.statusChangedBy ? ` by ${organization.statusChangedBy}` : "";
  return `${word} ${formatDate(organization.statusChangedAt)}${by}${organization.statusReason ? `: ${organization.statusReason}` : ""}`;
}

/** AdminOrg's Overview tab: the organization, its people, its connections (set or not), its sessions and its switches. */
export function OrganizationOverviewTab({ organization }: { organization: AdminOrganizationDetail }) {
  return (
    <div className="grid gap-4 @[48rem]:grid-cols-2">
      <Card title="Organization">
        <Field label="Status">{statusLine(organization)}</Field>
        <Field label="Website">{organization.website ?? "—"}</Field>
        <Field label="Created">
          {formatDate(organization.createdAt)}
          {organization.createdBy && ` by ${organization.createdBy}`}
        </Field>
      </Card>

      <Card title="People">
        <Field label="Members">
          {organization.people.members} ·{" "}
          <Link to={`${ADMIN_ROUTES.people}?org=${organization.id}`} className="font-medium text-blue-700 hover:text-blue-900">
            See in People
          </Link>
        </Field>
        <Field label="Managers">
          {organization.people.managers.length === 0
            ? "—"
            : organization.people.managers.map((m) => (m.name ? `${m.name} (${m.email})` : m.email)).join(", ")}
        </Field>
        <Field label="Disabled accounts">{organization.people.disabled}</Field>
        <Field label="Pending invitations">{organization.people.invitationsPending}</Field>
      </Card>

      <Card title="Connections — set or not, never values">
        <Field label="Jira">{connectionLabel(organization.connections.jira)}</Field>
        <Field label="GitHub">{connectionLabel(organization.connections.github)}</Field>
        <Field label="Slack">{connectionLabel(organization.connections.slack)}</Field>
        <Field label="Claude">{connectionLabel(organization.connections.claude)}</Field>
      </Card>

      <Card title="Sessions">
        <Field label="Local sessions">{organization.localSessions ? "On" : "Off"}</Field>
        <Field label="Concurrent sessions">
          <SessionLimit key={organization.sessionLimit ?? "server"} organization={organization} />
        </Field>
        <Field label="Agents">
          {organization.agents.active} active, {organization.agents.disabled} disabled
        </Field>
      </Card>

      <QaSwitch orgId={organization.id} organization={organization.name} enabled={organization.qaEnabled} />

      <OutboundExemption orgId={organization.id} organization={organization.name} exempt={organization.outboundExempt} />

      <EngineSubscriptions orgId={organization.id} organization={organization.name} allowed={organization.engineSubscriptions} />

      {organization.integrations && (
        <OrganizationIntegrations orgId={organization.id} organization={organization.name} integrations={organization.integrations} />
      )}
    </div>
  );
}
